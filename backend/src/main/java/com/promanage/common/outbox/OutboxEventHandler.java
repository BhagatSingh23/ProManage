package com.promanage.common.outbox;

public interface OutboxEventHandler {

    boolean supports(String eventType);

    void handle(OutboxEventRecord event);

    /**
     * Distinct consumer_group key recorded in {@code processed_events} for this handler.
     */
    default String consumerGroup() {
        return getClass().getSimpleName();
    }
}
