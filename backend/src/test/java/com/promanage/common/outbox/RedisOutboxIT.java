package com.promanage.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@DisabledIfSystemProperty(named = "app.outbox.dispatcher", matches = "postgres")
@Import(IntegrationTestSupport.TestMailConfig.class)
class RedisOutboxIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("redisoutbox");
    private static final String PREFIX = "promanage:test:" + UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.outbox.dispatcher", () -> "redis");
        registry.add("app.outbox.max-attempts", () -> 3);
        registry.add("app.outbox.base-backoff", () -> "2s");
        registry.add("app.outbox.redis.shard-count", () -> 4);
        registry.add("app.outbox.redis.stream-prefix", () -> PREFIX + ":shard");
        registry.add("app.outbox.redis.dlq-stream", () -> PREFIX + ":dlq");
        registry.add("app.outbox.redis.consumer-group", () -> "test-workers");
        registry.add("app.outbox.redis.lease-ttl", () -> "600ms");
        registry.add("app.outbox.redis.published-stale-timeout", () -> "30s");
        registry.add("app.outbox.redis.processed-events-retention", () -> "7d");
    }

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private RedisOutboxRelay relay;

    @Autowired
    private RedisStreamConsumer consumer;

    @Autowired
    private RedisOutboxTopology topology;

    @Autowired
    private PublishedOutboxSweeper sweeper;

    @Autowired
    private ProcessedEventsCleanupJob cleanupJob;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void resetState() {
        emailSender.clear();
        jdbcTemplate.update("DELETE FROM outbox_events");
        jdbcTemplate.update("DELETE FROM processed_events");
        for (int s = 0; s < topology.shardCount(); s++) {
            redisTemplate.delete(topology.streamKey(s));
            redisTemplate.delete(topology.leaseKey(s));
        }
        redisTemplate.delete(topology.dlqStream());
    }

    @Test
    void concurrentRelayPreservesPerPartitionSeqOrderInRedisStream() throws Exception {
        String partitionKey = "team-" + UUID.randomUUID();
        int total = 12;
        List<Long> expectedSeqs = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            UUID id = outboxPublisher.enqueue(
                null,
                "TEAM",
                partitionKey,
                partitionKey,
                OutboxEventType.TEAM_MEMBER_ADDED,
                Map.of("index", i)
            );
            Long seq = jdbcTemplate.queryForObject(
                "SELECT seq FROM outbox_events WHERE id = ?",
                Long.class,
                id
            );
            expectedSeqs.add(seq);
        }

        // Run 4 concurrent relay threads hammering publishBatch() until all 12 events are published
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch start = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger publishedTotal = new java.util.concurrent.atomic.AtomicInteger(0);
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    int sum = 0;
                    while (publishedTotal.get() < total && System.nanoTime() < deadlineNanos) {
                        int n = relay.publishBatch();
                        if (n > 0) {
                            sum += n;
                            publishedTotal.addAndGet(n);
                        } else {
                            Thread.yield();
                        }
                    }
                    return sum;
                }));
            }
            ready.await();
            start.countDown();

            int totalPublished = 0;
            for (Future<Integer> f : futures) {
                totalPublished += f.get();
            }
            assertThat(totalPublished).isEqualTo(total);
        } finally {
            pool.shutdownNow();
        }

        int shard = topology.shardFor(partitionKey);
        List<MapRecord<String, Object, Object>> streamRecords = redisTemplate.opsForStream()
            .range(topology.streamKey(shard), Range.unbounded());
        assertThat(streamRecords).hasSize(total);

        List<Long> streamSeqs = streamRecords.stream()
            .map(r -> Long.parseLong(r.getValue().get("seq").toString()))
            .toList();
        assertThat(streamSeqs).containsExactlyElementsOf(expectedSeqs);
    }

    @Test
    void leaseHandoffAndXautoclaimOnlyAfterLeaseExpiry() throws Exception {
        UUID userId = insertPendingUser("handoff@promanage.test");
        String partitionKey = userId.toString();
        int shard = topology.shardFor(partitionKey);
        String streamKey = topology.streamKey(shard);

        UUID eventId = outboxPublisher.enqueue(
            null,
            "USER",
            userId.toString(),
            partitionKey,
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", userId.toString())
        );
        assertThat(relay.publishBatch()).isEqualTo(1);

        // Consumer A acquires lease and reads message into PEL without acknowledging (simulates crash before commit)
        assertThat(consumer.acquireOrRenewLease(shard, "consumer-a")).isTrue();
        List<MapRecord<String, Object, Object>> readByA = redisTemplate.opsForStream().read(
            Consumer.from(topology.consumerGroup(), "consumer-a"),
            StreamReadOptions.empty().count(1),
            StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        assertThat(readByA).hasSize(1);

        // While Consumer A holds the active lease, Consumer B cannot steal or XAUTOCLAIM
        assertThat(consumer.consumeShardOnce(shard, "consumer-b")).isZero();
        assertThat(emailSender.latestTokenFor("handoff@promanage.test")).isEmpty();

        // Wait for 600ms lease TTL to expire
        Thread.sleep(750);

        // Now Consumer B acquires the lease, XAUTOCLAIMs the idle PEL entry, processes it, and XACKs
        assertThat(consumer.consumeShardOnce(shard, "consumer-b")).isEqualTo(1);
        assertThat(emailSender.latestTokenFor("handoff@promanage.test")).isPresent();

        String dbStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM outbox_events WHERE id = ?",
            String.class,
            eventId
        );
        assertThat(dbStatus).isEqualTo("DONE");

        PendingMessages remainingPel = redisTemplate.opsForStream()
            .pending(streamKey, topology.consumerGroup(), Range.unbounded(), 10);
        assertThat(remainingPel).isEmpty();
    }

    @Test
    void killBeforeAckAfterCommitDoesNotDuplicateHandlerExecution() throws Exception {
        UUID userId = insertPendingUser("killack@promanage.test");
        String partitionKey = userId.toString();
        int shard = topology.shardFor(partitionKey);
        String streamKey = topology.streamKey(shard);

        UUID eventId = outboxPublisher.enqueue(
            null,
            "USER",
            userId.toString(),
            partitionKey,
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", userId.toString())
        );
        assertThat(relay.publishBatch()).isEqualTo(1);

        // Worker-1 acquires lease, reads into PEL, commits processed_events + DONE, then "crashes" before XACK
        assertThat(consumer.acquireOrRenewLease(shard, "worker-1")).isTrue();
        List<MapRecord<String, Object, Object>> readByW1 = redisTemplate.opsForStream().read(
            Consumer.from(topology.consumerGroup(), "worker-1"),
            StreamReadOptions.empty().count(1),
            StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        assertThat(readByW1).hasSize(1);
        jdbcTemplate.update(
            "INSERT INTO processed_events (event_id, consumer_group, processed_at) VALUES (?, ?, now())",
            eventId,
            com.promanage.auth.UserEmailOutboxHandler.class.getSimpleName()
        );
        jdbcTemplate.update(
            "UPDATE outbox_events SET status = 'DONE', processed_at = now() WHERE id = ?",
            eventId
        );
        int emailsBeforeReclaim = emailSender.getSent().size();

        Thread.sleep(750);

        // Worker-2 XAUTOCLAIMs after lease expiry, sees processed_events row, skips handler, and XACKs
        assertThat(consumer.consumeShardOnce(shard, "worker-2")).isEqualTo(1);
        assertThat(emailSender.getSent()).hasSize(emailsBeforeReclaim);

        PendingMessages remainingPel = redisTemplate.opsForStream()
            .pending(streamKey, topology.consumerGroup(), Range.unbounded(), 10);
        assertThat(remainingPel).isEmpty();
    }

    @Test
    void stuckPublishedSweeperRequeuesOnlyStaleRows() {
        UUID staleId = outboxPublisher.enqueue(
            null, "TEAM", "stale", "stale-part",
            OutboxEventType.TEAM_CREATED, Map.of("k", "stale")
        );
        UUID freshId = outboxPublisher.enqueue(
            null, "TEAM", "fresh", "fresh-part",
            OutboxEventType.TEAM_CREATED, Map.of("k", "fresh")
        );

        jdbcTemplate.update(
            "UPDATE outbox_events SET status = 'PUBLISHED', published_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(120)),
            staleId
        );
        jdbcTemplate.update(
            "UPDATE outbox_events SET status = 'PUBLISHED', published_at = ? WHERE id = ?",
            Timestamp.from(Instant.now()),
            freshId
        );

        int swept = sweeper.sweepStalePublished();
        assertThat(swept).isEqualTo(1);

        String staleStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM outbox_events WHERE id = ?", String.class, staleId);
        String freshStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM outbox_events WHERE id = ?", String.class, freshId);
        assertThat(staleStatus).isEqualTo("PENDING");
        assertThat(freshStatus).isEqualTo("PUBLISHED");

        // Swept row can now be relayed and consumed to DONE
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        String afterDispatch = jdbcTemplate.queryForObject(
            "SELECT status FROM outbox_events WHERE id = ?", String.class, staleId);
        assertThat(afterDispatch).isEqualTo("DONE");
    }

    @Test
    void failingEventRetriesWithBackoffAndTransitionsToDlqAndDead() {
        UUID userId = insertPendingUser("dlq@promanage.test");
        UUID eventId = outboxPublisher.enqueue(
            null,
            "USER",
            userId.toString(),
            userId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", userId.toString())
        );
        int shard = topology.shardFor(userId.toString());

        emailSender.failNext(3);

        // Attempt 1 -> FAILED with backoff
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        Map<String, Object> attempt1 = jdbcTemplate.queryForMap(
            "SELECT status, attempts, next_attempt_at, last_error FROM outbox_events WHERE id = ?",
            eventId
        );
        assertThat(attempt1.get("status")).isEqualTo("FAILED");
        assertThat(attempt1.get("attempts")).isEqualTo(1);
        assertThat(((Timestamp) attempt1.get("next_attempt_at")).toInstant()).isAfter(Instant.now());
        assertThat((String) attempt1.get("last_error")).contains("MailSendException");

        // Backoff guard: immediate dispatch does not re-publish before next_attempt_at
        assertThat(outboxDispatcher.dispatchBatch()).isZero();

        // Attempt 2 -> FAILED
        jdbcTemplate.update(
            "UPDATE outbox_events SET next_attempt_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)),
            eventId
        );
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM outbox_events WHERE id = ?", String.class, eventId))
            .isEqualTo("FAILED");

        // Attempt 3 -> DEAD in Postgres + entry in Redis DLQ stream + PEL cleared
        jdbcTemplate.update(
            "UPDATE outbox_events SET next_attempt_at = ? WHERE id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)),
            eventId
        );
        assertThat(outboxDispatcher.dispatchBatch()).isEqualTo(1);

        Map<String, Object> attempt3 = jdbcTemplate.queryForMap(
            "SELECT status, attempts, last_error FROM outbox_events WHERE id = ?",
            eventId
        );
        assertThat(attempt3.get("status")).isEqualTo("DEAD");
        assertThat(attempt3.get("attempts")).isEqualTo(3);
        assertThat((String) attempt3.get("last_error")).contains("MailSendException");

        List<MapRecord<String, Object, Object>> dlq = redisTemplate.opsForStream()
            .range(topology.dlqStream(), Range.unbounded());
        assertThat(dlq).hasSize(1);
        assertThat(dlq.getFirst().getValue().get("eventId")).isEqualTo(eventId.toString());
        assertThat(dlq.getFirst().getValue().get("eventType")).isEqualTo(OutboxEventType.USER_ACTIVATION_EMAIL);

        PendingMessages remainingPel = redisTemplate.opsForStream()
            .pending(topology.streamKey(shard), topology.consumerGroup(), Range.unbounded(), 10);
        assertThat(remainingPel).isEmpty();
    }

    @Test
    void processedEventsCleanupRemovesExpiredRowsOnly() {
        UUID oldEventId = UUID.randomUUID();
        UUID recentEventId = UUID.randomUUID();
        jdbcTemplate.update(
            "INSERT INTO processed_events (event_id, consumer_group, processed_at) VALUES (?, 'g1', ?)",
            oldEventId,
            Timestamp.from(Instant.now().minusSeconds(10 * 86400L))
        );
        jdbcTemplate.update(
            "INSERT INTO processed_events (event_id, consumer_group, processed_at) VALUES (?, 'g1', ?)",
            recentEventId,
            Timestamp.from(Instant.now())
        );

        int deleted = cleanupJob.cleanupExpired();
        assertThat(deleted).isEqualTo(1);

        List<UUID> remaining = jdbcTemplate.queryForList(
            "SELECT event_id FROM processed_events",
            UUID.class
        );
        assertThat(remaining).containsExactly(recentEventId);
    }

    @Test
    void readinessIncludesBothDbAndRedisUp() throws Exception {
        String pmEmail = "pm-ready-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test";
        UUID pmId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, global_role, status)
            VALUES (?, ?, 'Ready PM', 'PM', 'PENDING_ACTIVATION')
            """,
            pmId,
            pmEmail
        );
        outboxPublisher.enqueue(
            null, "USER", pmId.toString(), pmId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL, Map.of("userId", pmId.toString())
        );
        outboxDispatcher.dispatchBatch();
        String token = emailSender.latestTokenFor(pmEmail).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", token,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", pmEmail,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        String pmAccess = objectMapper.readTree(loginRes.getResponse().getContentAsString())
            .get("accessToken").asText();

        mockMvc.perform(get("/actuator/health/readiness")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"))
            .andExpect(jsonPath("$.components.db.status").value("UP"))
            .andExpect(jsonPath("$.components.redis.status").value("UP"))
            .andExpect(jsonPath("$.components.mongo.status").value("UP"));
    }

    @Test
    void staleIdleConsumersWithZeroPendingAreCleanedUpAndConsumerNameIsStable() throws Exception {
        assertThat(consumer.getInstanceConsumerId()).isNotBlank();

        String pk = "stale-consumer-" + UUID.randomUUID();
        int shard = topology.shardFor(pk);
        String streamKey = topology.streamKey(shard);

        outboxPublisher.enqueue(null, "TEAM", pk, pk, OutboxEventType.TEAM_CREATED, Map.of("k", "1"));
        outboxPublisher.enqueue(null, "TEAM", pk, pk, OutboxEventType.TEAM_CREATED, Map.of("k", "2"));
        assertThat(relay.publishBatch()).isEqualTo(1);
        assertThat(relay.publishBatch()).isEqualTo(1);

        // "stale-dead-worker" reads and acks message 1 (pending=0)
        assertThat(consumer.acquireOrRenewLease(shard, "stale-dead-worker")).isTrue();
        List<MapRecord<String, Object, Object>> ackedRecs = redisTemplate.opsForStream().read(
            Consumer.from(topology.consumerGroup(), "stale-dead-worker"),
            StreamReadOptions.empty().count(1),
            StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        assertThat(ackedRecs).hasSize(1);
        redisTemplate.opsForStream().acknowledge(streamKey, topology.consumerGroup(), ackedRecs.getFirst().getId());
        consumer.releaseLease(shard, "stale-dead-worker");

        // "busy-worker" reads message 2 without acking (pending=1)
        assertThat(consumer.acquireOrRenewLease(shard, "busy-worker")).isTrue();
        List<MapRecord<String, Object, Object>> pendingRecs = redisTemplate.opsForStream().read(
            Consumer.from(topology.consumerGroup(), "busy-worker"),
            StreamReadOptions.empty().count(1),
            StreamOffset.create(streamKey, ReadOffset.lastConsumed())
        );
        assertThat(pendingRecs).hasSize(1);
        consumer.releaseLease(shard, "busy-worker");

        Thread.sleep(150);

        int removed = consumer.cleanupStaleConsumers(shard, java.time.Duration.ofMillis(100), consumer.getInstanceConsumerId());
        assertThat(removed).isEqualTo(1);

        List<String> remainingConsumers = redisTemplate.opsForStream()
            .consumers(streamKey, topology.consumerGroup())
            .stream()
            .map(StreamInfo.XInfoConsumer::consumerName)
            .toList();
        assertThat(remainingConsumers)
            .doesNotContain("stale-dead-worker")
            .contains("busy-worker");
    }

    private UUID insertPendingUser(String email) {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, global_role, status)
            VALUES (?, ?, 'Outbox Test User', 'EMPLOYEE', 'PENDING_ACTIVATION')
            """,
            userId,
            email
        );
        return userId;
    }
}
