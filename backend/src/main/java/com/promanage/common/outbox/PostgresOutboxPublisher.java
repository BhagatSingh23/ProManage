package com.promanage.common.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.web.CorrelationIdFilter;
import com.promanage.config.AppProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class PostgresOutboxPublisher implements OutboxPublisher {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final Clock clock;

    public PostgresOutboxPublisher(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AppProperties properties,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public UUID enqueue(
        UUID projectId,
        String aggregateType,
        String aggregateId,
        String partitionKey,
        String eventType,
        Map<String, Object> payload
    ) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now(clock));
        String payloadJson = serialize(payload == null ? Map.of() : payload);
        jdbcTemplate.update(
            """
            INSERT INTO outbox_events (
                id, project_id, aggregate_type, aggregate_id, partition_key,
                event_type, payload, status, attempts, max_attempts,
                next_attempt_at, correlation_id, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, 'PENDING', 0, ?, ?, ?, ?)
            """,
            id,
            projectId,
            aggregateType,
            aggregateId,
            partitionKey,
            eventType,
            payloadJson,
            properties.getOutbox().getMaxAttempts(),
            now,
            CorrelationIdFilter.currentOrGenerate(),
            now
        );
        return id;
    }

    private String serialize(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize outbox payload", e);
        }
    }
}
