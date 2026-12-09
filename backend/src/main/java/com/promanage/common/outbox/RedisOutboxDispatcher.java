package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class RedisOutboxDispatcher implements OutboxDispatcher {

    private final RedisOutboxRelay relay;
    private final RedisStreamConsumer consumer;
    private final AppProperties properties;

    public RedisOutboxDispatcher(
        RedisOutboxRelay relay,
        RedisStreamConsumer consumer,
        AppProperties properties
    ) {
        this.relay = relay;
        this.consumer = consumer;
        this.properties = properties;
    }

    @Override
    public int dispatchBatch() {
        int total = 0;
        int limit = Math.max(1, properties.getOutbox().getBatchSize());
        while (total < limit) {
            int published = relay.publishBatch();
            int consumed = consumer.consumeAllShardsOnce();
            if (published == 0 && consumed == 0) {
                break;
            }
            total += published > 0 ? published : consumed;
        }
        return total;
    }
}
