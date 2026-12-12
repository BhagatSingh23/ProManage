package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.ProManageApplication;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class ChatWebSocketIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("chatws");
    private static final String PM_EMAIL = "pm-chatws@promanage.test";
    private static final String PUBSUB_PREFIX = "promanage:test:" + UUID.randomUUID().toString().substring(0, 8) + ":ws";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Socket");
        registry.add("spring.task.scheduling.enabled", () -> "true");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.outbox.redis.published-sweep-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.chat.ws.pubsub-prefix", () -> PUBSUB_PREFIX);
        registry.add("app.chat.ws.pubsub-recovery-interval", () -> "200ms");
        registry.add("app.chat.ws.revalidation-interval", () -> "400ms");
        registry.add("app.chat.ws.heartbeat-interval", () -> "400ms");
        registry.add("app.chat.ws.max-sessions-per-user", () -> 3);
        registry.add("app.chat.ws.max-frame-bytes", () -> 4096);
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
    private StringRedisTemplate redisTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private CapturingEmailSender emailSender;

    private static String pmToken;
    private static UUID projectId;

    private void ensureProjectBootstrapped() throws Exception {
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

        MvcResult projRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "ProManage WS",
                    "slug", "promanage-ws"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    @Test
    void firstFrameTicketIsSingleUseRestSendsBroadcastAndTypingReceiptsWork() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("ws1-" + shortTag() + "@promanage.test", "WS Eng One");
        UUID teamId = createTeam("WS Team " + shortTag(), "ws-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // Issue single-use ticket for eng
        String ticket = issueTicket(eng.token());
        try (TestWsClient engWs = connectAndAuth(port, ticket);
             TestWsClient pmWs = connectAndAuth(port, issueTicket(pmToken))) {

            // Reusing the same ticket on a second connection fails (GETDEL atomic consume)
            try (TestWsClient reusedWs = TestWsClient.connectRaw(port, objectMapper)) {
                reusedWs.send("auth", Map.of("ticket", ticket));
                JsonNode err = reusedWs.awaitType("error", 3);
                assertThat(err.get("payload").get("code").asText()).isEqualTo("UNAUTHORIZED");
                assertThat(reusedWs.awaitCloseCode(3)).isEqualTo(4401);
            }

            // Subscribe both sockets via room.sync
            engWs.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            JsonNode synced = engWs.awaitType("room.synced", 3);
            assertThat(synced.get("payload").get("syncedUpToSeq").asLong()).isGreaterThanOrEqualTo(2L);

            pmWs.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            pmWs.awaitType("room.synced", 3);

            // REST send broadcasts message.new to open sockets
            MvcResult restSend = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "From REST broadcast"))))
                .andExpect(status().isCreated())
                .andReturn();
            String restMsgId = objectMapper.readTree(restSend.getResponse().getContentAsString()).get("messageId").asText();

            JsonNode fromRest = engWs.awaitMessageWithBody("From REST broadcast", 3);
            assertThat(fromRest.get("payload").get("messageId").asText()).isEqualTo(restMsgId);

            // Typing indicators
            engWs.send("typing.start", Map.of("roomId", roomId.toString()));
            JsonNode typingOn = pmWs.awaitType("typing.update", 3);
            assertThat(typingOn.get("payload").get("isTyping").asBoolean()).isTrue();
            assertThat(typingOn.get("payload").get("fullName").asText()).isEqualTo("WS Eng One");

            engWs.send("typing.stop", Map.of("roomId", roomId.toString()));
            JsonNode typingOff = pmWs.awaitType("typing.update", 3);
            assertThat(typingOff.get("payload").get("isTyping").asBoolean()).isFalse();

            // Read receipts over WS
            engWs.send("read.update", Map.of("roomId", roomId.toString(), "lastReadMessageId", restMsgId));
            JsonNode ack = engWs.awaitType("ack", 3);
            assertThat(ack.get("payload").get("lastReadMessageId").asText()).isEqualTo(restMsgId);
            JsonNode receipt = pmWs.awaitType("read.receipt", 3);
            assertThat(receipt.get("payload").get("userId").asText()).isEqualTo(eng.userId().toString());
            assertThat(receipt.get("payload").get("lastReadMessageId").asText()).isEqualTo(restMsgId);

            // Heartbeat carries latestSeqByRoom
            JsonNode hb = engWs.awaitType("heartbeat", 3);
            assertThat(hb.get("payload").get("latestSeqByRoom").get(roomId.toString()).asLong())
                .isGreaterThanOrEqualTo(3L);
        }
    }

    @Test
    void memberRemovalRevokesAlreadyOpenWebSocketImmediatelyAndDroppedControlFallsBackToRevalidation() throws Exception {
        ensureProjectBootstrapped();

        Actor eng1 = createAndActivateEmployee("rev1-" + shortTag() + "@promanage.test", "Revoke One");
        Actor eng2 = createAndActivateEmployee("rev2-" + shortTag() + "@promanage.test", "Revoke Two");
        UUID teamId = createTeam("RevokeTeam " + shortTag(), "rev-" + shortTag(), null);
        addTeamMember(teamId, eng1.employeeId(), "ENGINEER");
        addTeamMember(teamId, eng2.employeeId(), "ENGINEER");
        drainOutbox();
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        try (TestWsClient ws1 = connectAndAuth(port, issueTicket(eng1.token()));
             TestWsClient ws2 = connectAndAuth(port, issueTicket(eng2.token()))) {

            ws1.send("room.sync", Map.of("roomId", roomId.toString()));
            ws1.awaitType("room.synced", 3);
            ws2.send("room.sync", Map.of("roomId", roomId.toString()));
            ws2.awaitType("room.synced", 3);

            // 1) Normal removal triggers AFTER_COMMIT control event -> immediate access.revoked on open socket
            mockMvc.perform(delete("/api/v1/teams/{teamId}/members/{empId}", teamId, eng1.employeeId())
                    .header("Authorization", "Bearer " + pmToken))
                .andExpect(status().isNoContent());
            drainOutbox();

            JsonNode revoked = ws1.awaitType("access.revoked", 3);
            assertThat(revoked.get("payload").get("roomId").asText()).isEqualTo(roomId.toString());
            assertThat(revoked.get("payload").get("reason").asText()).isEqualTo("membership_removed");

            ws1.send("message.send", Map.of("roomId", roomId.toString(), "body", "Should fail now"));
            JsonNode errAfterRemove = ws1.awaitType("error", 3);
            assertThat(errAfterRemove.get("payload").get("code").asText()).isEqualTo("NOT_FOUND");

            // 2) Dropped control message simulation: delete eng2 directly in Postgres (no Redis control event)
            // Real @Scheduled revalidation backstop (400ms in IT) evicts subscription & emits access.revoked
            jdbcTemplate.update(
                "DELETE FROM chat_members WHERE room_id = ? AND user_id = ?",
                roomId,
                eng2.userId()
            );
            JsonNode revalidatedRevoke = ws2.awaitType("access.revoked", 3);
            assertThat(revalidatedRevoke.get("payload").get("roomId").asText()).isEqualTo(roomId.toString());
            assertThat(revalidatedRevoke.get("payload").get("reason").asText()).isEqualTo("revalidation");

            ws2.send("message.send", Map.of("roomId", roomId.toString(), "body", "Blocked by backstop"));
            JsonNode errAfterBackstop = ws2.awaitType("error", 3);
            assertThat(errAfterBackstop.get("payload").get("code").asText()).isEqualTo("NOT_FOUND");
        }
    }

    @Test
    void disconnectAndReconnectDeliversMissedMessagesFromLastContiguousSeqWithNoDuplicates() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("rec-" + shortTag() + "@promanage.test", "Reconnect Eng");
        UUID teamId = createTeam("ReconnectTeam " + shortTag(), "rec-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        long lastSeenSeq;
        List<String> receivedBeforeDisconnect = new ArrayList<>();
        try (TestWsClient ws = connectAndAuth(port, issueTicket(eng.token()))) {
            ws.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            List<JsonNode> initial = ws.drainUntilSynced(roomId, 3);
            for (JsonNode n : initial) {
                receivedBeforeDisconnect.add(n.get("payload").get("messageId").asText());
            }

            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "Before disconnect"))))
                .andExpect(status().isCreated());
            JsonNode liveBefore = ws.awaitMessageWithBody("Before disconnect", 3);
            lastSeenSeq = liveBefore.get("payload").get("seq").asLong();
            receivedBeforeDisconnect.add(liveBefore.get("payload").get("messageId").asText());
        }

        // Send 3 messages while eng is disconnected
        List<String> expectedMissedBodies = List.of("Missed 1", "Missed 2", "Missed 3");
        for (String body : expectedMissedBodies) {
            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", body))))
                .andExpect(status().isCreated());
        }

        // Reconnect and catch up via room.sync(afterSeq = lastSeenSeq)
        try (TestWsClient reconnected = connectAndAuth(port, issueTicket(eng.token()))) {
            reconnected.send("room.sync", Map.of("rooms", List.of(Map.of("roomId", roomId.toString(), "afterSeq", lastSeenSeq))));
            List<JsonNode> caughtUp = reconnected.drainUntilSynced(roomId, 3);
            List<String> caughtUpBodies = caughtUp.stream()
                .map(n -> n.get("payload").get("body").asText())
                .toList();
            assertThat(caughtUpBodies).containsExactly("Missed 1", "Missed 2", "Missed 3");

            // Ensure no overlap with previously seen messages
            for (JsonNode n : caughtUp) {
                assertThat(receivedBeforeDisconnect).doesNotContain(n.get("payload").get("messageId").asText());
            }
        }
    }

    @Test
    void twoBackendContextsFanOutMessagesViaRedisPubSubAndSubscriberReconnectsAfterPubSubDrop() throws Exception {
        ensureProjectBootstrapped();

        Actor userA = createAndActivateEmployee("ctxa-" + shortTag() + "@promanage.test", "Context A");
        Actor userB = createAndActivateEmployee("ctxb-" + shortTag() + "@promanage.test", "Context B");
        UUID teamId = createTeam("FanOutTeam " + shortTag(), "fanout-" + shortTag(), null);
        addTeamMember(teamId, userA.employeeId(), "ENGINEER");
        addTeamMember(teamId, userB.employeeId(), "ENGINEER");
        drainOutbox();
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // Start Context 2 pointing to the exact same Postgres, Mongo, and Redis containers
        try (ConfigurableApplicationContext ctx2 = new SpringApplicationBuilder(ProManageApplication.class)
                .profiles("test")
                .run(
                    "--server.port=0",
                    "--spring.task.scheduling.enabled=false",
                    "--app.bootstrap.pm-email=",
                    "--spring.datasource.url=" + DB_URL,
                    "--spring.datasource.username=" + APP_USER,
                    "--spring.datasource.password=" + APP_PASSWORD,
                    "--spring.flyway.enabled=false",
                    "--spring.data.redis.host=" + REDIS.getHost(),
                    "--spring.data.redis.port=" + REDIS.getMappedPort(6379),
                    "--spring.data.redis.password=" + REDIS_PASSWORD,
                    "--spring.data.mongodb.uri=" + buildAppMongoUri(),
                    "--app.outbox.dispatcher=postgres",
                    "--app.chat.ws.pubsub-prefix=" + PUBSUB_PREFIX,
                    "--app.chat.ws.pubsub-recovery-interval=200ms"
                )) {

            int port2 = Integer.parseInt(ctx2.getEnvironment().getProperty("local.server.port"));

            try (TestWsClient wsOnCtx1 = connectAndAuth(port, issueTicket(userA.token()));
                 TestWsClient wsOnCtx2 = connectAndAuth(port2, issueTicket(userB.token()))) {

                wsOnCtx1.send("room.sync", Map.of("roomId", roomId.toString()));
                wsOnCtx1.awaitType("room.synced", 3);
                wsOnCtx2.send("room.sync", Map.of("roomId", roomId.toString()));
                wsOnCtx2.awaitType("room.synced", 3);

                // Cross-context fan-out: userA sends on Context 1 -> userB receives on Context 2
                wsOnCtx1.send("message.send", Map.of(
                    "roomId", roomId.toString(),
                    "body", "Cross context hello",
                    "clientMessageId", UUID.randomUUID().toString()
                ));
                wsOnCtx1.awaitType("ack", 3);
                JsonNode deliveredOnCtx2 = wsOnCtx2.awaitMessageWithBody("Cross context hello", 4);
                assertThat(deliveredOnCtx2.get("payload").get("senderName").asText()).isEqualTo("Context A");

                // Redis subscriber reconnect test: kill all pubsub connections on Redis
                var killRes = REDIS.execInContainer(
                    "redis-cli", "-a", REDIS_PASSWORD, "--no-auth-warning",
                    "CLIENT", "KILL", "TYPE", "pubsub"
                );
                assertThat(killRes.getExitCode()).isZero();
                // Wait past 200ms recovery interval for RedisMessageListenerContainer to reconnect & resubscribe
                Thread.sleep(700L);

                wsOnCtx1.send("message.send", Map.of(
                    "roomId", roomId.toString(),
                    "body", "After Redis pubsub reconnect",
                    "clientMessageId", UUID.randomUUID().toString()
                ));
                wsOnCtx1.awaitType("ack", 3);
                JsonNode recoveredOnCtx2 = wsOnCtx2.awaitMessageWithBody("After Redis pubsub reconnect", 4);
                assertThat(recoveredOnCtx2.get("payload").get("body").asText()).isEqualTo("After Redis pubsub reconnect");
            }
        }
    }

    @Test
    void userAddedToTeamDuringOpenSessionReceivesRoomAddedAndHeartbeatKnownRooms() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("added-" + shortTag() + "@promanage.test", "Added Eng");

        try (TestWsClient ws = connectAndAuth(port, issueTicket(eng.token()))) {
            UUID teamId = createTeam("AddedTeam " + shortTag(), "added-" + shortTag(), null);
            addTeamMember(teamId, eng.employeeId(), "ENGINEER");
            drainOutbox();
            UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

            JsonNode added = ws.awaitType("room.added", 5);
            assertThat(added.get("payload").get("roomId").asText()).isEqualTo(roomId.toString());
            assertThat(added.get("payload").get("roomName").asText()).startsWith("AddedTeam");

            boolean knownRoomSeen = false;
            for (int i = 0; i < 8 && !knownRoomSeen; i++) {
                JsonNode heartbeat = ws.awaitType("heartbeat", 5);
                for (JsonNode known : heartbeat.get("payload").get("knownRooms")) {
                    if (roomId.toString().equals(known.asText())) {
                        knownRoomSeen = true;
                        break;
                    }
                }
            }
            assertThat(knownRoomSeen).isTrue();
        }
    }

    @Test
    void roomSyncIsCappedAtTwentyRoomsPerRequest() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("cap-" + shortTag() + "@promanage.test", "Cap Eng");
        try (TestWsClient ws = connectAndAuth(port, issueTicket(eng.token()))) {
            var rooms = new ArrayList<Map<String, String>>();
            for (int i = 0; i < 21; i++) {
                rooms.add(Map.of("roomId", UUID.randomUUID().toString()));
            }
            ws.send("room.sync", Map.of("rooms", rooms));

            JsonNode err = ws.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("INVALID_PAYLOAD");
            assertThat(err.get("payload").get("status").asInt()).isEqualTo(400);
        }
    }

    @Test
    void maxSessionsPerUserLimitRejectsExcessSessionWith4408() throws Exception {
        ensureProjectBootstrapped();
        Actor eng = createAndActivateEmployee("lim-sess-" + shortTag() + "@promanage.test", "Limits Sess Eng");

        try (TestWsClient s1 = connectAndAuth(port, issueTicket(eng.token()));
             TestWsClient s2 = connectAndAuth(port, issueTicket(eng.token()));
             TestWsClient s3 = connectAndAuth(port, issueTicket(eng.token()))) {

            try (TestWsClient s4 = TestWsClient.connectRaw(port, objectMapper)) {
                s4.send("auth", Map.of("ticket", issueTicket(eng.token())));
                JsonNode err = s4.awaitType("error", 3);
                assertThat(err.get("payload").get("code").asText()).isEqualTo("TOO_MANY_SESSIONS");
                assertThat(s4.awaitCloseCode(3)).isEqualTo(4408);
            }
        }
    }

    @Test
    void oversizedWebSocketFrameClosesWith1009() throws Exception {
        ensureProjectBootstrapped();
        Actor eng = createAndActivateEmployee("lim-frame-" + shortTag() + "@promanage.test", "Limits Frame Eng");

        try (TestWsClient s1 = connectAndAuth(port, issueTicket(eng.token()))) {
            String hugeBody = "x".repeat(5000);
            s1.sendRaw(hugeBody);
            assertThat(s1.awaitCloseCode(3)).isEqualTo(1009);
        }
    }

    @Test
    void inactiveUserRejectedAtWebSocketAuth() throws Exception {
        ensureProjectBootstrapped();
        Actor eng = createAndActivateEmployee("ws-inact-" + shortTag() + "@promanage.test", "WS Inactive");
        String preSuspendTicket = issueTicket(eng.token());

        mockMvc.perform(post("/api/v1/users/{userId}/suspend", eng.userId())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", "Suspended before auth"))))
            .andExpect(status().isOk());

        try (TestWsClient ws = TestWsClient.connectRaw(port, objectMapper)) {
            ws.send("auth", Map.of("ticket", preSuspendTicket));
            JsonNode err = ws.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("UNAUTHORIZED");
            assertThat(ws.awaitCloseCode(3)).isEqualTo(4401);
        }
    }

    @Test
    void suspendedUserOpenSocketClosedViaControlPath() throws Exception {
        ensureProjectBootstrapped();
        Actor eng = createAndActivateEmployee("wssusp1-" + shortTag() + "@promanage.test", "WS Susp One");
        UUID teamId = createTeam("WS Susp Team " + shortTag(), "ws-susp-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        String defaultTicket = issueTicket(eng.token());
        Long ttlSeconds = redisTemplate.getExpire("promanage:ws:ticket:" + defaultTicket, TimeUnit.SECONDS);
        assertThat(ttlSeconds).isNotNull().isBetween(1L, 30L);

        try (TestWsClient ws1 = connectAndAuth(port, defaultTicket)) {
            ws1.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws1.drainUntilSynced(roomId, 3);

            mockMvc.perform(post("/api/v1/users/{userId}/suspend", eng.userId())
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("reason", "Suspended while connected"))))
                .andExpect(status().isOk());

            JsonNode suspendedErr = ws1.awaitType("error", 3);
            assertThat(suspendedErr.get("payload").get("code").asText()).isEqualTo("ACCOUNT_SUSPENDED");
            assertThat(ws1.awaitCloseCode(3)).isEqualTo(4403);
        }
    }

    @Test
    void clientMessageIdDedupeOverWebSocketAndRemovedUserCannotResubscribe() throws Exception {
        ensureProjectBootstrapped();

        Actor eng1 = createAndActivateEmployee("wsded1-" + shortTag() + "@promanage.test", "WS Dedupe One");
        Actor eng2 = createAndActivateEmployee("wsded2-" + shortTag() + "@promanage.test", "WS Dedupe Two");
        UUID teamId = createTeam("WS Dedupe Team " + shortTag(), "ws-ded-" + shortTag(), null);
        addTeamMember(teamId, eng1.employeeId(), "ENGINEER");
        addTeamMember(teamId, eng2.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        UUID clientMsgId = UUID.randomUUID();

        try (TestWsClient ws1 = connectAndAuth(port, issueTicket(eng1.token()));
             TestWsClient ws2 = connectAndAuth(port, issueTicket(eng2.token()))) {
            ws1.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws2.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws1.drainUntilSynced(roomId, 3);
            ws2.drainUntilSynced(roomId, 3);

            ws1.send("message.send", Map.of(
                "roomId", roomId.toString(),
                "body", "WS dedupe once",
                "clientMessageId", clientMsgId.toString()
            ));
            JsonNode ack1 = ws1.awaitType("ack", 3);
            assertThat(ack1.get("payload").get("duplicate").asBoolean()).isFalse();
            String messageId = ack1.get("payload").get("messageId").asText();
            long seq = ack1.get("payload").get("seq").asLong();

            JsonNode delivered = ws2.awaitMessageWithBody("WS dedupe once", 3);
            assertThat(delivered.get("payload").get("messageId").asText()).isEqualTo(messageId);

            // Duplicate send with same clientMessageId over WS
            ws1.send("message.send", Map.of(
                "roomId", roomId.toString(),
                "body", "WS dedupe once",
                "clientMessageId", clientMsgId.toString()
            ));
            JsonNode ack2 = ws1.awaitType("ack", 3);
            assertThat(ack2.get("payload").get("duplicate").asBoolean()).isTrue();
            assertThat(ack2.get("payload").get("messageId").asText()).isEqualTo(messageId);
            assertThat(ack2.get("payload").get("seq").asLong()).isEqualTo(seq);

            Thread.sleep(300);
            boolean extraMsg = false;
            JsonNode f;
            while ((f = ws2.queue().poll()) != null) {
                if ("message.new".equals(f.path("type").asText())
                    && messageId.equals(f.path("payload").path("messageId").asText())) {
                    extraMsg = true;
                }
            }
            assertThat(extraMsg).isFalse();

            long count = mongoTemplate.count(
                Query.query(Criteria.where("roomId").is(roomId.toString()).and("clientMessageId").is(clientMsgId.toString())),
                "messages"
            );
            assertThat(count).isEqualTo(1L);
        }

        // Remove eng2 and verify eng2 cannot re-subscribe with room.sync
        mockMvc.perform(delete("/api/v1/teams/{teamId}/members/{employeeId}", teamId, eng2.employeeId())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
        drainOutbox();

        try (TestWsClient ws2New = connectAndAuth(port, issueTicket(eng2.token()))) {
            ws2New.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            JsonNode err = ws2New.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("NOT_FOUND");
        }
    }

    @Test
    void readOnlyRoomRejectsSendAndTypingOverWsButAllowsReadUpdate() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("wsro-" + shortTag() + "@promanage.test", "WS ReadOnly");
        UUID teamId = createTeam("WS RO Team " + shortTag(), "ws-ro-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        try (TestWsClient ws = connectAndAuth(port, issueTicket(eng.token()))) {
            ws.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws.drainUntilSynced(roomId, 3);

            ws.send("message.send", Map.of("roomId", roomId.toString(), "body", "Before archive"));
            JsonNode ack = ws.awaitType("ack", 3);
            String msgId = ack.get("payload").get("messageId").asText();
            long msgSeq = ack.get("payload").get("seq").asLong();

            mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamId)
                    .header("Authorization", "Bearer " + pmToken))
                .andExpect(status().isOk());
            drainOutbox();

            ws.send("message.send", Map.of("roomId", roomId.toString(), "body", "Blocked in RO"));
            JsonNode sendErr = ws.awaitType("error", 3);
            assertThat(sendErr.get("payload").get("status").asInt()).isEqualTo(409);

            ws.send("typing.start", Map.of("roomId", roomId.toString()));
            JsonNode typingErr = ws.awaitType("error", 3);
            assertThat(typingErr.get("payload").get("status").asInt()).isEqualTo(409);

            ws.send("read.update", Map.of("roomId", roomId.toString(), "lastReadMessageId", msgId));
            JsonNode readAck = ws.awaitType("ack", 3);
            assertThat(readAck.get("payload").get("lastReadSeq").asLong()).isEqualTo(msgSeq);
        }
    }

    @Test
    void messagePublishedDuringPubSubOutageRecoveredViaLatestSeqHeartbeat() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("wshb-" + shortTag() + "@promanage.test", "WS Heartbeat");
        UUID teamId = createTeam("WS HB Team " + shortTag(), "ws-hb-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        try (TestWsClient ws = connectAndAuth(port, issueTicket(eng.token()))) {
            ws.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws.drainUntilSynced(roomId, 3);

            ws.send("message.send", Map.of("roomId", roomId.toString(), "body", "Baseline msg"));
            long baselineSeq = ws.awaitType("ack", 3).get("payload").get("seq").asLong();

            // Kill pub/sub subscribers right before publishing so live broadcast is missed
            var killRes = REDIS.execInContainer(
                "redis-cli", "-a", REDIS_PASSWORD, "--no-auth-warning",
                "CLIENT", "KILL", "TYPE", "pubsub"
            );
            assertThat(killRes.getExitCode()).isZero();

            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "Published during outage"))))
                .andExpect(status().isCreated());

            long latestSeen = 0;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                JsonNode f = ws.queue().poll(200, TimeUnit.MILLISECONDS);
                if (f != null && "heartbeat".equals(f.path("type").asText())) {
                    latestSeen = f.path("payload").path("latestSeqByRoom").path(roomId.toString()).asLong(0);
                    if (latestSeen > baselineSeq) {
                        break;
                    }
                }
            }
            assertThat(latestSeen).isGreaterThan(baselineSeq);

            // Client detects latestSeq > localSeq and recovers via room.sync
            ws.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", baselineSeq));
            List<JsonNode> recovered = ws.drainUntilSynced(roomId, 3);
            assertThat(recovered)
                .extracting(n -> n.get("payload").get("body").asText())
                .contains("Published during outage");
        }
    }

    @Test
    void chatMessageNotificationSkipsUserCurrentlyViewingRoom() throws Exception {
        ensureProjectBootstrapped();

        Actor engViewing = createAndActivateEmployee("wsfocus-view-" + shortTag() + "@promanage.test", "Eng Viewing");
        Actor engAway = createAndActivateEmployee("wsfocus-away-" + shortTag() + "@promanage.test", "Eng Away");
        UUID teamId = createTeam("WS Focus Team " + shortTag(), "ws-focus-" + shortTag(), null);
        addTeamMember(teamId, engViewing.employeeId(), "ENGINEER");
        addTeamMember(teamId, engAway.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        try (TestWsClient ws = connectAndAuth(port, issueTicket(engViewing.token()))) {
            ws.send("room.focus", Map.of("roomId", roomId.toString()));
            ws.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
            ws.drainUntilSynced(roomId, 3);

            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "Hi while viewing"))))
                .andExpect(status().isCreated());
            drainOutbox();

            MvcResult viewingRes = mockMvc.perform(get("/api/v1/notifications?unreadOnly=true")
                    .header("Authorization", "Bearer " + engViewing.token()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode viewingItems = objectMapper.readTree(viewingRes.getResponse().getContentAsString()).get("items");
            assertThat(viewingItems.toString()).doesNotContain("CHAT_MESSAGE");

            MvcResult awayRes = mockMvc.perform(get("/api/v1/notifications?unreadOnly=true")
                    .header("Authorization", "Bearer " + engAway.token()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode awayItems = objectMapper.readTree(awayRes.getResponse().getContentAsString()).get("items");
            assertThat(awayItems.toString()).contains("CHAT_MESSAGE");
        }
    }

    @Test
    void roomFocusSuppressesNotificationAcrossTwoContexts() throws Exception {
        ensureProjectBootstrapped();

        Actor engViewingOnCtx2 = createAndActivateEmployee("wsfocus-ctx2-" + shortTag() + "@promanage.test", "Eng Ctx2");
        UUID teamId = createTeam("WS Focus Ctx2 " + shortTag(), "ws-focus-ctx2-" + shortTag(), null);
        addTeamMember(teamId, engViewingOnCtx2.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        try (ConfigurableApplicationContext ctx2 = new SpringApplicationBuilder(ProManageApplication.class)
                .profiles("test")
                .run(
                    "--server.port=0",
                    "--spring.task.scheduling.enabled=false",
                    "--app.bootstrap.pm-email=",
                    "--spring.datasource.url=" + DB_URL,
                    "--spring.datasource.username=" + APP_USER,
                    "--spring.datasource.password=" + APP_PASSWORD,
                    "--spring.flyway.enabled=false",
                    "--spring.data.redis.host=" + REDIS.getHost(),
                    "--spring.data.redis.port=" + REDIS.getMappedPort(6379),
                    "--spring.data.redis.password=" + REDIS_PASSWORD,
                    "--spring.data.mongodb.uri=" + buildAppMongoUri(),
                    "--app.outbox.dispatcher=postgres",
                    "--app.chat.ws.pubsub-prefix=" + PUBSUB_PREFIX,
                    "--app.chat.ws.pubsub-recovery-interval=200ms"
                )) {
            int port2 = Integer.parseInt(ctx2.getEnvironment().getProperty("local.server.port"));
            try (TestWsClient wsOnCtx2 = connectAndAuth(port2, issueTicket(engViewingOnCtx2.token()))) {
                wsOnCtx2.send("room.focus", Map.of("roomId", roomId.toString()));
                wsOnCtx2.send("room.sync", Map.of("roomId", roomId.toString(), "afterSeq", 0));
                wsOnCtx2.drainUntilSynced(roomId, 3);

                // PM sends on Context 1; Context 1's outbox handler checks Redis focus written by Context 2
                mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                        .header("Authorization", "Bearer " + pmToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Cross-instance focus"))))
                    .andExpect(status().isCreated());
                drainOutbox();

                MvcResult res = mockMvc.perform(get("/api/v1/notifications?unreadOnly=true")
                        .header("Authorization", "Bearer " + engViewingOnCtx2.token()))
                    .andExpect(status().isOk())
                    .andReturn();
                JsonNode items = objectMapper.readTree(res.getResponse().getContentAsString()).get("items");
                assertThat(items.toString()).doesNotContain("CHAT_MESSAGE");
            }
        }
    }

    private String buildAppMongoUri() {
        String dbTag = DB_URL.substring(DB_URL.lastIndexOf('/') + 1);
        return "mongodb://" + APP_USER + ":" + APP_PASSWORD
            + "@" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017)
            + "/" + dbTag + "?authSource=" + dbTag;
    }

    private TestWsClient connectAndAuth(int targetPort, String ticket) throws Exception {
        TestWsClient client = TestWsClient.connectRaw(targetPort, objectMapper);
        client.send("auth", Map.of("ticket", ticket));
        JsonNode authOk = client.awaitType("auth.ok", 3);
        assertThat(authOk.get("payload").get("sessionId").asText()).isNotBlank();
        return client;
    }

    private String issueTicket(String jwt) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/ws/ticket")
                .header("Authorization", "Bearer " + jwt))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("ticket").asText();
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

    private UUID createTeam(String name, String slug, UUID leadEmployeeId) throws Exception {
        Map<String, Object> body = leadEmployeeId != null
            ? Map.of("name", name, "slug", slug, "leadEmployeeId", leadEmployeeId.toString())
            : Map.of("name", name, "slug", slug);
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void addTeamMember(UUID teamId, UUID employeeId, String role) throws Exception {
        mockMvc.perform(post("/api/v1/teams/{teamId}/members", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId.toString(),
                    "role", role
                ))))
            .andExpect(status().isCreated());
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private record Actor(String email, String token, UUID userId, UUID employeeId) {}

    static final class TestWsClient implements AutoCloseable {
        private final WebSocket socket;
        private final ObjectMapper mapper;
        private final BlockingQueue<JsonNode> frames;
        private final CountDownLatch closedLatch;
        private final int[] closeHolder;

        private TestWsClient(
            WebSocket socket,
            ObjectMapper mapper,
            BlockingQueue<JsonNode> frames,
            CountDownLatch closedLatch,
            int[] closeHolder
        ) {
            this.socket = socket;
            this.mapper = mapper;
            this.frames = frames;
            this.closedLatch = closedLatch;
            this.closeHolder = closeHolder;
        }

        static TestWsClient connectRaw(int port, ObjectMapper mapper) throws Exception {
            BlockingQueue<JsonNode> q = new LinkedBlockingQueue<>();
            CountDownLatch closed = new CountDownLatch(1);
            int[] closeHolder = new int[] { -1 };
            StringBuilder buffer = new StringBuilder();

            WebSocket.Listener listener = new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket webSocket) {
                    webSocket.request(1);
                }

                @Override
                public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                    buffer.append(data);
                    if (last) {
                        String json = buffer.toString();
                        buffer.setLength(0);
                        try {
                            q.offer(mapper.readTree(json));
                        } catch (Exception ignored) {
                            // Ignored malformed test frame
                        }
                    }
                    webSocket.request(1);
                    return null;
                }

                @Override
                public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                    closeHolder[0] = statusCode;
                    closed.countDown();
                    return null;
                }
            };

            WebSocket ws = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws/chat"), listener)
                .get(5, TimeUnit.SECONDS);

            return new TestWsClient(ws, mapper, q, closed, closeHolder);
        }

        BlockingQueue<JsonNode> queue() {
            return frames;
        }

        int closeCodeValue() {
            return closeHolder[0];
        }

        CountDownLatch closedLatchRef() {
            return closedLatch;
        }

        void send(String type, Map<String, Object> payload) throws Exception {
            Map<String, Object> env = new LinkedHashMap<>();
            env.put("type", type);
            env.put("id", UUID.randomUUID().toString());
            env.put("ts", Instant.now().toString());
            env.put("payload", payload);
            socket.sendText(mapper.writeValueAsString(env), true).get(5, TimeUnit.SECONDS);
        }

        void sendRaw(String raw) throws Exception {
            socket.sendText(raw, true).get(5, TimeUnit.SECONDS);
        }

        JsonNode awaitType(String expectedType, int seconds) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                long rem = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                JsonNode n = queue().poll(rem, TimeUnit.MILLISECONDS);
                if (n != null && expectedType.equals(n.path("type").asText())) {
                    return n;
                }
            }
            throw new AssertionError("Timed out waiting for WS frame type=" + expectedType);
        }

        JsonNode awaitMessageWithBody(String body, int seconds) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                long rem = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                JsonNode n = queue().poll(rem, TimeUnit.MILLISECONDS);
                if (n != null
                    && "message.new".equals(n.path("type").asText())
                    && body.equals(n.path("payload").path("body").asText())) {
                    return n;
                }
            }
            throw new AssertionError("Timed out waiting for message.new body=" + body);
        }

        List<JsonNode> drainUntilSynced(UUID roomId, int seconds) throws Exception {
            List<JsonNode> out = new ArrayList<>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < deadline) {
                long rem = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                JsonNode n = queue().poll(rem, TimeUnit.MILLISECONDS);
                if (n == null) {
                    continue;
                }
                String t = n.path("type").asText();
                if ("message.new".equals(t) && roomId.toString().equals(n.path("payload").path("roomId").asText())) {
                    out.add(n);
                } else if ("room.synced".equals(t) && roomId.toString().equals(n.path("payload").path("roomId").asText())) {
                    return out;
                }
            }
            throw new AssertionError("Timed out waiting for room.synced roomId=" + roomId);
        }

        int awaitCloseCode(int seconds) throws Exception {
            boolean closed = closedLatchRef().await(seconds, TimeUnit.SECONDS);
            assertThat(closed).isTrue();
            return closeCodeValue();
        }

        @Override
        public void close() {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done");
            } catch (Exception ignored) {
                // Ignore if already closed
            }
        }
    }
}
