package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.chat.ChatMessageDocument;
import com.promanage.chat.ChatRoomRepository;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class GithubRoutingIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("githubrouting");
    private static final String PM_EMAIL = "pm-github-routing@promanage.test";
    private static final AtomicLong REPO_IDS = new AtomicLong(700000);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Routing");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.outbox.max-attempts", () -> 1);
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.github.webhook.max-payload-bytes", () -> 65536);
        registry.add("app.github.webhook.rate-limit.max-per-ip-per-minute", () -> 100000);
        registry.add("app.github.ingest-stale-timeout", () -> "0s");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private GithubIngestRecoveryService recoveryService;

    @Autowired
    private GithubTeamDeliveryOutboxHandler teamDeliveryHandler;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private CapturingEmailSender emailSender;

    private static String pmToken;
    private static UUID projectId;

    // ---------------------------------------------------------------- setup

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
                    "name", "ProManage GitHub Routing",
                    "slug", "promanage-github-routing"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    private record Connection(UUID id, String secret) {}

    private record Actor(String email, String token, UUID userId, UUID employeeId) {}

    private Connection createConnection(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return new Connection(
            UUID.fromString(json.path("connection").path("id").asText()),
            json.path("secret").asText()
        );
    }

    private UUID registerRepository(Connection connection, long githubRepoId, String fullName) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", githubRepoId,
                    "fullName", fullName
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void upsertMapping(UUID repositoryId, UUID teamId, Map<String, Object> body) throws Exception {
        mockMvc.perform(put("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repositoryId, teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk());
    }

    private UUID createTeam(String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name,
                    "slug", "team-" + UUID.randomUUID().toString().substring(0, 8)
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void addTeamMember(UUID teamId, UUID employeeId) throws Exception {
        mockMvc.perform(post("/api/v1/teams/{teamId}/members", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId.toString(),
                    "role", "ENGINEER"
                ))))
            .andExpect(status().isCreated());
    }

    private Actor createEmployee(String email, String fullName, String githubUsername) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "fullName", fullName,
                    "jobTitle", "Engineer"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        UUID userId = UUID.fromString(json.get("userId").asText());
        UUID employeeId = UUID.fromString(json.get("employeeId").asText());
        if (githubUsername != null) {
            jdbcTemplate.update(
                "UPDATE employees SET github_username = ? WHERE id = ?",
                githubUsername,
                employeeId
            );
        }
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
        return new Actor(email, login(email, "EmployeePass123!"), userId, employeeId);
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

    // ------------------------------------------------------------- payloads

    private static String pushPayload(long repoId, String repoFullName, String branch, String actor, String timestamp) {
        return """
            {"ref":"refs/heads/%s","repository":{"id":%d,"full_name":"%s"},
             "sender":{"login":"%s"},"commits":[{"id":"a"},{"id":"b"}],
             "head_commit":{"timestamp":"%s"}}
            """.formatted(branch, repoId, repoFullName, actor, timestamp);
    }

    private static String prPayload(
        long repoId,
        String repoFullName,
        String action,
        boolean merged,
        List<String> labels
    ) {
        String labelJson = labels.stream()
            .map(label -> "{\"name\":\"" + label + "\"}")
            .reduce((a, b) -> a + "," + b)
            .map(inner -> "[" + inner + "]")
            .orElse("[]");
        return """
            {"action":"%s","number":7,
             "pull_request":{"number":7,"title":"Fix login","merged":%s,
                             "base":{"ref":"main"},"updated_at":"2026-12-08T09:00:00Z",
                             "labels":%s},
             "repository":{"id":%d,"full_name":"%s"},"sender":{"login":"bhagat"}}
            """.formatted(action, merged, labelJson, repoId, repoFullName);
    }

    private ResultActions postWebhook(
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

    // -------------------------------------------------------------- helpers

    private void drainOutbox() {
        for (int i = 0; i < 30; i++) {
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

    private String deliveryStatus(String deliveryId) {
        return jdbcTemplate.queryForObject(
            "SELECT status FROM github_deliveries WHERE delivery_id = ?",
            String.class,
            deliveryId
        );
    }

    private String teamStatus(String deliveryId, UUID teamId) {
        List<String> rows = jdbcTemplate.queryForList(
            """
            SELECT s.status FROM github_delivery_team_status s
            JOIN github_deliveries d ON d.id = s.delivery_id
            WHERE d.delivery_id = ? AND s.team_id = ?
            """,
            String.class,
            deliveryId,
            teamId
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private long currentSeq(UUID teamId) {
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        org.bson.Document counter = mongoTemplate.findById(roomId.toString(), org.bson.Document.class, "room_counters");
        return counter == null ? 0L : ((Number) counter.get("seq")).longValue();
    }

    private long githubMessageCount(UUID teamId) {
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        return mongoTemplate.count(
            Query.query(Criteria.where("roomId").is(roomId.toString()).and("senderType").is("GITHUB")),
            ChatMessageDocument.class
        );
    }

    private JsonNode feed(String token, String queryString) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/github/feed" + queryString)
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void pushIsDeliveredOnlyToMappedTeams() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Push " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/routing-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID teamA = createTeam("Mapped " + shortTag());
        UUID teamB = createTeam("Unmapped " + shortTag());
        upsertMapping(repositoryId, teamA, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("ROUTED");
        assertThat(teamStatus(deliveryId, teamA)).isEqualTo("DELIVERED");
        assertThat(teamStatus(deliveryId, teamB)).isNull();
        assertThat(githubMessageCount(teamA)).isEqualTo(1);
        assertThat(githubMessageCount(teamB)).isZero();

        JsonNode feed = feed(pmToken, "?teamId=" + teamA);
        assertThat(feed.path("items").size()).isEqualTo(1);
        JsonNode item = feed.path("items").get(0);
        assertThat(item.path("eventName").asText()).isEqualTo("push");
        assertThat(item.path("status").asText()).isEqualTo("DELIVERED");
        assertThat(item.path("teamName").asText()).startsWith("Mapped");
        assertThat(item.path("summary").asText()).isEqualTo("bhagat pushed 2 commits to main in routing-" + repoId + ".");
        assertThat(item.path("url").asText()).isEqualTo("https://github.com/" + fullName + "/tree/main");

        assertThat(feed(pmToken, "?teamId=" + teamB).path("items").size()).isZero();
    }

    @Test
    void repositoryMappedToTwoTeamsCreatesOneMessagePerTeam() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Two Teams " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/two-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID teamA = createTeam("Two A " + shortTag());
        UUID teamB = createTeam("Two B " + shortTag());
        upsertMapping(repositoryId, teamA, Map.of());
        upsertMapping(repositoryId, teamB, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(teamStatus(deliveryId, teamA)).isEqualTo("DELIVERED");
        assertThat(teamStatus(deliveryId, teamB)).isEqualTo("DELIVERED");
        assertThat(githubMessageCount(teamA)).isEqualTo(1);
        assertThat(githubMessageCount(teamB)).isEqualTo(1);
    }

    @Test
    void unmappedRepositoryIsUnassignedAndVisibleToPmOnly() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Unmapped " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/unmapped-" + repoId;
        registerRepository(connection, repoId, fullName);
        Actor member = createEmployee("unmapped-" + shortTag() + "@promanage.test", "Unmapped Member", null);
        UUID team = createTeam("Unmapped Team " + shortTag());
        addTeamMember(team, member.employeeId());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("UNASSIGNED");
        assertThat(githubMessageCount(team)).isZero();

        JsonNode unassigned = feed(pmToken, "?scope=unassigned");
        assertThat(unassigned.path("items").size()).isEqualTo(1);
        assertThat(unassigned.path("items").get(0).path("teamId").isNull()).isTrue();
        assertThat(unassigned.path("items").get(0).path("status").asText()).isEqualTo("UNASSIGNED");

        mockMvc.perform(get("/api/v1/github/feed?scope=unassigned")
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isForbidden());
        assertThat(feed(member.token(), "").path("items").size()).isZero();
    }

    @Test
    void archivedTeamStoresSkippedEventWithoutChat() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Archived " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/archived-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Archived " + shortTag());
        drainOutbox();
        mockMvc.perform(post("/api/v1/teams/{id}/archive", team)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();
        upsertMapping(repositoryId, team, Map.of());

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("ROUTED");
        assertThat(teamStatus(deliveryId, team)).isEqualTo("SKIPPED_TEAM_ARCHIVED");
        assertThat(githubMessageCount(team)).isZero();
        JsonNode feed = feed(pmToken, "?teamId=" + team);
        assertThat(feed.path("items").size()).isEqualTo(1);
        assertThat(feed.path("items").get(0).path("status").asText()).isEqualTo("SKIPPED_TEAM_ARCHIVED");
    }

    @Test
    void branchGlobsSelectTeams() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Branch " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/branch-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID mainTeam = createTeam("Main Only " + shortTag());
        UUID releaseTeam = createTeam("Release Only " + shortTag());
        upsertMapping(repositoryId, mainTeam, Map.of("branchPatterns", List.of("main")));
        upsertMapping(repositoryId, releaseTeam, Map.of("branchPatterns", List.of("release/*")));
        drainOutbox();

        String mainDelivery = UUID.randomUUID().toString();
        postWebhook(connection, mainDelivery, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(teamStatus(mainDelivery, mainTeam)).isEqualTo("DELIVERED");
        assertThat(teamStatus(mainDelivery, releaseTeam)).isNull();

        String releaseDelivery = UUID.randomUUID().toString();
        postWebhook(connection, releaseDelivery, "push", pushPayload(repoId, fullName, "release/1.0.0", "bhagat", "2026-12-08T11:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(teamStatus(releaseDelivery, releaseTeam)).isEqualTo("DELIVERED");
        assertThat(teamStatus(releaseDelivery, mainTeam)).isNull();
        assertThat(githubMessageCount(mainTeam)).isEqualTo(1);
        assertThat(githubMessageCount(releaseTeam)).isEqualTo(1);
    }

    @Test
    void labelFilterAppliesOnlyToPullRequests() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Labels " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/labels-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Bug Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of("labels", List.of("bug")));
        drainOutbox();

        String labelled = UUID.randomUUID().toString();
        postWebhook(connection, labelled, "pull_request", prPayload(repoId, fullName, "opened", false, List.of("Bug")))
            .andExpect(status().isAccepted());
        drainOutbox();
        assertThat(teamStatus(labelled, team)).isEqualTo("DELIVERED");

        String unlabelled = UUID.randomUUID().toString();
        postWebhook(connection, unlabelled, "pull_request", prPayload(repoId, fullName, "opened", false, List.of()))
            .andExpect(status().isAccepted());
        drainOutbox();
        assertThat(deliveryStatus(unlabelled)).isEqualTo("UNASSIGNED");
        assertThat(teamStatus(unlabelled, team)).isNull();

        String push = UUID.randomUUID().toString();
        postWebhook(connection, push, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();
        assertThat(deliveryStatus(push)).isEqualTo("UNASSIGNED");

        assertThat(githubMessageCount(team)).isEqualTo(1);
        JsonNode feed = feed(pmToken, "?teamId=" + team);
        assertThat(feed.path("items").size()).isEqualTo(1);
        assertThat(feed.path("items").get(0).path("prNumber").asInt()).isEqualTo(7);
        assertThat(feed.path("items").get(0).path("prTitle").asText()).isEqualTo("Fix login");
    }

    @Test
    void unknownEventTypeIsIgnoredWithoutFeedOrChat() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Unknown " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/unknown-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Unknown Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "issues", """
            {"action":"opened","issue":{"number":1},"repository":{"id":%d,"full_name":"%s"}}
            """.formatted(repoId, fullName))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("IGNORED");
        assertThat(teamStatus(deliveryId, team)).isNull();
        assertThat(githubMessageCount(team)).isZero();
        assertThat(feed(pmToken, "?teamId=" + team).path("items").size()).isZero();
    }

    @Test
    void duplicateDeliveriesCreateOneMessagePerTeam() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Duplicates " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/duplicates-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Duplicate Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        String payload = pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z");
        int threads = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    postWebhook(connection, deliveryId, "push", payload).andReturn();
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
        drainOutbox();

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM github_deliveries WHERE delivery_id = ?",
            Long.class,
            deliveryId
        )).isEqualTo(1L);
        assertThat(githubMessageCount(team)).isEqualTo(1);
    }

    @Test
    void reRunningATeamDeliveryDoesNotCreateASecondMessage() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Retry " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/retry-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Retry Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();
        assertThat(githubMessageCount(team)).isEqualTo(1);

        UUID deliveryRowId = jdbcTemplate.queryForObject(
            "SELECT id FROM github_deliveries WHERE delivery_id = ?",
            UUID.class,
            deliveryId
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("deliveryRowId", deliveryRowId.toString());
        payload.put("teamId", team.toString());
        var record = new com.promanage.common.outbox.OutboxEventRecord(
            UUID.randomUUID(),
            projectId,
            "GITHUB_TEAM_DELIVERY",
            deliveryRowId + ":" + team,
            "retry",
            OutboxEventType.GITHUB_TEAM_DELIVERY,
            objectMapper.writeValueAsString(payload),
            0,
            1,
            null
        );
        teamDeliveryHandler.handle(record);
        teamDeliveryHandler.handle(record);

        assertThat(githubMessageCount(team)).isEqualTo(1);
        assertThat(teamStatus(deliveryId, team)).isEqualTo("DELIVERED");
    }

    @Test
    void concurrentDeterministicMessageIdAllocatesOneSeq() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Race " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/race-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Race Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        UUID deliveryRowId = jdbcTemplate.queryForObject(
            "SELECT id FROM github_deliveries WHERE delivery_id = ?",
            UUID.class,
            deliveryId
        );
        // Reset to PENDING and remove the first message so both threads run the real insert
        // path for the same deterministic message id.
        jdbcTemplate.update(
            "UPDATE github_delivery_team_status SET status = 'PENDING', message_id = NULL WHERE delivery_id = ?",
            deliveryRowId
        );
        UUID roomId = chatRoomRepository.findByTeamId(team).orElseThrow().getId();
        mongoTemplate.remove(
            Query.query(Criteria.where("messageId").is(
                GithubTeamDeliveryChatService.messageId(deliveryId, team).toString()
            )),
            ChatMessageDocument.class
        );
        long seqBefore = currentSeq(team);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("deliveryRowId", deliveryRowId.toString());
        payload.put("teamId", team.toString());
        String payloadJson = objectMapper.writeValueAsString(payload);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    teamDeliveryHandler.handle(new com.promanage.common.outbox.OutboxEventRecord(
                        UUID.randomUUID(),
                        projectId,
                        "GITHUB_TEAM_DELIVERY",
                        deliveryRowId + ":" + team,
                        "race",
                        OutboxEventType.GITHUB_TEAM_DELIVERY,
                        payloadJson,
                        0,
                        1,
                        null
                    ));
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(githubMessageCount(team)).isEqualTo(1);
        assertThat(currentSeq(team)).isEqualTo(seqBefore + 1);
        assertThat(teamStatus(deliveryId, team)).isEqualTo("DELIVERED");
    }

    @Test
    void disabledMidFlightDeliveryCompletes() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Disabled " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/disabled-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Disabled Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
                    "/api/v1/github/connections/{id}", connection.id())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "DISABLED"))))
            .andExpect(status().isOk());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("ROUTED");
        assertThat(teamStatus(deliveryId, team)).isEqualTo("DELIVERED");
        assertThat(githubMessageCount(team)).isEqualTo(1);
    }

    @Test
    void oneTeamFailureDoesNotBlockAnotherTeam() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Isolation " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/isolation-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID healthy = createTeam("Healthy " + shortTag());
        UUID broken = createTeam("Broken " + shortTag());
        upsertMapping(repositoryId, healthy, Map.of());
        upsertMapping(repositoryId, broken, Map.of());
        drainOutbox();
        jdbcTemplate.update("DELETE FROM chat_rooms WHERE team_id = ?", broken);

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(teamStatus(deliveryId, healthy)).isEqualTo("DELIVERED");
        assertThat(teamStatus(deliveryId, broken)).isEqualTo("DEAD");
        assertThat(githubMessageCount(healthy)).isEqualTo(1);
    }

    @Test
    void unlinkedActorFallsBackToLoginAndLinkedActorUsesEmployeeName() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Actor " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/actor-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Actor Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        Actor linked = createEmployee("actor-" + shortTag() + "@promanage.test", "Linked Engineer", "bhagat");
        addTeamMember(team, linked.employeeId());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        postWebhook(connection, deliveryId, "push", pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(team).orElseThrow().getId();
        MvcResult messages = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode items = objectMapper.readTree(messages.getResponse().getContentAsString()).path("items");
        JsonNode githubMessage = null;
        for (JsonNode item : items) {
            if ("GITHUB".equals(item.path("senderType").asText())) {
                githubMessage = item;
            }
        }
        assertThat(githubMessage).isNotNull();
        assertThat(githubMessage.path("senderName").asText()).isEqualTo("Linked Engineer");
        assertThat(githubMessage.path("github").path("actorLogin").asText()).isEqualTo("bhagat");
        assertThat(githubMessage.path("github").path("actorEmployeeId").asText())
            .isEqualTo(linked.employeeId().toString());

        String unlinkedDelivery = UUID.randomUUID().toString();
        postWebhook(connection, unlinkedDelivery, "push", pushPayload(repoId, fullName, "main", "ghost-user", "2026-12-08T11:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        MvcResult after = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode ghostMessage = null;
        for (JsonNode item : objectMapper.readTree(after.getResponse().getContentAsString()).path("items")) {
            if ("ghost-user".equals(item.path("github").path("actorLogin").asText())) {
                ghostMessage = item;
            }
        }
        assertThat(ghostMessage).isNotNull();
        assertThat(ghostMessage.path("senderType").asText()).isEqualTo("GITHUB");
        assertThat(ghostMessage.path("senderName").asText()).isEqualTo("ghost-user");
        assertThat(ghostMessage.path("github").path("actorEmployeeId").isNull()).isTrue();
    }

    @Test
    void githubMessagesCountTowardUnread() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Unread " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/unread-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Unread Team " + shortTag());
        Actor member = createEmployee("unread-" + shortTag() + "@promanage.test", "Unread Member", null);
        addTeamMember(team, member.employeeId());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        postWebhook(connection, UUID.randomUUID().toString(), "push",
                pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        MvcResult rooms = mockMvc.perform(get("/api/v1/chats")
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode room = null;
        for (JsonNode candidate : objectMapper.readTree(rooms.getResponse().getContentAsString())) {
            if (candidate.path("teamId").asText().equals(team.toString())) {
                room = candidate;
            }
        }
        assertThat(room).isNotNull();
        assertThat(room.path("unreadCount").asInt()).isEqualTo(1);
    }

    @Test
    void legacyReceivedDeliveryWithDoneOutboxIsRecoveredAndRouted() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Legacy " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/legacy-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Legacy Team " + shortTag());
        upsertMapping(repositoryId, team, Map.of());
        drainOutbox();

        String deliveryId = UUID.randomUUID().toString();
        String payload = pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z");
        UUID deliveryRowId = UUID.randomUUID();
        Map<String, Object> outboxPayload = new LinkedHashMap<>();
        outboxPayload.put("deliveryRowId", deliveryRowId.toString());
        outboxPayload.put("deliveryId", deliveryId);
        outboxPayload.put("eventType", "push");
        UUID oldOutboxId = outboxPublisher.enqueue(
            projectId,
            "GITHUB_DELIVERY",
            deliveryRowId.toString(),
            connection.id().toString(),
            OutboxEventType.GITHUB_DELIVERY_RECEIVED,
            outboxPayload
        );
        jdbcTemplate.update("UPDATE outbox_events SET status = 'DONE' WHERE id = ?", oldOutboxId);
        jdbcTemplate.update(
            """
            INSERT INTO github_deliveries (
                id, project_id, connection_id, delivery_id, event_type, github_repo_id,
                repo_full_name, actor_login, status, raw_payload, outbox_event_id, received_at
            ) VALUES (?, ?, ?, ?, 'push', ?, ?, 'bhagat', 'RECEIVED', ?, ?, now() - interval '1 minute')
            """,
            deliveryRowId,
            projectId,
            connection.id(),
            deliveryId,
            repoId,
            fullName,
            payload.getBytes(StandardCharsets.UTF_8),
            oldOutboxId
        );

        assertThat(recoveryService.requeueStuckDeliveries()).isEqualTo(1);
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("ROUTED");
        assertThat(teamStatus(deliveryId, team)).isEqualTo("DELIVERED");
        assertThat(githubMessageCount(team)).isEqualTo(1);
    }

    @Test
    void mappingApiValidatesAuditsAndReplaces() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Mapping Api " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/mapping-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID team = createTeam("Mapping Team " + shortTag());
        drainOutbox();

        upsertMapping(repositoryId, team, Map.of(
            "eventTypes", List.of("push"),
            "branchPatterns", List.of("main", "release/*"),
            "labels", List.of("bug")
        ));
        JsonNode list = objectMapper.readTree(mockMvc.perform(get(
                    "/api/v1/github/repositories/{id}/mappings", repositoryId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).path("teamName").asText()).startsWith("Mapping Team");
        assertThat(list.get(0).path("branchPatterns").get(1).asText()).isEqualTo("release/*");

        upsertMapping(repositoryId, team, Map.of("eventTypes", List.of("pull_request.merged")));
        JsonNode updated = objectMapper.readTree(mockMvc.perform(get(
                    "/api/v1/github/repositories/{id}/mappings", repositoryId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        assertThat(updated.size()).isEqualTo(1);
        assertThat(updated.get(0).path("eventTypes").get(0).asText()).isEqualTo("pull_request.merged");
        assertThat(updated.get(0).path("branchPatterns").size()).isZero();

        mockMvc.perform(put("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repositoryId, team)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("eventTypes", List.of("issues")))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repositoryId, team)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("branchPatterns", List.of("ma[in]")))))
            .andExpect(status().isBadRequest());

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE action = 'GITHUB_MAPPING_CREATED' AND target_id = ?",
            Long.class,
            repositoryId.toString()
        )).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE action = 'GITHUB_MAPPING_UPDATED' AND target_id = ?",
            Long.class,
            repositoryId.toString()
        )).isEqualTo(1L);

        mockMvc.perform(delete("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repositoryId, team)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repositoryId, team)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNotFound());
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE action = 'GITHUB_MAPPING_DELETED' AND target_id = ?",
            Long.class,
            repositoryId.toString()
        )).isEqualTo(1L);

        Actor member = createEmployee("mapping-" + shortTag() + "@promanage.test", "Mapping Member", null);
        mockMvc.perform(get("/api/v1/github/repositories/{id}/mappings", repositoryId)
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isForbidden());
    }

    @Test
    void feedEnforcesTeamScopeAndPaginates() throws Exception {
        ensureProjectBootstrapped();
        Connection connection = createConnection("Routing Feed " + shortTag());
        long repoId = REPO_IDS.incrementAndGet();
        String fullName = "acme/feed-" + repoId;
        UUID repositoryId = registerRepository(connection, repoId, fullName);
        UUID teamA = createTeam("Feed A " + shortTag());
        UUID teamB = createTeam("Feed B " + shortTag());
        Actor member = createEmployee("feed-" + shortTag() + "@promanage.test", "Feed Member", null);
        addTeamMember(teamA, member.employeeId());
        upsertMapping(repositoryId, teamA, Map.of());
        drainOutbox();

        postWebhook(connection, UUID.randomUUID().toString(), "push",
                pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T10:00:00Z"))
            .andExpect(status().isAccepted());
        postWebhook(connection, UUID.randomUUID().toString(), "push",
                pushPayload(repoId, fullName, "main", "bhagat", "2026-12-08T11:00:00Z"))
            .andExpect(status().isAccepted());
        drainOutbox();

        mockMvc.perform(get("/api/v1/github/feed?teamId=" + teamB)
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/github/feed?scope=unassigned")
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/github/feed?before=not-a-cursor")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isBadRequest());

        JsonNode memberFeed = feed(member.token(), "");
        assertThat(memberFeed.path("items").size()).isEqualTo(2);

        JsonNode firstPage = feed(pmToken, "?teamId=" + teamA + "&limit=1");
        assertThat(firstPage.path("items").size()).isEqualTo(1);
        assertThat(firstPage.path("hasMore").asBoolean()).isTrue();
        assertThat(firstPage.path("nextCursor").asText()).isNotBlank();
        assertThat(firstPage.path("items").get(0).path("occurredAt").asText()).startsWith("2026-12-08T11:00:00");

        JsonNode secondPage = feed(pmToken, "?teamId=" + teamA + "&limit=1&before=" + firstPage.path("nextCursor").asText());
        assertThat(secondPage.path("items").size()).isEqualTo(1);
        assertThat(secondPage.path("hasMore").asBoolean()).isFalse();
        assertThat(secondPage.path("items").get(0).path("occurredAt").asText()).startsWith("2026-12-08T10:00:00");

        JsonNode filtered = feed(pmToken, "?teamId=" + teamA + "&eventType=workflow_run.completed");
        assertThat(filtered.path("items").size()).isZero();
    }
}
