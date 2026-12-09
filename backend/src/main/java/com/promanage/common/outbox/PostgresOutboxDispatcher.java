package com.promanage.common.outbox;

import com.promanage.common.web.CorrelationIdFilter;
import com.promanage.config.AppProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "postgres")
public class PostgresOutboxDispatcher implements OutboxDispatcher {

    private static final Logger log = LoggerFactory.getLogger(PostgresOutboxDispatcher.class);

    private final JdbcTemplate jdbcTemplate;
    private final OutboxHandlerExecutor handlerExecutor;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate newTx;
    private final String instanceId = "backend-" + UUID.randomUUID().toString().substring(0, 8);

    public PostgresOutboxDispatcher(
        JdbcTemplate jdbcTemplate,
        OutboxHandlerExecutor handlerExecutor,
        AppProperties properties,
        Clock clock,
        PlatformTransactionManager txManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.handlerExecutor = handlerExecutor;
        this.properties = properties;
        this.clock = clock;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval}")
    public void scheduledDispatch() {
        try {
            dispatchBatch();
        } catch (Exception ex) {
            log.error("Outbox dispatcher cycle failed", ex);
        }
    }

    @Override
    public int dispatchBatch() {
        List<OutboxEventRecord> claimed = newTx.execute(status -> claimNextBatch());
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }
        for (OutboxEventRecord event : claimed) {
            processSingle(event);
        }
        return claimed.size();
    }

    private List<OutboxEventRecord> claimNextBatch() {
        Instant now = Instant.now(clock);
        Instant staleBefore = now.minus(properties.getOutbox().getVisibilityTimeout());
        int batchSize = properties.getOutbox().getBatchSize();

        return jdbcTemplate.query(
            """
            WITH claimed AS (
                SELECT id
                FROM outbox_events
                WHERE (status IN ('PENDING', 'FAILED') AND next_attempt_at <= ?)
                   OR (status = 'PROCESSING' AND locked_at < ?)
                ORDER BY created_at ASC
                FOR UPDATE SKIP LOCKED
                LIMIT ?
            )
            UPDATE outbox_events o
            SET status = 'PROCESSING',
                locked_by = ?,
                locked_at = ?,
                attempts = o.attempts + 1
            FROM claimed
            WHERE o.id = claimed.id
            RETURNING o.id, o.project_id, o.aggregate_type, o.aggregate_id, o.partition_key,
                      o.event_type, o.payload::text AS payload_json, o.attempts, o.max_attempts,
                      o.correlation_id
            """,
            (rs, rowNum) -> new OutboxEventRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("aggregate_type"),
                rs.getString("aggregate_id"),
                rs.getString("partition_key"),
                rs.getString("event_type"),
                rs.getString("payload_json"),
                rs.getInt("attempts"),
                rs.getInt("max_attempts"),
                rs.getString("correlation_id")
            ),
            Timestamp.from(now),
            Timestamp.from(staleBefore),
            batchSize,
            instanceId,
            Timestamp.from(now)
        );
    }

    private void processSingle(OutboxEventRecord event) {
        String previousCid = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (event.correlationId() != null) {
            MDC.put(CorrelationIdFilter.MDC_KEY, event.correlationId());
        }
        try {
            if (event.attempts() > event.maxAttempts()) {
                newTx.executeWithoutResult(status ->
                    markDead(event.id(), "Exceeded max attempts during stale lock reclaim")
                );
                return;
            }
            handlerExecutor.executeAll(event);
            newTx.executeWithoutResult(status -> markDone(event.id()));
        } catch (Exception ex) {
            log.warn(
                "Outbox event {} ({}) attempt {}/{} failed: {}",
                event.id(),
                event.eventType(),
                event.attempts(),
                event.maxAttempts(),
                ex.getMessage()
            );
            newTx.executeWithoutResult(status -> handleFailure(event, ex));
        } finally {
            if (previousCid != null) {
                MDC.put(CorrelationIdFilter.MDC_KEY, previousCid);
            } else {
                MDC.remove(CorrelationIdFilter.MDC_KEY);
            }
        }
    }

    private void markDone(UUID id) {
        jdbcTemplate.update(
            """
            UPDATE outbox_events
            SET status = 'DONE',
                locked_by = NULL,
                locked_at = NULL,
                last_error = NULL,
                processed_at = ?
            WHERE id = ?
            """,
            Timestamp.from(Instant.now(clock)),
            id
        );
    }

    private void handleFailure(OutboxEventRecord event, Exception ex) {
        String message = OutboxBackoffPolicy.truncateError(ex);
        if (event.attempts() >= event.maxAttempts()) {
            markDead(event.id(), message);
            return;
        }
        Instant nextAttempt = OutboxBackoffPolicy.computeNextAttempt(clock, properties, event.attempts());
        jdbcTemplate.update(
            """
            UPDATE outbox_events
            SET status = 'FAILED',
                next_attempt_at = ?,
                locked_by = NULL,
                locked_at = NULL,
                last_error = ?
            WHERE id = ?
            """,
            Timestamp.from(nextAttempt),
            message,
            event.id()
        );
    }

    private void markDead(UUID id, String message) {
        jdbcTemplate.update(
            """
            UPDATE outbox_events
            SET status = 'DEAD',
                locked_by = NULL,
                locked_at = NULL,
                last_error = ?
            WHERE id = ?
            """,
            message,
            id
        );
    }
}
