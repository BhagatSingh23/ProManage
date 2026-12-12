package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class GithubWebhookIngestIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("githubingest");
    private static final String PM_EMAIL = "pm-github-ingest@promanage.test";
    private static final String PUSH_PAYLOAD = """
        {"ref":"refs/heads/main","repository":{"id":424242,"full_name":"acme/backend-api"},"sender":{"login":"bhagat"},"commits":[{"id":"a1"}]}
        """;
    private static final String PING_PAYLOAD = """
        {"zen":"Keep it logically awesome.","hook_id":7}
        """;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Github");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.github.webhook.max-payload-bytes", () -> 4096);
        registry.add("app.github.webhook.rate-limit.max-per-ip-per-minute", () -> 10000);
        registry.add("app.github.ingest-stale-timeout", () -> "0s");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private GithubIngestRecoveryService recoveryService;

    private static String pmToken;
    private static UUID projectId;

    private void ensureProjectBootstrapped() throws Exception {
        if (pmToken != null) {
            return;
        }
        drainOutbox();
        String activation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activation,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk());
        pmToken = login(PM_EMAIL, "PmStrongPass123!");

        MvcResult res = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "ProManage GitHub Ingest",
                    "slug", "promanage-github-ingest"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    @Test
    void validSignatureStoresDeliveryPayloadAndRoutingOutboxRow() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Ingest Connection");
        String deliveryId = randomDeliveryId();

        postWebhook(connection, deliveryId, "push", PUSH_PAYLOAD)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("accepted"));

        Map<String, Object> row = jdbcTemplate.queryForMap(
            "SELECT status, event_type, github_repo_id, repo_full_name, actor_login, raw_payload, outbox_event_id FROM github_deliveries WHERE delivery_id = ?",
            deliveryId
        );
        assertThat(row.get("status")).isEqualTo("RECEIVED");
        assertThat(row.get("event_type")).isEqualTo("push");
        assertThat(((Number) row.get("github_repo_id")).longValue()).isEqualTo(424242L);
        assertThat(row.get("repo_full_name")).isEqualTo("acme/backend-api");
        assertThat(row.get("actor_login")).isEqualTo("bhagat");
        assertThat((byte[]) row.get("raw_payload")).isEqualTo(PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8));
        assertThat(row.get("outbox_event_id")).isNotNull();

        assertThat(outboxCountForDelivery(deliveryId)).isEqualTo(1);
    }

    @Test
    void unregisteredRepositoryIsStoredAsUnassigned() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Ack Connection");
        String deliveryId = randomDeliveryId();

        postWebhook(connection, deliveryId, "push", PUSH_PAYLOAD).andExpect(status().isAccepted());
        drainOutbox();

        assertThat(statusOf(deliveryId)).isEqualTo("UNASSIGNED");
        assertThat(completedOutboxCountForDelivery(deliveryId)).isEqualTo(1);
    }

    @Test
    void pingIsStoredAndMarkedIgnored() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Ping Connection");
        String deliveryId = randomDeliveryId();

        postWebhook(connection, deliveryId, "ping", PING_PAYLOAD).andExpect(status().isAccepted());
        drainOutbox();

        assertThat(statusOf(deliveryId)).isEqualTo("IGNORED");
        assertThat(deliveryCount(deliveryId)).isEqualTo(1);
        assertThat(outboxCountForDelivery(deliveryId)).isEqualTo(1);
    }

    @Test
    void invalidSignatureReturns401AndStoresNothing() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Bad Signature Connection");
        String deliveryId = randomDeliveryId();

        byte[] body = PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader("wrong-secret", body)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.detail").value("Webhook signature verification failed."));

        assertThat(deliveryCount(deliveryId)).isZero();
    }

    @Test
    void missingSignatureUsesTheSameUniformResponseAsUnknownAndDisabledConnections() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Uniform Connection");
        String deliveryId = randomDeliveryId();
        byte[] body = PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8);

        MvcResult missingSignature = mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "push"))
            .andExpect(status().isUnauthorized())
            .andReturn();

        MvcResult unknownConnection = mockMvc.perform(post("/api/v1/github/webhooks/{id}", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader("any", body)))
            .andExpect(status().isUnauthorized())
            .andReturn();

        mockMvc.perform(patch("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "DISABLED"))))
            .andExpect(status().isOk());

        MvcResult disabledConnection = mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), body)))
            .andExpect(status().isUnauthorized())
            .andReturn();

        assertThat(problemBody(missingSignature)).isEqualTo(problemBody(unknownConnection));
        assertThat(problemBody(missingSignature)).isEqualTo(problemBody(disabledConnection));
        assertThat(deliveryCount(deliveryId)).isZero();
    }

    @Test
    void tamperedBodyFailsSignatureVerification() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Tamper Connection");
        byte[] signedBody = PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8);
        String tampered = PUSH_PAYLOAD.replace("bhagat", "attacker");

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(tampered)
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), signedBody)))
            .andExpect(status().isUnauthorized());

        assertThat(statusOfLatestDeliveryOn(connection.id())).isNull();
    }

    @Test
    void fiveConcurrentIdenticalDeliveriesCreateOneRowAndOneOutboxEvent() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Concurrent Connection");
        String deliveryId = randomDeliveryId();
        int threads = 5;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    MvcResult result = postWebhook(connection, deliveryId, "push", PUSH_PAYLOAD)
                        .andReturn();
                    if (result.getResponse().getStatus() == 202) {
                        accepted.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(accepted.get()).isEqualTo(threads);
        assertThat(deliveryCount(deliveryId)).isEqualTo(1);
        assertThat(outboxCountForDelivery(deliveryId)).isEqualTo(1);
    }

    @Test
    void replayAfterPayloadPurgeIsStillDeduplicated() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Purge Connection");
        String deliveryId = randomDeliveryId();

        postWebhook(connection, deliveryId, "push", PUSH_PAYLOAD).andExpect(status().isAccepted());
        jdbcTemplate.update(
            "UPDATE github_deliveries SET raw_payload = NULL, payload_purged_at = now() WHERE delivery_id = ?",
            deliveryId
        );

        postWebhook(connection, deliveryId, "push", PUSH_PAYLOAD)
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("accepted"));

        assertThat(deliveryCount(deliveryId)).isEqualTo(1);
        assertThat(outboxCountForDelivery(deliveryId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT raw_payload FROM github_deliveries WHERE delivery_id = ?",
            byte[].class,
            deliveryId
        )).isNull();
    }

    @Test
    void oversizedPayloadReturns413AndStoresNothing() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Oversize Connection");
        byte[] body = new byte[5000];
        java.util.Arrays.fill(body, (byte) 'x');

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push"))
            .andExpect(status().isPayloadTooLarge());

        assertThat(statusOfLatestDeliveryOn(connection.id())).isNull();
    }

    @Test
    void nonJsonContentTypeReturns415() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Content Type Connection");

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.TEXT_PLAIN)
                .content("hello")
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push"))
            .andExpect(status().isUnsupportedMediaType());

        assertThat(statusOfLatestDeliveryOn(connection.id())).isNull();
    }

    @Test
    void malformedJsonWithValidSignatureReturns400AndStoresNothing() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Malformed Connection");
        byte[] body = "{not valid json".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), body)))
            .andExpect(status().isBadRequest());

        assertThat(statusOfLatestDeliveryOn(connection.id())).isNull();
    }

    @Test
    void missingDeliveryHeaderWithValidSignatureReturns400AndStoresNothing() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Missing Header Connection");
        byte[] body = PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), body)))
            .andExpect(status().isBadRequest());

        assertThat(statusOfLatestDeliveryOn(connection.id())).isNull();
    }

    @Test
    void ingestSweeperReenqueuesADeliveryThatHasNoOutboxRow() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Sweeper Connection");
        UUID deliveryRowId = UUID.randomUUID();
        String deliveryId = randomDeliveryId();
        jdbcTemplate.update(
            """
            INSERT INTO github_deliveries (
                id, project_id, connection_id, delivery_id, event_type, status, raw_payload, received_at
            ) VALUES (?, ?, ?, ?, 'push', 'RECEIVED', ?, now() - interval '1 minute')
            """,
            deliveryRowId,
            projectId,
            connection.id(),
            deliveryId,
            PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8)
        );

        assertThat(recoveryService.requeueStuckDeliveries()).isEqualTo(1);
        assertThat(recoveryService.requeueStuckDeliveries()).isZero();
        assertThat(outboxCountForDelivery(deliveryId)).isEqualTo(1);
    }

    @Test
    void rotateSecretInvalidatesTheOldSecretImmediatelyAndNeverReturnsItFromGet() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Rotation Connection");
        String secondDelivery = randomDeliveryId();

        MvcResult rotate = mockMvc.perform(post(
                    "/api/v1/github/connections/{id}/rotate-secret", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.secret").isNotEmpty())
            .andReturn();
        String newSecret = objectMapper.readTree(rotate.getResponse().getContentAsString()).get("secret").asText();
        assertThat(newSecret).isNotEqualTo(connection.secret());

        byte[] body = PUSH_PAYLOAD.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", secondDelivery)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), body)))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", secondDelivery)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(newSecret, body)))
            .andExpect(status().isAccepted());

        MvcResult list = mockMvc.perform(get("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].secret").doesNotExist())
            .andReturn();
        assertThat(list.getResponse().getContentAsString()).doesNotContain(newSecret);
        assertThat(list.getResponse().getContentAsString()).doesNotContain(connection.secret());
    }

    @Test
    void secretIsNeverLogged() throws Exception {
        ensureProjectBootstrapped();
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        List<String> secrets = new ArrayList<>();
        try {
            Connection connection = createConnection("Log Capture Connection");
            secrets.add(connection.secret());
            postWebhook(connection, randomDeliveryId(), "push", PUSH_PAYLOAD).andExpect(status().isAccepted());
            MvcResult rotate = mockMvc.perform(post(
                        "/api/v1/github/connections/{id}/rotate-secret", connection.id())
                    .header("Authorization", "Bearer " + pmToken))
                .andExpect(status().isOk())
                .andReturn();
            secrets.add(objectMapper.readTree(rotate.getResponse().getContentAsString()).get("secret").asText());
        } finally {
            root.detachAppender(appender);
        }

        List<String> capturedSecrets = List.copyOf(secrets);
        assertThat(appender.list).isNotEmpty();
        assertThat(appender.list).allSatisfy(event -> {
            for (String secret : capturedSecrets) {
                assertThat(event.getFormattedMessage()).doesNotContain(secret);
                assertThat(String.valueOf(event.getThrowableProxy())).doesNotContain(secret);
            }
        });
    }

    @Test
    void connectionAndRepositoryManagementIsAudited() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Audit Connection");

        mockMvc.perform(patch("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("notifyUnassignedRepoEvents", true))))
            .andExpect(status().isOk());

        MvcResult repoRes = mockMvc.perform(post(
                    "/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", 9911,
                    "fullName", "acme/audit-api"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String repositoryId = objectMapper.readTree(repoRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(delete("/api/v1/github/repositories/{id}", repositoryId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/github/connections/{id}/rotate-secret", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());

        assertThat(auditCount("GITHUB_CONNECTION_CREATED", connection.id().toString())).isEqualTo(1);
        assertThat(auditCount("GITHUB_CONNECTION_UPDATED", connection.id().toString())).isEqualTo(1);
        assertThat(auditCount("GITHUB_CONNECTION_SECRET_ROTATED", connection.id().toString())).isEqualTo(1);
        assertThat(auditCount("GITHUB_CONNECTION_DELETED", connection.id().toString())).isEqualTo(1);
        assertThat(auditCount("GITHUB_REPOSITORY_CREATED", repositoryId)).isEqualTo(1);
        assertThat(auditCount("GITHUB_REPOSITORY_DELETED", repositoryId)).isEqualTo(1);
    }

    @Test
    void connectionWithRepositoriesCannotBeDeleted() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Delete Guard Connection");
        registerRepository(connection.id(), 771177L, "acme/delete-guard");

        mockMvc.perform(delete("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isConflict());

        MvcResult list = mockMvc.perform(get("/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        String repositoryId = objectMapper.readTree(list.getResponse().getContentAsString()).get(0).get("id").asText();

        mockMvc.perform(delete("/api/v1/github/repositories/{id}", repositoryId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
    }

    @Test
    void duplicateNamesAndRepositoriesAreRejected() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Duplicate Rules Connection");

        mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "duplicate rules connection"))))
            .andExpect(status().isConflict());

        registerRepository(connection.id(), 555001L, "acme/dup-api");
        mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", 555001,
                    "fullName", "acme/other-name"
                ))))
            .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", 555002,
                    "fullName", "ACME/DUP-API"
                ))))
            .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", 555003,
                    "fullName", "not-a-full-name"
                ))))
            .andExpect(status().isBadRequest());
    }

    @Test
    void nonPmCannotManageConnections() throws Exception {
        ensureProjectBootstrapped();
        String employeeEmail = "github-nonpm-" + shortTag() + "@promanage.test";
        String employeeToken = createActivatedEmployee(employeeEmail, "GitHub Non PM");

        mockMvc.perform(get("/api/v1/github/connections")
                .header("Authorization", "Bearer " + employeeToken))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + employeeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Not Allowed"))))
            .andExpect(status().isForbidden());
    }

    @Test
    void updateRequiresAtLeastOneFieldAndValidatesName() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Validation Connection");

        mockMvc.perform(patch("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "  "))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("notifyUnassignedRepoEvents", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notifyUnassignedRepoEvents").value(true));
    }

    private record Connection(UUID id, String secret) {}

    private Connection createConnection(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.connection.secret").doesNotExist())
            .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return new Connection(
            UUID.fromString(json.path("connection").path("id").asText()),
            json.path("secret").asText()
        );
    }

    private void registerRepository(UUID connectionId, long githubRepoId, String fullName) throws Exception {
        mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connectionId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", githubRepoId,
                    "fullName", fullName
                ))))
            .andExpect(status().isCreated());
    }

    private org.springframework.test.web.servlet.ResultActions postWebhook(
        Connection connection,
        String deliveryId,
        String eventType,
        String payloadJson
    ) throws Exception {
        byte[] body = payloadJson.getBytes(StandardCharsets.UTF_8);
        return mockMvc.perform(post("/api/v1/github/webhooks/{id}", connection.id())
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .header("X-GitHub-Delivery", deliveryId)
            .header("X-GitHub-Event", eventType)
            .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(connection.secret(), body)));
    }

    private long deliveryCount(String deliveryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM github_deliveries WHERE project_id = ? AND delivery_id = ?",
            Long.class,
            projectId,
            deliveryId
        );
        return count == null ? 0L : count;
    }

    private String statusOf(String deliveryId) {
        return jdbcTemplate.queryForObject(
            "SELECT status FROM github_deliveries WHERE project_id = ? AND delivery_id = ?",
            String.class,
            projectId,
            deliveryId
        );
    }

    private String statusOfLatestDeliveryOn(UUID connectionId) {
        List<String> rows = jdbcTemplate.queryForList(
            "SELECT status FROM github_deliveries WHERE connection_id = ?",
            String.class,
            connectionId
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private long outboxCountForDelivery(String deliveryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'GITHUB_DELIVERY_RECEIVED' AND payload ->> 'deliveryId' = ?",
            Long.class,
            deliveryId
        );
        return count == null ? 0L : count;
    }

    private long completedOutboxCountForDelivery(String deliveryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'GITHUB_DELIVERY_RECEIVED' AND status = 'DONE' AND payload ->> 'deliveryId' = ?",
            Long.class,
            deliveryId
        );
        return count == null ? 0L : count;
    }

    private long auditCount(String action, String targetId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE action = ? AND target_id = ?",
            Long.class,
            action,
            targetId
        );
        return count == null ? 0L : count;
    }

    private String problemBody(MvcResult result) throws Exception {
        JsonNode node = objectMapper.readTree(result.getResponse().getContentAsString());
        return result.getResponse().getStatus() + "|" + node.path("type").asText() + "|" + node.path("detail").asText();
    }

    private void drainOutbox() {
        for (int i = 0; i < 20; i++) {
            int dispatched = outboxDispatcher.dispatchBatch();
            Integer remaining = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE status IN ('PENDING', 'PROCESSING', 'PUBLISHED')",
                Integer.class
            );
            if (dispatched == 0 && (remaining == null || remaining == 0)) {
                break;
            }
        }
    }

    private String createActivatedEmployee(String email, String fullName) throws Exception {
        mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "fullName", fullName,
                    "jobTitle", "Engineer"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
        String activation = emailSender.latestTokenFor(email).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activation,
                    "password", "EmployeePass123!"
                ))))
            .andExpect(status().isOk());
        drainOutbox();
        return login(email, "EmployeePass123!");
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "password", password
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    @Test
    void unreadableSecretReturns401FlagsConnectionForPmAndRotationRestores() throws Exception {
        ensureProjectBootstrapped();
        MvcResult created = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Unreadable " + shortTag(),
                    "notifyUnassignedRepoEvents", false
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String connId = objectMapper.readTree(created.getResponse().getContentAsString())
            .get("connection").get("id").asText();

        // Simulate a wrong encryption key / corrupted ciphertext in DB
        jdbcTemplate.update(
            "UPDATE github_connections SET secret_ciphertext = 'bm90LWEtdmFsaWQtY2lwaGVydGV4dA==' WHERE id = ?::uuid",
            connId
        );

        byte[] body = "{\"zen\":\"keep it logically awesome\"}".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/v1/github/webhooks/{connectionId}", connId)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "ping")
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-Hub-Signature-256", "sha256=deadbeef")
                .content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/webhook-signature-invalid"));

        // PM sees secretUnreadable=true in connections list
        mockMvc.perform(get("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + connId + "')].secretUnreadable").value(org.hamcrest.Matchers.contains(true)));

        // Rotating secret clears secretUnreadable and restores webhook ingest
        MvcResult rotated = mockMvc.perform(post("/api/v1/github/connections/{connectionId}/rotate-secret", connId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        String newSecret = objectMapper.readTree(rotated.getResponse().getContentAsString()).get("secret").asText();

        mockMvc.perform(get("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id=='" + connId + "')].secretUnreadable").value(org.hamcrest.Matchers.contains(false)));

        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(newSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body));
        mockMvc.perform(post("/api/v1/github/webhooks/{connectionId}", connId)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "ping")
                .header("X-GitHub-Delivery", randomDeliveryId())
                .header("X-Hub-Signature-256", sig)
                .content(body))
            .andExpect(status().isAccepted());
    }

    private static String randomDeliveryId() {
        return UUID.randomUUID().toString();
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

}
