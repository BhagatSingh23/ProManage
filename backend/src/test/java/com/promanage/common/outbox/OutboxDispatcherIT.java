package com.promanage.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@Import(IntegrationTestSupport.TestMailConfig.class)
class OutboxDispatcherIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("outbox");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.outbox.dispatcher", () -> "postgres");
        registry.add("app.outbox.max-attempts", () -> 3);
        registry.add("app.outbox.base-backoff", () -> "5s");
        registry.add("app.outbox.visibility-timeout", () -> "30s");
    }

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void retriesWithBackoffTransitionsToDeadAndReclaimsStaleProcessingLocks() {
        emailSender.clear();

        UUID retryUserId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, global_role, status)
            VALUES (?, 'retry@promanage.test', 'Retry User', 'EMPLOYEE', 'PENDING_ACTIVATION')
            """,
            retryUserId
        );

        UUID failingEventId = outboxPublisher.enqueue(
            null,
            "USER",
            retryUserId.toString(),
            retryUserId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", retryUserId.toString())
        );

        // Fail 3 consecutive attempts -> FAILED (1), FAILED (2), DEAD (3)
        emailSender.failNext(3);

        // Attempt 1
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        var afterAttempt1 = jdbcTemplate.queryForMap(
            "SELECT status, attempts, next_attempt_at, last_error FROM outbox_events WHERE id = ?",
            failingEventId
        );
        assertThat(afterAttempt1.get("status")).isEqualTo("FAILED");
        assertThat(afterAttempt1.get("attempts")).isEqualTo(1);
        assertThat(((Timestamp) afterAttempt1.get("next_attempt_at")).toInstant())
            .isAfter(Instant.now());
        assertThat((String) afterAttempt1.get("last_error")).contains("MailSendException");

        // Backoff guard: immediate dispatch does not re-claim before next_attempt_at
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(0);

        // Advance readiness -> Attempt 2
        jdbcTemplate.update(
            "UPDATE outbox_events SET next_attempt_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)),
            failingEventId
        );
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        var afterAttempt2 = jdbcTemplate.queryForMap(
            "SELECT status, attempts FROM outbox_events WHERE id = ?",
            failingEventId
        );
        assertThat(afterAttempt2.get("status")).isEqualTo("FAILED");
        assertThat(afterAttempt2.get("attempts")).isEqualTo(2);

        // Advance readiness -> Attempt 3 -> DEAD
        jdbcTemplate.update(
            "UPDATE outbox_events SET next_attempt_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)),
            failingEventId
        );
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        var afterAttempt3 = jdbcTemplate.queryForMap(
            "SELECT status, attempts, locked_by, locked_at FROM outbox_events WHERE id = ?",
            failingEventId
        );
        assertThat(afterAttempt3.get("status")).isEqualTo("DEAD");
        assertThat(afterAttempt3.get("attempts")).isEqualTo(3);
        assertThat(afterAttempt3.get("locked_by")).isNull();
        assertThat(afterAttempt3.get("locked_at")).isNull();

        // Stale PROCESSING lock reclaim test
        emailSender.clearFailures();
        UUID staleUserId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, global_role, status)
            VALUES (?, 'stale@promanage.test', 'Stale User', 'EMPLOYEE', 'PENDING_ACTIVATION')
            """,
            staleUserId
        );
        UUID staleEventId = outboxPublisher.enqueue(
            null,
            "USER",
            staleUserId.toString(),
            staleUserId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", staleUserId.toString())
        );

        // Simulate worker crash mid-processing 2 minutes ago (beyond 30s visibility timeout)
        jdbcTemplate.update(
            """
            UPDATE outbox_events
            SET status = 'PROCESSING',
                locked_by = 'crashed-worker',
                locked_at = ?,
                attempts = 1
            WHERE id = ?
            """,
            Timestamp.from(Instant.now().minusSeconds(120)),
            staleEventId
        );

        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        var reclaimed = jdbcTemplate.queryForMap(
            "SELECT status, attempts, processed_at FROM outbox_events WHERE id = ?",
            staleEventId
        );
        assertThat(reclaimed.get("status")).isEqualTo("DONE");
        assertThat(reclaimed.get("attempts")).isEqualTo(2);
        assertThat(reclaimed.get("processed_at")).isNotNull();
        assertThat(emailSender.latestTokenFor("stale@promanage.test")).isPresent();
    }
}
