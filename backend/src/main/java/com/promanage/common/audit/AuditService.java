package com.promanage.common.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.web.CorrelationIdFilter;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AuditService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AuditService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public UUID record(
        UUID projectId,
        UUID actorUserId,
        String actorEmail,
        String action,
        String targetType,
        String targetId,
        String ipAddress,
        Map<String, Object> metadata
    ) {
        UUID id = UUID.randomUUID();
        String metadataJson = serialize(metadata == null ? Map.of() : metadata);
        jdbcTemplate.update(
            """
            INSERT INTO audit_logs (
                id, project_id, actor_user_id, actor_email, action,
                target_type, target_id, correlation_id, ip_address, metadata, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            """,
            id,
            projectId,
            actorUserId,
            actorEmail,
            action,
            targetType,
            targetId,
            CorrelationIdFilter.currentOrGenerate(),
            ipAddress,
            metadataJson,
            java.sql.Timestamp.from(Instant.now(clock))
        );
        return id;
    }

    private String serialize(Map<String, Object> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize audit metadata", e);
        }
    }
}
