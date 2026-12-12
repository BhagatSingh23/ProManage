package com.promanage.common.web;

import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Atomic Redis fixed-window limiter for public and expensive endpoints.
 *
 * <p>Keys are hashed so that an IP address, email or user id never appears in
 * Redis. If Redis is unavailable the limiter uses a bounded in-process fallback,
 * matching the decision recorded for the login limiter (ADR 0010): availability
 * wins over strictness, but the fallback only keeps {@value #MAX_FALLBACK_KEYS}
 * buckets.</p>
 */
@Component
public class ApiRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(ApiRateLimiter.class);
    private static final int MAX_FALLBACK_KEYS = 10_000;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> COUNTER_SCRIPT = new DefaultRedisScript<>(
        """
        local count = redis.call('INCR', KEYS[1])
        if count == 1 or redis.call('PTTL', KEYS[1]) < 0 then
            redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
        end
        local ttl = redis.call('PTTL', KEYS[1])
        return { count, ttl }
        """,
        List.class
    );

    private final StringRedisTemplate redisTemplate;
    private final AppProperties properties;
    private final ConcurrentHashMap<String, Deque<Instant>> fallbackBuckets = new ConcurrentHashMap<>();

    public ApiRateLimiter(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    /**
     * Counts one request for {@code bucket} and the given identity parts.
     *
     * @throws ApiException 429 with {@code Retry-After} when the window is full
     */
    public void check(String bucket, String... identityParts) {
        AppProperties.EndpointRateLimit setting = properties.getSecurity().getEndpointRateLimits().get(bucket);
        if (setting == null || setting.getMax() <= 0) {
            return;
        }
        Duration window = setting.getWindow() == null ? Duration.ofMinutes(1) : setting.getWindow();
        long windowMs = Math.max(1000L, window.toMillis());
        String key = properties.getSecurity().getEndpointRateLimitKeyPrefix()
            + bucket + ":" + sha256Hex(String.join("|", identityParts));

        List<Object> res;
        try {
            res = redisTemplate.execute(COUNTER_SCRIPT, List.of(key), String.valueOf(windowMs));
        } catch (DataAccessException ex) {
            log.warn("Redis unavailable during {} rate limit check; using bounded fallback: {}", bucket, ex.getMessage());
            checkInProcessFallback(key, setting.getMax(), window);
            return;
        }
        if (res == null || res.size() < 2) {
            return;
        }
        long count = ((Number) res.get(0)).longValue();
        long ttlMs = ((Number) res.get(1)).longValue();
        if (count > setting.getMax()) {
            throw ApiException.tooManyRequests(
                "Too many requests. Please try again later.",
                Math.max(1L, (ttlMs + 999L) / 1000L)
            );
        }
    }

    private void checkInProcessFallback(String key, int max, Duration window) {
        Instant now = Instant.now();
        Instant cutoff = now.minus(window);
        if (fallbackBuckets.size() >= MAX_FALLBACK_KEYS && !fallbackBuckets.containsKey(key)) {
            fallbackBuckets.entrySet().removeIf(entry -> {
                synchronized (entry.getValue()) {
                    while (!entry.getValue().isEmpty() && !entry.getValue().peekFirst().isAfter(cutoff)) {
                        entry.getValue().pollFirst();
                    }
                    return entry.getValue().isEmpty();
                }
            });
            if (fallbackBuckets.size() >= MAX_FALLBACK_KEYS) {
                return;
            }
        }
        Deque<Instant> timestamps = fallbackBuckets.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= max) {
                Instant oldest = timestamps.peekFirst();
                long retryAfter = Math.max(1L, Duration.between(now, oldest.plus(window)).toSeconds() + 1);
                throw ApiException.tooManyRequests("Too many requests. Please try again later.", retryAfter);
            }
            timestamps.addLast(now);
        }
    }

    /** Test hook: clears the in-process fallback buckets. */
    public void clearFallback() {
        fallbackBuckets.clear();
    }

    static Map<String, AppProperties.EndpointRateLimit> defaults() {
        return AppProperties.defaultEndpointRateLimits();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
