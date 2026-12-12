package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class Chat3dIT extends IntegrationTestSupport {

    private static final String MINIO_USER = "minio_test_user";
    private static final String MINIO_PASS = "minio_test_password_123";

    private static final GenericContainer<?> MINIO = new GenericContainer<>(
        "cgr.dev/chainguard/minio@sha256:f0c756e741c11dc1f85618403c28c39915cd5618ce41437aac80dfdfc4579d6d"
    )
        .withEnv("MINIO_ROOT_USER", MINIO_USER)
        .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASS)
        .withCommand("server", "/data")
        .withExposedPorts(9000)
        .waitingFor(Wait.forListeningPort());

    static {
        MINIO.start();
    }

    private static final String DB_URL = createFreshDatabase("chat3d");
    private static final String PM_EMAIL = "pm-chat3d@promanage.test";
    private static final String PUBSUB_PREFIX = "promanage:test:" + UUID.randomUUID().toString().substring(0, 8) + ":ws3d";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM 3d");
        registry.add("app.chat.ws.pubsub-prefix", () -> PUBSUB_PREFIX);
        registry.add("app.storage.minio.enabled", () -> "true");
        registry.add("app.storage.minio.endpoint", () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("app.storage.minio.presign-endpoint", () -> "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        registry.add("app.storage.minio.access-key", () -> MINIO_USER);
        registry.add("app.storage.minio.secret-key", () -> MINIO_PASS);
        registry.add("app.storage.minio.bucket", () -> "promanage-test-attachments");
        registry.add("app.storage.minio.max-file-bytes", () -> "2048");
        registry.add("spring.task.scheduling.enabled", () -> "true");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.outbox.redis.published-sweep-interval", () -> "1h");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private ChatAttachmentService attachmentService;

    @Autowired
    private AttachmentStorage attachmentStorage;

    @Autowired
    private CapturingEmailSender emailSender;

    private static String pmToken;

    private void ensureBootstrapped() throws Exception {
        if (pmToken != null) {
            return;
        }
        drainOutbox();
        String pmActivation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmActivation,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk());
        pmToken = login(PM_EMAIL, "PmStrongPass123!");
        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Chat3d Project",
                    "slug", "chat3d-project"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
    }

    @Test
    void editDeleteAndModerationEnforceAuthorizationConcurrencyAndTombstones() throws Exception {
        ensureBootstrapped();
        Actor author = createAndActivateEmployee("ed-auth-" + shortTag() + "@promanage.test", "Author User");
        Actor peer = createAndActivateEmployee("ed-peer-" + shortTag() + "@promanage.test", "Peer User");
        Actor lead = createAndActivateEmployee("ed-lead-" + shortTag() + "@promanage.test", "Lead User");
        Actor outsider = createAndActivateEmployee("ed-out-" + shortTag() + "@promanage.test", "Outsider User");

        UUID teamId = createTeam("ModTeam " + shortTag(), "mod-team-" + shortTag());
        addMember(teamId, author.employeeId(), "ENGINEER");
        addMember(teamId, peer.employeeId(), "ENGINEER");
        addMember(teamId, lead.employeeId(), "LEAD");
        drainOutbox();
        UUID roomId = findRoomIdForTeam(teamId);

        // Author sends message
        MvcResult sentRes = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Original hello"))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode sentJson = objectMapper.readTree(sentRes.getResponse().getContentAsString());
        String msgId = sentJson.get("messageId").asText();
        long seq = sentJson.get("seq").asLong();

        // Non-author, LEAD, and PM cannot edit someone else's message -> 403; outsider -> 404
        for (String token : List.of(peer.token(), lead.token(), pmToken)) {
            mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "Hacked"))))
                .andExpect(status().isForbidden());
        }
        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + outsider.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Outsider"))))
            .andExpect(status().isNotFound());

        // Author edits -> preserves seq, updates body & editedAt & version=1
        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Edited hello", "expectedVersion", 0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.seq").value(seq))
            .andExpect(jsonPath("$.body").value("Edited hello"))
            .andExpect(jsonPath("$.editedAt").isNotEmpty())
            .andExpect(jsonPath("$.version").value(1));

        // Stale expectedVersion -> 409
        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Stale edit", "expectedVersion", 0))))
            .andExpect(status().isConflict());

        // Peer engineer cannot delete author's message -> 403; outsider -> 404
        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + peer.token()))
            .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());

        // LEAD can moderate/delete in their own team room -> soft delete tombstone; repeated delete deterministic
        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + lead.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.seq").value(seq))
            .andExpect(jsonPath("$.body").value("Message deleted"))
            .andExpect(jsonPath("$.deletedAt").isNotEmpty());

        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.body").value("Message deleted"));

        // Editing a deleted message -> 409
        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Resurrect"))))
            .andExpect(status().isConflict());

        // Archive team -> READ_ONLY room returns 409 on edit & delete
        MvcResult msg2Res = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Before archive"))))
            .andExpect(status().isCreated())
            .andReturn();
        String msg2Id = objectMapper.readTree(msg2Res.getResponse().getContentAsString()).get("messageId").asText();

        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();

        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msg2Id)
                .header("Authorization", "Bearer " + author.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Archived edit"))))
            .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msg2Id)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isConflict());
    }

    @Test
    void searchIsRoomScopedExcludesDeletedAndPaginates() throws Exception {
        ensureBootstrapped();
        Actor user = createAndActivateEmployee("srch-" + shortTag() + "@promanage.test", "Search User");
        Actor outsider = createAndActivateEmployee("srch-out-" + shortTag() + "@promanage.test", "Search Outsider");
        UUID team1 = createTeam("SearchTeam1 " + shortTag(), "srch-t1-" + shortTag());
        UUID team2 = createTeam("SearchTeam2 " + shortTag(), "srch-t2-" + shortTag());
        addMember(team1, user.employeeId(), "ENGINEER");
        drainOutbox();
        UUID room1 = findRoomIdForTeam(team1);
        UUID room2 = findRoomIdForTeam(team2);

        String m1 = sendRestMessage(user.token(), room1, "Deploy phoenix pipeline alpha");
        String mDeleted = sendRestMessage(user.token(), room1, "Deploy phoenix secret deleted");
        String m3 = sendRestMessage(user.token(), room1, "Deploy phoenix pipeline beta");
        sendRestMessage(pmToken, room2, "Deploy phoenix other room");

        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", room1, mDeleted)
                .header("Authorization", "Bearer " + user.token()))
            .andExpect(status().isOk());

        // Non-member -> 404
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages/search", room1)
                .param("q", "phoenix")
                .header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());

        // Empty / oversized query -> 400
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages/search", room1)
                .param("q", "   ")
                .header("Authorization", "Bearer " + user.token()))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages/search", room1)
                .param("q", "a".repeat(201))
                .header("Authorization", "Bearer " + user.token()))
            .andExpect(status().isBadRequest());

        // Search excludes deleted & other room, and paginates with limit=1
        MvcResult page1 = mockMvc.perform(get("/api/v1/chats/{roomId}/messages/search", room1)
                .param("q", "phoenix")
                .param("limit", "1")
                .header("Authorization", "Bearer " + user.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].messageId").value(m3))
            .andExpect(jsonPath("$.hasMore").value(true))
            .andReturn();
        long oldestSeq = objectMapper.readTree(page1.getResponse().getContentAsString()).get("oldestSeq").asLong();

        mockMvc.perform(get("/api/v1/chats/{roomId}/messages/search", room1)
                .param("q", "phoenix")
                .param("beforeSeq", String.valueOf(oldestSeq))
                .param("limit", "5")
                .header("Authorization", "Bearer " + user.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].messageId").value(m1))
            .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void attachmentsVerifyMinioUploadEnforceOwnershipLimitsCleanupAndWsLifecycle() throws Exception {
        ensureBootstrapped();
        Actor userA = createAndActivateEmployee("att-a-" + shortTag() + "@promanage.test", "Attach A");
        Actor userB = createAndActivateEmployee("att-b-" + shortTag() + "@promanage.test", "Attach B");
        Actor outsider = createAndActivateEmployee("att-out-" + shortTag() + "@promanage.test", "Attach Out");

        UUID teamId = createTeam("AttachTeam " + shortTag(), "att-team-" + shortTag());
        UUID otherTeamId = createTeam("AttachOther " + shortTag(), "att-other-" + shortTag());
        addMember(teamId, userA.employeeId(), "ENGINEER");
        addMember(teamId, userB.employeeId(), "ENGINEER");
        addMember(otherTeamId, userA.employeeId(), "ENGINEER");
        drainOutbox();
        UUID roomId = findRoomIdForTeam(teamId);
        UUID otherRoomId = findRoomIdForTeam(otherTeamId);

        // Non-member presign -> 404; unsupported MIME -> 400
        mockMvc.perform(post("/api/v1/chats/{roomId}/attachments/presign", roomId)
                .header("Authorization", "Bearer " + outsider.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fileName", "doc.txt", "contentType", "text/plain", "sizeBytes", 10))))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/chats/{roomId}/attachments/presign", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fileName", "bad.exe", "contentType", "application/x-msdownload", "sizeBytes", 10))))
            .andExpect(status().isBadRequest());

        // Presign valid text/plain & upload directly to MinIO
        MvcResult presignRes = mockMvc.perform(post("/api/v1/chats/{roomId}/attachments/presign", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fileName", "notes.txt", "contentType", "text/plain", "sizeBytes", 12))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode presignJson = objectMapper.readTree(presignRes.getResponse().getContentAsString());
        String attachmentId = presignJson.get("attachmentId").asText();
        String uploadUrl = presignJson.get("uploadUrl").asText();

        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> putResp = http.send(
            HttpRequest.newBuilder(URI.create(uploadUrl))
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("hello minio!"))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(putResp.statusCode()).isBetween(200, 299);

        // User B cannot attach User A's upload -> 403
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + userB.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "body", "Stolen", "attachmentIds", List.of(attachmentId)))))
            .andExpect(status().isForbidden());

        // User A cannot attach to another room -> 400
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", otherRoomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "body", "Wrong room", "attachmentIds", List.of(attachmentId)))))
            .andExpect(status().isBadRequest());

        // Open WS for User B to observe message.new, message.updated, message.deleted
        WsClient wsB = connectAndAuth(userB.token());
        wsB.sendJson("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
        wsB.awaitType("room.synced");

        // User A sends message with attachment -> 201, User B receives via WS & can download from MinIO
        MvcResult msgRes = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "body", "See attached", "attachmentIds", List.of(attachmentId)))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.attachments.length()").value(1))
            .andReturn();
        JsonNode msgJson = objectMapper.readTree(msgRes.getResponse().getContentAsString());
        String msgId = msgJson.get("messageId").asText();
        String downloadUrl = msgJson.get("attachments").get(0).get("downloadUrl").asText();

        JsonNode wsNew = wsB.awaitType("message.new");
        assertThat(wsNew.get("payload").get("messageId").asText()).isEqualTo(msgId);
        assertThat(wsNew.get("payload").get("attachments").size()).isEqualTo(1);

        HttpResponse<String> getResp = http.send(
            HttpRequest.newBuilder(URI.create(downloadUrl)).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(getResp.statusCode()).isEqualTo(200);
        assertThat(getResp.body()).isEqualTo("hello minio!");

        // Reusing attachmentId -> 409
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "body", "Reuse", "attachmentIds", List.of(attachmentId)))))
            .andExpect(status().isConflict());

        // User A edits -> User B observes message.updated over WS
        mockMvc.perform(patch("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "See attached (v2)"))))
            .andExpect(status().isOk());
        JsonNode wsUpdated = wsB.awaitType("message.updated");
        assertThat(wsUpdated.get("payload").get("body").asText()).isEqualTo("See attached (v2)");

        // User A deletes -> User B observes message.deleted tombstone, attachments cleared
        mockMvc.perform(delete("/api/v1/chats/{roomId}/messages/{msgId}", roomId, msgId)
                .header("Authorization", "Bearer " + userA.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.attachments").isEmpty());
        JsonNode wsDeleted = wsB.awaitType("message.deleted");
        assertThat(wsDeleted.get("payload").get("body").asText()).isEqualTo("Message deleted");
        assertThat(wsDeleted.get("payload").get("attachments")).isEmpty();
        wsB.close();

        // Oversized object rejected after MinIO upload verification (limit set to 2048 bytes in props)
        MvcResult overRes = mockMvc.perform(post("/api/v1/chats/{roomId}/attachments/presign", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fileName", "big.txt", "contentType", "text/plain", "sizeBytes", 100))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode overJson = objectMapper.readTree(overRes.getResponse().getContentAsString());
        http.send(
            HttpRequest.newBuilder(URI.create(overJson.get("uploadUrl").asText()))
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("X".repeat(3000)))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "body", "Too big", "attachmentIds", List.of(overJson.get("attachmentId").asText())))))
            .andExpect(status().isBadRequest());

        // Abandoned upload cleanup removes expired pending object from MinIO
        MvcResult abRes = mockMvc.perform(post("/api/v1/chats/{roomId}/attachments/presign", roomId)
                .header("Authorization", "Bearer " + userA.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fileName", "orphan.txt", "contentType", "text/plain", "sizeBytes", 5))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode abJson = objectMapper.readTree(abRes.getResponse().getContentAsString());
        http.send(
            HttpRequest.newBuilder(URI.create(abJson.get("uploadUrl").asText()))
                .header("Content-Type", "text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("orphan"))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        mongoTemplate.updateFirst(
            Query.query(Criteria.where("attachmentId").is(abJson.get("attachmentId").asText())),
            new Update().set("expiresAt", Instant.now().minusSeconds(10_000)),
            PendingAttachmentDocument.class
        );
        int cleaned = attachmentService.cleanupAbandonedUploads();
        assertThat(cleaned).isGreaterThanOrEqualTo(1);
        assertThat(attachmentStorage.statObject(abJson.get("objectKey").asText())).isEmpty();

        // MinIO outage produces controlled 503 Service Unavailable
        var downProps = new com.promanage.config.AppProperties();
        downProps.getStorage().getMinio().setEnabled(true);
        downProps.getStorage().getMinio().setEndpoint("http://127.0.0.1:1");
        downProps.getStorage().getMinio().setPresignEndpoint("http://127.0.0.1:1");
        downProps.getStorage().getMinio().setAccessKey(MINIO_USER);
        downProps.getStorage().getMinio().setSecretKey(MINIO_PASS);
        var downStorage = new MinioAttachmentStorage(downProps);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> downStorage.statObject("chat/x/y/z"))
            .isInstanceOf(com.promanage.common.error.ApiException.class)
            .satisfies(ex -> assertThat(((com.promanage.common.error.ApiException) ex).getStatus().value()).isEqualTo(503));
    }

    private String sendRestMessage(String token, UUID roomId, String body) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", body))))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("messageId").asText();
    }

    private UUID findRoomIdForTeam(UUID teamId) {
        return jdbcTemplate.queryForObject(
            "SELECT id FROM chat_rooms WHERE team_id = ?",
            UUID.class,
            teamId
        );
    }

    private UUID createTeam(String name, String slug) throws Exception {
        MvcResult teamRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(teamRes.getResponse().getContentAsString()).get("id").asText());
    }

    private void addMember(UUID teamId, UUID employeeId, String role) throws Exception {
        if ("LEAD".equals(role)) {
            mockMvc.perform(put("/api/v1/teams/{teamId}/lead", teamId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of(
                        "employeeId", employeeId.toString(),
                        "previousLeadRole", "SENIOR"
                    ))))
                .andExpect(status().isOk());
            return;
        }
        mockMvc.perform(post("/api/v1/teams/{teamId}/members", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId.toString(),
                    "role", role
                ))))
            .andExpect(status().isCreated());
    }

    private Actor createAndActivateEmployee(String email, String fullName) throws Exception {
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
        return new Actor(login(email, "EmployeePass123!"), userId, employeeId);
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private void drainOutbox() {
        for (int i = 0; i < 25; i++) {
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

    private WsClient connectAndAuth(String jwt) throws Exception {
        MvcResult ticketRes = mockMvc.perform(post("/api/v1/ws/ticket")
                .header("Authorization", "Bearer " + jwt))
            .andExpect(status().isOk())
            .andReturn();
        String ticket = objectMapper.readTree(ticketRes.getResponse().getContentAsString()).get("ticket").asText();
        WsClient client = new WsClient(URI.create("ws://127.0.0.1:" + port + "/ws/chat"), objectMapper);
        client.sendJson("auth", Map.of("ticket", ticket));
        client.awaitType("auth.ok");
        return client;
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private record Actor(String token, UUID userId, UUID employeeId) {}

    private static final class WsClient implements WebSocket.Listener {
        private final ObjectMapper mapper;
        private final WebSocket ws;
        private final BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        private final StringBuilder textBuf = new StringBuilder();
        private final CountDownLatch closed = new CountDownLatch(1);

        WsClient(URI uri, ObjectMapper mapper) {
            this.mapper = mapper;
            this.ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, this).join();
        }

        void sendJson(String type, Object payload) throws Exception {
            ws.sendText(mapper.writeValueAsString(Map.of(
                "type", type,
                "id", UUID.randomUUID().toString(),
                "ts", Instant.now().toString(),
                "payload", payload
            )), true).join();
        }

        JsonNode awaitType(String expectedType) throws Exception {
            long deadline = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < deadline) {
                JsonNode frame = frames.poll(250, TimeUnit.MILLISECONDS);
                if (frame != null && expectedType.equals(frame.path("type").asText())) {
                    return frame;
                }
            }
            throw new AssertionError("Timed out waiting for WS frame: " + expectedType);
        }

        void close() throws Exception {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
            closed.await(2, TimeUnit.SECONDS);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            textBuf.append(data);
            if (last) {
                try {
                    frames.add(mapper.readTree(textBuf.toString().getBytes(StandardCharsets.UTF_8)));
                } catch (Exception ignored) {
                }
                textBuf.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.countDown();
            return null;
        }
    }
}
