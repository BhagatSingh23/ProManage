package com.promanage.common.outbox;

public interface OutboxDispatcher {

    int dispatchBatch();
}
