package com.promanage.common.outbox;

import com.promanage.common.web.CorrelationIdFilter;
import com.promanage.config.AppProperties;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.StreamMessage;
import io.lettuce.core.XAutoClaimArgs;
import io.lettuce.core.api.async.RedisStreamAsyncCommands;
import io.lettuce.core.models.stream.ClaimedMessages;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class RedisStreamConsumer {

    private static final Logger log = LoggerFactory.getLogger(RedisStreamConsumer.class);

    private static final DefaultRedisScript<Long> ACQUIRE_OR_RENEW_LEASE_SCRIPT = new DefaultRedisScript<>(
        """
        local current = redis.call('GET', KEYS[1])
        if not current then
            redis.call('SET', KEYS[1], ARGV[1], 'PX', tonumber(ARGV[2]))
            return 1
        elseif current == ARGV[1] then
            redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[2]))
            return 1
        else
            return 0
        end
        """,
        Long.class
    );

    private static final DefaultRedisScript<Long> RELEASE_LEASE_SCRIPT = new DefaultRedisScript<>(
        """
        if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('DEL', KEYS[1])
        end
        return 0
        """,
        Long.class
    );

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final RedisOutboxTopology topology;
    private final OutboxHandlerExecutor handlerExecutor;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate newTx;
    private final String instanceConsumerId;

    public RedisStreamConsumer(
        JdbcTemplate jdbcTemplate,
        StringRedisTemplate redisTemplate,
        RedisOutboxTopology topology,
        OutboxHandlerExecutor handlerExecutor,
        AppProperties properties,
        Clock clock,
        PlatformTransactionManager txManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.topology = topology;
        this.handlerExecutor = handlerExecutor;
        this.properties = properties;
        this.clock = clock;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.instanceConsumerId = resolveStableConsumerId(properties);
    }

    private static String resolveStableConsumerId(AppProperties properties) {
        String configured = properties.getOutbox().getRedis().getConsumerName();
        if (StringUtils.hasText(configured)) {
            return configured.trim();
        }
        String hostname = System.getenv("HOSTNAME");
        if (StringUtils.hasText(hostname)) {
            return hostname.trim();
        }
        return "worker-1";
    }

    public String getInstanceConsumerId() {
        return instanceConsumerId;
    }

    @Scheduled(fixedDelayString = "${app.outbox.redis.stale-consumer-cleanup-interval}")
    public void scheduledConsumerCleanup() {
        try {
            cleanupStaleConsumersAllShards(properties.getOutbox().getRedis().getStaleConsumerTimeout());
        } catch (Exception ex) {
            log.warn("Stale Redis consumer cleanup failed", ex);
        }
    }

    public int cleanupStaleConsumersAllShards(Duration minIdle) {
        int removed = 0;
        for (int shard = 0; shard < topology.shardCount(); shard++) {
            removed += cleanupStaleConsumers(shard, minIdle, instanceConsumerId);
        }
        return removed;
    }

    public int cleanupStaleConsumers(int shard, Duration minIdle, String keepConsumerId) {
        String streamKey = topology.streamKey(shard);
        if (!Boolean.TRUE.equals(redisTemplate.hasKey(streamKey))) {
            return 0;
        }
        String group = topology.consumerGroup();
        StreamInfo.XInfoConsumers consumers = redisTemplate.opsForStream().consumers(streamKey, group);
        if (consumers == null) {
            return 0;
        }
        int removed = 0;
        for (StreamInfo.XInfoConsumer info : consumers) {
            String name = info.consumerName();
            if (name.equals(keepConsumerId)) {
                continue;
            }
            if (info.pendingCount() == 0 && info.idleTime().compareTo(minIdle) >= 0) {
                Boolean deleted = redisTemplate.opsForStream()
                    .deleteConsumer(streamKey, Consumer.from(group, name));
                if (Boolean.TRUE.equals(deleted)) {
                    removed++;
                }
            }
        }
        return removed;
    }

    @Scheduled(fixedDelayString = "${app.outbox.redis.consumer-poll-interval}")
    public void scheduledConsume() {
        try {
            consumeAllShardsOnce();
        } catch (Exception ex) {
            log.error("Redis stream consumer cycle failed", ex);
        }
    }

    @PreDestroy
    public void releaseLeasesOnShutdown() {
        for (int shard = 0; shard < topology.shardCount(); shard++) {
            releaseLease(shard, instanceConsumerId);
        }
    }

    public int consumeAllShardsOnce() {
        int total = 0;
        for (int shard = 0; shard < topology.shardCount(); shard++) {
            total += consumeShardOnce(shard, instanceConsumerId);
        }
        return total;
    }

    public int consumeShardOnce(int shard, String consumerId) {
        if (!acquireOrRenewLease(shard, consumerId)) {
            return 0;
        }
        String streamKey = topology.streamKey(shard);
        topology.ensureConsumerGroup(streamKey);

        int processed = 0;
        Duration minIdle = properties.getOutbox().getRedis().getLeaseTtl();
        int batchSize = properties.getOutbox().getBatchSize();
        String group = topology.consumerGroup();

        // 1) XAUTOCLAIM expired PEL messages only while holding the shard lease & after lease-TTL idle
        List<MapRecord<String, Object, Object>> claimedRecords = autoClaimExpired(
            streamKey, group, consumerId, minIdle, batchSize
        );
        for (MapRecord<String, Object, Object> rec : claimedRecords) {
            if (!acquireOrRenewLease(shard, consumerId)) {
                return processed;
            }
            processRecord(streamKey, group, rec);
            processed++;
        }

        // 2) Read newly published messages for this shard
        while (acquireOrRenewLease(shard, consumerId)) {
            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(group, consumerId),
                StreamReadOptions.empty().count(batchSize),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed())
            );
            if (records == null || records.isEmpty()) {
                break;
            }
            for (MapRecord<String, Object, Object> rec : records) {
                if (!acquireOrRenewLease(shard, consumerId)) {
                    return processed;
                }
                processRecord(streamKey, group, rec);
                processed++;
            }
        }
        return processed;
    }

    @SuppressWarnings("unchecked")
    private List<MapRecord<String, Object, Object>> autoClaimExpired(
        String streamKey,
        String group,
        String consumerId,
        Duration minIdle,
        int batchSize
    ) {
        return redisTemplate.execute((RedisCallback<List<MapRecord<String, Object, Object>>>) connection -> {
            Object nativeConn = connection.getNativeConnection();
            if (nativeConn instanceof RedisStreamAsyncCommands<?, ?> rawAsync) {
                RedisStreamAsyncCommands<byte[], byte[]> async = (RedisStreamAsyncCommands<byte[], byte[]>) rawAsync;
                XAutoClaimArgs<byte[]> args = XAutoClaimArgs.Builder
                    .xautoclaim(
                        io.lettuce.core.Consumer.from(
                            group.getBytes(StandardCharsets.UTF_8),
                            consumerId.getBytes(StandardCharsets.UTF_8)
                        ),
                        minIdle,
                        "0-0"
                    )
                    .count(batchSize);
                try {
                    RedisFuture<ClaimedMessages<byte[], byte[]>> future = async.xautoclaim(
                        streamKey.getBytes(StandardCharsets.UTF_8),
                        args
                    );
                    ClaimedMessages<byte[], byte[]> claimed = future.get();
                    List<MapRecord<String, Object, Object>> out = new ArrayList<>();
                    if (claimed != null && claimed.getMessages() != null) {
                        for (StreamMessage<byte[], byte[]> msg : claimed.getMessages()) {
                            Map<Object, Object> body = new LinkedHashMap<>();
                            if (msg.getBody() != null) {
                                msg.getBody().forEach((k, v) -> body.put(
                                    new String(k, StandardCharsets.UTF_8),
                                    new String(v, StandardCharsets.UTF_8)
                                ));
                            }
                            out.add(StreamRecords.mapBacked(body)
                                .withStreamKey(streamKey)
                                .withId(RecordId.of(msg.getId())));
                        }
                    }
                    return out;
                } catch (Exception ex) {
                    throw new IllegalStateException("XAUTOCLAIM failed on " + streamKey, ex);
                }
            }

            List<MapRecord<String, Object, Object>> fallback = new ArrayList<>();
            PendingMessages pending = redisTemplate.opsForStream()
                .pending(streamKey, group, Range.unbounded(), batchSize);
            if (pending != null) {
                for (PendingMessage pm : pending) {
                    if (pm.getElapsedTimeSinceLastDelivery().compareTo(minIdle) >= 0) {
                        List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream()
                            .claim(streamKey, group, consumerId, minIdle, pm.getId());
                        if (claimed != null) {
                            fallback.addAll(claimed);
                        }
                    }
                }
            }
            return fallback;
        });
    }

    public boolean acquireOrRenewLease(int shard, String consumerId) {
        long leaseMs = Math.max(100L, properties.getOutbox().getRedis().getLeaseTtl().toMillis());
        Long res = redisTemplate.execute(
            ACQUIRE_OR_RENEW_LEASE_SCRIPT,
            List.of(topology.leaseKey(shard)),
            consumerId,
            String.valueOf(leaseMs)
        );
        return res != null && res == 1L;
    }

    public void releaseLease(int shard, String consumerId) {
        try {
            redisTemplate.execute(RELEASE_LEASE_SCRIPT, List.of(topology.leaseKey(shard)), consumerId);
        } catch (Exception ex) {
            log.debug("Ignoring lease release failure for shard {}", shard, ex);
        }
    }

    private void processRecord(String streamKey, String group, MapRecord<String, Object, Object> rec) {
        OutboxEventRecord event = toEventRecord(rec.getValue());
        String previousCid = MDC.get(CorrelationIdFilter.MDC_KEY);
        if (StringUtils.hasText(event.correlationId())) {
            MDC.put(CorrelationIdFilter.MDC_KEY, event.correlationId());
        }
        try {
            handlerExecutor.executeAll(event);
            newTx.executeWithoutResult(status -> jdbcTemplate.update(
                """
                UPDATE outbox_events
                SET status = 'DONE',
                    locked_by = NULL,
                    locked_at = NULL,
                    last_error = NULL,
                    processed_at = COALESCE(processed_at, ?)
                WHERE id = ?
                """,
                Timestamp.from(Instant.now(clock)),
                event.id()
            ));
            redisTemplate.opsForStream().acknowledge(streamKey, group, rec.getId());
        } catch (Exception ex) {
            log.warn("Redis outbox consumer failed event {} ({}): {}", event.id(), event.eventType(), ex.getMessage());
            newTx.executeWithoutResult(status -> handleFailure(streamKey, group, rec, event, ex));
        } finally {
            if (previousCid != null) {
                MDC.put(CorrelationIdFilter.MDC_KEY, previousCid);
            } else {
                MDC.remove(CorrelationIdFilter.MDC_KEY);
            }
        }
    }

    private void handleFailure(
        String streamKey,
        String group,
        MapRecord<String, Object, Object> rec,
        OutboxEventRecord event,
        Exception ex
    ) {
        String message = OutboxBackoffPolicy.truncateError(ex);
        Map<String, Object> updated = jdbcTemplate.queryForMap(
            """
            UPDATE outbox_events
            SET attempts = attempts + 1,
                last_error = ?
            WHERE id = ?
            RETURNING attempts, max_attempts
            """,
            message,
            event.id()
        );
        int attempts = ((Number) updated.get("attempts")).intValue();
        int maxAttempts = ((Number) updated.get("max_attempts")).intValue();

        if (attempts >= maxAttempts) {
            Map<String, String> dlqFields = new LinkedHashMap<>();
            dlqFields.put("eventId", event.id().toString());
            dlqFields.put("eventType", event.eventType());
            dlqFields.put("partitionKey", event.partitionKey());
            dlqFields.put("aggregateType", event.aggregateType());
            dlqFields.put("aggregateId", event.aggregateId());
            dlqFields.put("payload", event.payloadJson());
            dlqFields.put("attempts", String.valueOf(attempts));
            dlqFields.put("lastError", message);
            dlqFields.put("originalStream", streamKey);
            dlqFields.put("originalMessageId", rec.getId().getValue());
            dlqFields.put("failedAt", Instant.now(clock).toString());

            redisTemplate.opsForStream().add(StreamRecords.string(dlqFields).withStreamKey(topology.dlqStream()));
            jdbcTemplate.update(
                """
                UPDATE outbox_events
                SET status = 'DEAD',
                    locked_by = NULL,
                    locked_at = NULL,
                    last_error = ?
                WHERE id = ?
                """,
                message,
                event.id()
            );
            redisTemplate.opsForStream().acknowledge(streamKey, group, rec.getId());
        } else {
            Instant nextAttempt = OutboxBackoffPolicy.computeNextAttempt(clock, properties, attempts);
            jdbcTemplate.update(
                """
                UPDATE outbox_events
                SET status = 'FAILED',
                    next_attempt_at = ?,
                    locked_by = NULL,
                    locked_at = NULL,
                    last_error = ?
                WHERE id = ?
                """,
                Timestamp.from(nextAttempt),
                message,
                event.id()
            );
            redisTemplate.opsForStream().acknowledge(streamKey, group, rec.getId());
        }
    }

    private OutboxEventRecord toEventRecord(Map<Object, Object> raw) {
        UUID id = UUID.fromString(str(raw.get("eventId")));
        String pidStr = str(raw.get("projectId"));
        UUID projectId = StringUtils.hasText(pidStr) ? UUID.fromString(pidStr) : null;
        String cid = str(raw.get("correlationId"));
        return new OutboxEventRecord(
            id,
            projectId,
            str(raw.get("aggregateType")),
            str(raw.get("aggregateId")),
            str(raw.get("partitionKey")),
            str(raw.get("eventType")),
            str(raw.get("payload")),
            Integer.parseInt(str(raw.get("attempts"))),
            Integer.parseInt(str(raw.get("maxAttempts"))),
            StringUtils.hasText(cid) ? cid : null
        );
    }

    private String str(Object val) {
        return val == null ? "" : val.toString();
    }
}
