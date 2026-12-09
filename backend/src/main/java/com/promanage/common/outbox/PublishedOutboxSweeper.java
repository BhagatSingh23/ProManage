package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class PublishedOutboxSweeper {

    private static final Logger log = LoggerFactory.getLogger(PublishedOutboxSweeper.class);

    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final Clock clock;

    public PublishedOutboxSweeper(JdbcTemplate jdbcTemplate, AppProperties properties, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.outbox.redis.published-sweep-interval}")
    public void scheduledSweep() {
        try {
            int requeued = sweepStalePublished();
            if (requeued > 0) {
                log.warn("Re-queued {} stale PUBLISHED outbox events back to PENDING", requeued);
            }
        } catch (Exception ex) {
            log.error("Stale PUBLISHED outbox sweep failed", ex);
        }
    }

    @Transactional
    public int sweepStalePublished() {
        Instant now = Instant.now(clock);
        Instant staleBefore = now.minus(properties.getOutbox().getRedis().getPublishedStaleTimeout());
        int batchSize = properties.getOutbox().getBatchSize();

        List<UUID> requeuedIds = jdbcTemplate.queryForList(
            """
            WITH stale AS (
                SELECT id
                FROM outbox_events
                WHERE status = 'PUBLISHED'
                  AND published_at < ?
                ORDER BY seq ASC
                FOR UPDATE SKIP LOCKED
                LIMIT ?
            )
            UPDATE outbox_events o
            SET status = 'PENDING',
                published_at = NULL,
                next_attempt_at = ?
            FROM stale
            WHERE o.id = stale.id
            RETURNING o.id
            """,
            UUID.class,
            Timestamp.from(staleBefore),
            batchSize,
            Timestamp.from(now)
        );
        return requeuedIds.size();
    }
}
