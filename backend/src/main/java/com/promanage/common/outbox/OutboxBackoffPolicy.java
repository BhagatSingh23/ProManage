package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

final class OutboxBackoffPolicy {

    private OutboxBackoffPolicy() {}

    static Instant computeNextAttempt(Clock clock, AppProperties properties, int attempts) {
        long baseMs = Math.max(1L, properties.getOutbox().getBaseBackoff().toMillis());
        long maxMs = Math.max(baseMs, properties.getOutbox().getMaxBackoff().toMillis());
        int shift = Math.min(20, Math.max(0, attempts - 1));
        long expDelay = Math.min(maxMs, baseMs * (1L << shift));
        long jitterBound = Math.max(1L, expDelay / 4);
        long jitter = ThreadLocalRandom.current().nextLong(0, jitterBound);
        long totalDelay = Math.min(maxMs, expDelay + jitter);
        return Instant.now(clock).plusMillis(totalDelay);
    }

    static String truncateError(Exception ex) {
        String msg = ex.getClass().getSimpleName() + ": " + (ex.getMessage() == null ? "" : ex.getMessage());
        return msg.length() > 1000 ? msg.substring(0, 1000) : msg;
    }
}
