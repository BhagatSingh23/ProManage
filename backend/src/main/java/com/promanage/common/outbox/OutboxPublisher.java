package com.promanage.common.outbox;

import java.util.Map;
import java.util.UUID;

public interface OutboxPublisher {

    UUID enqueue(
        UUID projectId,
        String aggregateType,
        String aggregateId,
        String partitionKey,
        String eventType,
        Map<String, Object> payload
    );
}
