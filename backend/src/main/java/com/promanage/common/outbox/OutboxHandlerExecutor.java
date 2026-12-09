package com.promanage.common.outbox;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dispatches an outbox event to every matching {@link OutboxEventHandler}, recording
 * idempotency in {@code processed_events} per {@code (event_id, handler.consumerGroup())}.
 */
@Component
public class OutboxHandlerExecutor {

    private final List<OutboxEventHandler> handlers;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final TransactionTemplate newTx;

    public OutboxHandlerExecutor(
        List<OutboxEventHandler> handlers,
        JdbcTemplate jdbcTemplate,
        Clock clock,
        PlatformTransactionManager txManager
    ) {
        this.handlers = handlers;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public List<OutboxEventHandler> matchingHandlers(String eventType) {
        List<OutboxEventHandler> matching = handlers.stream()
            .filter(h -> h.supports(eventType))
            .sorted(Comparator.comparing(OutboxEventHandler::consumerGroup))
            .toList();
        if (matching.isEmpty()) {
            throw new IllegalStateException("No outbox handler registered for eventType=" + eventType);
        }
        return matching;
    }

    public void executeAll(OutboxEventRecord event) {
        List<OutboxEventHandler> matching = matchingHandlers(event.eventType());
        for (OutboxEventHandler handler : matching) {
            newTx.executeWithoutResult(status -> {
                int inserted = jdbcTemplate.update(
                    """
                    INSERT INTO processed_events (event_id, consumer_group, processed_at)
                    VALUES (?, ?, ?)
                    ON CONFLICT (event_id, consumer_group) DO NOTHING
                    """,
                    event.id(),
                    handler.consumerGroup(),
                    Timestamp.from(Instant.now(clock))
                );
                if (inserted > 0) {
                    handler.handle(event);
                }
            });
        }
    }
}
