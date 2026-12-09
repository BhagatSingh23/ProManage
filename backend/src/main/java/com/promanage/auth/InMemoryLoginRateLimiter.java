package com.promanage.auth;

import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class InMemoryLoginRateLimiter implements LoginRateLimiter {

    private final AppProperties properties;
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Instant>> attemptsByKey = new ConcurrentHashMap<>();

    public InMemoryLoginRateLimiter(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void checkAndConsume(String clientIp, String email) {
        int maxAttempts = properties.getSecurity().getLoginRateLimit().getMaxAttempts();
        Duration window = properties.getSecurity().getLoginRateLimit().getWindow();
        if (maxAttempts <= 0) {
            return;
        }
        String key = (clientIp == null ? "unknown" : clientIp) + "|" +
            (email == null ? "" : email.trim().toLowerCase());
        Instant now = Instant.now(clock);
        Instant cutoff = now.minus(window);

        Deque<Instant> timestamps = attemptsByKey.computeIfAbsent(key, k -> new ArrayDeque<>());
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
        attemptsByKey.clear();
    }
}
