package com.promanage.admin;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class AdminDtos {

    private AdminDtos() {}

    public record AuditLogResponse(
        UUID id,
        UUID projectId,
        UUID actorUserId,
        String actorEmail,
        String action,
        String targetType,
        String targetId,
        String correlationId,
        String ipAddress,
        Map<String, Object> metadata,
        Instant createdAt
    ) {}

    public record DeadOutboxEventResponse(
        UUID id,
        UUID projectId,
        String aggregateType,
        String aggregateId,
        String partitionKey,
        String eventType,
        int attempts,
        int maxAttempts,
        String lastError,
        Instant createdAt,
        Instant processedAt
    ) {}

    public record DlqSummaryResponse(
        long deadPostgresCount,
        long dlqStreamLength,
        String dlqStreamKey,
        String dlqStreamNote
    ) {}
}
