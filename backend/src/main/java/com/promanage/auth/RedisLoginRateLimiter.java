package com.promanage.auth;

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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis-backed login rate limiter with atomic Lua TTL eviction suitable for
 * multi-instance deployments. Fails open if Redis is temporarily unavailable.
 */
@Component
public class RedisLoginRateLimiter implements LoginRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisLoginRateLimiter.class);
    private static final String KEY_PREFIX = "promanage:login:ratelimit:";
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

    public RedisLoginRateLimiter(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void checkAndConsume(String clientIp, String email) {
        int maxAttempts = properties.getSecurity().getLoginRateLimit().getMaxAttempts();
        long windowMs = Math.max(1000L, properties.getSecurity().getLoginRateLimit().getWindow().toMillis());
        if (maxAttempts <= 0) {
            return;
        }

        String rawKey = (clientIp == null ? "unknown" : clientIp) + "|"
            + (email == null ? "" : email.trim().toLowerCase());
        String key = KEY_PREFIX + sha256Hex(rawKey);

        List<Object> res;
        try {
            res = redisTemplate.execute(
                COUNTER_SCRIPT,
                List.of(key),
                String.valueOf(windowMs)
            );
        } catch (DataAccessException ex) {
            log.warn("Redis unavailable during login rate limit check; using bounded in-process fallback: {}", ex.getMessage());
            checkInProcessFallback(key, maxAttempts, Duration.ofMillis(windowMs));
            return;
        }

        if (res == null || res.size() < 2) {
            return;
        }
        long count = ((Number) res.get(0)).longValue();
        long ttlMs = ((Number) res.get(1)).longValue();
        if (count > maxAttempts) {
            long retryAfter = Math.max(1L, (ttlMs + 999L) / 1000L);
            throw ApiException.tooManyRequests(
                "Too many login attempts. Please try again later.",
                retryAfter
            );
        }
    }

    private void checkInProcessFallback(String key, int maxAttempts, Duration window) {
        Instant now = Instant.now();
        Instant cutoff = now.minus(window);
        if (fallbackBuckets.size() >= MAX_FALLBACK_KEYS && !fallbackBuckets.containsKey(key)) {
            fallbackBuckets.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    while (!e.getValue().isEmpty() && !e.getValue().peekFirst().isAfter(cutoff)) {
                        e.getValue().pollFirst();
                    }
                    return e.getValue().isEmpty();
                }
            });
            if (fallbackBuckets.size() >= MAX_FALLBACK_KEYS) {
                return;
            }
        }
        Deque<Instant> timestamps = fallbackBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxAttempts) {
                Instant oldest = timestamps.peekFirst();
                long retryAfter = Math.max(1L, Duration.between(now, oldest.plus(window)).toSeconds() + 1);
                throw ApiException.tooManyRequests(
                    "Too many login attempts. Please try again later.",
                    retryAfter
                );
            }
            timestamps.addLast(now);
        }
    }

    public void reset() {
        fallbackBuckets.clear();
        try {
            Set<String> keys = redisTemplate.keys(KEY_PREFIX + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.delete(keys);
            }
        } catch (DataAccessException ex) {
            log.warn("Redis unavailable during login rate limiter reset: {}", ex.getMessage());
        }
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
