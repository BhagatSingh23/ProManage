package com.promanage.github;

import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis fixed-window rate limit for the public webhook endpoint. It also counts
 * unknown connection ids and unknown client IPs, so probing is throttled too.
 */
@Service
public class GithubWebhookRateLimiter {

    private static final String KEY_PREFIX = "promanage:github:webhook:ratelimit:";
    private static final long WINDOW_MS = 60_000L;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> COUNTER_SCRIPT = new DefaultRedisScript<>(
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

    public GithubWebhookRateLimiter(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public void check(String rawConnectionId, String clientIp) {
        String connectionKey = KEY_PREFIX + "conn:" + normalized(rawConnectionId);
        String ipKey = KEY_PREFIX + "ip:" + normalized(clientIp);
        enforce(
            connectionKey,
            Math.max(1, properties.getGithub().getWebhook().getRateLimit().getMaxPerConnectionPerMinute())
        );
        enforce(
            ipKey,
            Math.max(1, properties.getGithub().getWebhook().getRateLimit().getMaxPerIpPerMinute())
        );
    }

    @SuppressWarnings("unchecked")
    private void enforce(String key, int maxPerWindow) {
        List<Object> res = redisTemplate.execute(COUNTER_SCRIPT, List.of(key), String.valueOf(WINDOW_MS));
        if (res == null || res.size() < 2) {
            return;
        }
        long count = ((Number) res.get(0)).longValue();
        long ttlMs = ((Number) res.get(1)).longValue();
        if (count > maxPerWindow) {
            long retryAfter = Math.max(1L, (ttlMs + 999L) / 1000L);
            throw ApiException.tooManyRequests(
                "Webhook rate limit exceeded. Please retry shortly.",
                retryAfter
            );
        }
    }

    private static String normalized(String value) {
        return value == null || value.isBlank() ? "unknown" : value.replaceAll("[^A-Za-z0-9._:/\\-]", "_");
    }
}
