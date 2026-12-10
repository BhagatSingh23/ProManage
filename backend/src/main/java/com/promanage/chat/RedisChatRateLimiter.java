package com.promanage.chat;

import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis-backed per-user message rate limiter suitable for multi-instance deployments.
 */
@Service
public class RedisChatRateLimiter {

    private static final String KEY_PREFIX = "promanage:chat:ratelimit:";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> SLIDING_COUNTER_SCRIPT = new DefaultRedisScript<>(
        """
        local count = redis.call('INCR', KEYS[1])
        if count == 1 then
            redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
        end
        local ttl = redis.call('PTTL', KEYS[1])
        return { count, ttl }
        """,
        List.class
    );

    private final StringRedisTemplate redisTemplate;
    private final AppProperties properties;

    public RedisChatRateLimiter(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    @SuppressWarnings("unchecked")
    public void checkAndConsume(UUID userId) {
        int maxMessages = Math.max(1, properties.getChat().getRateLimit().getMaxMessages());
        long windowMs = Math.max(1000L, properties.getChat().getRateLimit().getWindow().toMillis());
        String key = KEY_PREFIX + userId;

        List<Object> res = redisTemplate.execute(
            SLIDING_COUNTER_SCRIPT,
            List.of(key),
            String.valueOf(windowMs)
        );
        if (res == null || res.size() < 2) {
            return;
        }
        long count = ((Number) res.get(0)).longValue();
        long ttlMs = ((Number) res.get(1)).longValue();
        if (count > maxMessages) {
            long retryAfter = Math.max(1L, (ttlMs + 999L) / 1000L);
            throw ApiException.tooManyRequests(
                "Message rate limit exceeded (" + maxMessages + " messages per window). Please retry shortly.",
                retryAfter
            );
        }
    }
}
