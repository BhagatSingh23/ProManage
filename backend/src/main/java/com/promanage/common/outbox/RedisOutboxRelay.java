package com.promanage.common.outbox;

import com.promanage.config.AppProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "app.outbox.dispatcher", havingValue = "redis", matchIfMissing = true)
public class RedisOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(RedisOutboxRelay.class);

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final RedisOutboxTopology topology;
    private final AppProperties properties;
    private final Clock clock;
    private final TransactionTemplate newTx;

    public RedisOutboxRelay(
        JdbcTemplate jdbcTemplate,
        StringRedisTemplate redisTemplate,
        RedisOutboxTopology topology,
        AppProperties properties,
        Clock clock,
        PlatformTransactionManager txManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.topology = topology;
        this.properties = properties;
        this.clock = clock;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval}")
    public void scheduledRelay() {
        try {
            int rounds = 0;
            while (rounds < 20 && publishBatch() > 0) {
                rounds++;
            }
        } catch (Exception ex) {
            log.error("Redis outbox relay cycle failed", ex);
        }
    }

    public int publishBatch() {
        Integer count = newTx.execute(status -> publishNextHeadBatch());
        return count != null ? count : 0;
    }

    private int publishNextHeadBatch() {
        Instant now = Instant.now(clock);
        int batchSize = properties.getOutbox().getBatchSize();

        List<RelayRow> rows = jdbcTemplate.query(
            """
            WITH head AS (
                SELECT o.id
                FROM outbox_events o
                WHERE o.status IN ('PENDING', 'FAILED')
                  AND o.next_attempt_at <= ?
                  AND NOT EXISTS (
                      SELECT 1 FROM outbox_events prev
                      WHERE prev.partition_key = o.partition_key
                        AND prev.seq < o.seq
                        AND prev.status IN ('PENDING', 'PROCESSING', 'FAILED')
                  )
                ORDER BY o.seq ASC
                FOR UPDATE OF o SKIP LOCKED
                LIMIT ?
            )
            SELECT o.id, o.seq, o.project_id, o.aggregate_type, o.aggregate_id,
                   o.partition_key, o.event_type, o.payload::text AS payload_json,
                   o.attempts, o.max_attempts, o.correlation_id
            FROM outbox_events o
            JOIN head ON head.id = o.id
            ORDER BY o.seq ASC
            """,
            (rs, rowNum) -> new RelayRow(
                new OutboxEventRecord(
                    rs.getObject("id", UUID.class),
                    rs.getObject("project_id", UUID.class),
                    rs.getString("aggregate_type"),
                    rs.getString("aggregate_id"),
                    rs.getString("partition_key"),
                    rs.getString("event_type"),
                    rs.getString("payload_json"),
                    rs.getInt("attempts"),
                    rs.getInt("max_attempts"),
                    rs.getString("correlation_id")
                ),
                rs.getLong("seq")
            ),
            Timestamp.from(now),
            batchSize
        );

        if (rows.isEmpty()) {
            return 0;
        }

        Timestamp publishedAt = Timestamp.from(Instant.now(clock));
        for (RelayRow row : rows) {
            OutboxEventRecord event = row.record();
            int shard = topology.shardFor(event.partitionKey());
            String streamKey = topology.streamKey(shard);
            topology.ensureConsumerGroup(streamKey);

            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("eventId", event.id().toString());
            fields.put("seq", String.valueOf(row.seq()));
            fields.put("projectId", event.projectId() == null ? "" : event.projectId().toString());
            fields.put("aggregateType", event.aggregateType());
            fields.put("aggregateId", event.aggregateId());
            fields.put("partitionKey", event.partitionKey());
            fields.put("eventType", event.eventType());
            fields.put("payload", event.payloadJson());
            fields.put("attempts", String.valueOf(event.attempts()));
            fields.put("maxAttempts", String.valueOf(event.maxAttempts()));
            fields.put("correlationId", event.correlationId() == null ? "" : event.correlationId());

            redisTemplate.opsForStream().add(StreamRecords.string(fields).withStreamKey(streamKey));

            jdbcTemplate.update(
                """
                UPDATE outbox_events
                SET status = 'PUBLISHED',
                    published_at = ?,
                    locked_by = NULL,
                    locked_at = NULL
                WHERE id = ?
                """,
                publishedAt,
                event.id()
            );
        }

        return rows.size();
    }

    private record RelayRow(OutboxEventRecord record, long seq) {}
}
