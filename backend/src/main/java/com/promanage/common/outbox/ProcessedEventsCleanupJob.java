package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class ProcessedEventsCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ProcessedEventsCleanupJob.class);

    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final Clock clock;

    public ProcessedEventsCleanupJob(JdbcTemplate jdbcTemplate, AppProperties properties, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.outbox.redis.processed-events-cleanup-interval}")
    public void scheduledCleanup() {
        try {
            int deleted = cleanupExpired();
            if (deleted > 0) {
                log.info("Deleted {} expired processed_events rows", deleted);
            }
        } catch (Exception ex) {
            log.error("processed_events cleanup failed", ex);
        }
    }

    @Transactional
    public int cleanupExpired() {
        Instant cutoff = Instant.now(clock).minus(properties.getOutbox().getRedis().getProcessedEventsRetention());
        return jdbcTemplate.update(
            "DELETE FROM processed_events WHERE processed_at < ?",
            Timestamp.from(cutoff)
        );
    }
}
