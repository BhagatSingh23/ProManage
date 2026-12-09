package com.promanage.common.outbox;

import java.util.UUID;

public record OutboxEventRecord(
    UUID id,
    UUID projectId,
    String aggregateType,
    String aggregateId,
    String partitionKey,
    String eventType,
    String payloadJson,
    int attempts,
    int maxAttempts,
    String correlationId
) {}
