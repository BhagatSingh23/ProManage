package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class RedisOutboxTopology {

    private final StringRedisTemplate redisTemplate;
    private final AppProperties properties;

    public RedisOutboxTopology(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public int shardCount() {
        return Math.max(1, properties.getOutbox().getRedis().getShardCount());
    }

    public int shardFor(String partitionKey) {
        String key = partitionKey == null ? "" : partitionKey;
        return Math.floorMod(key.hashCode(), shardCount());
    }

    public String streamKey(int shard) {
        return properties.getOutbox().getRedis().getStreamPrefix() + ":" + shard;
    }

    public String leaseKey(int shard) {
        return properties.getOutbox().getRedis().getStreamPrefix() + ":lease:" + shard;
    }

    public String dlqStream() {
        return properties.getOutbox().getRedis().getDlqStream();
    }

    public String consumerGroup() {
        return properties.getOutbox().getRedis().getConsumerGroup();
    }

    public void ensureConsumerGroup(String streamKey) {
        String group = consumerGroup();
        try {
            redisTemplate.execute((RedisCallback<Void>) connection -> {
                connection.streamCommands().xGroupCreate(
                    streamKey.getBytes(StandardCharsets.UTF_8),
                    group,
                    ReadOffset.from("0-0"),
                    true
                );
                return null;
            });
        } catch (Exception ex) {
            if (!containsBusyGroup(ex)) {
                throw ex;
            }
        }
    }

    private boolean containsBusyGroup(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur.getMessage() != null && cur.getMessage().contains("BUSYGROUP")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}
