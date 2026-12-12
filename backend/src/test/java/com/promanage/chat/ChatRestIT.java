package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class ChatRestIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("chatrest");
    private static final String PM_EMAIL = "pm-chatrest@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Rest");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.chat.rate-limit.max-messages", () -> 12);
        registry.add("app.chat.rate-limit.window", () -> "60s");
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
    private StringRedisTemplate redisTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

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
                    "name", "ProManage Chat Rest",
                    "slug", "promanage-chat-rest"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    @Test
    void nonMembersReceive404EverywhereWhilePmReadsAllAndEngineerIsolationEnforced() throws Exception {
        ensureProjectBootstrapped();

        Actor eng1 = createAndActivateEmployee("iso1-" + shortTag() + "@promanage.test", "Eng One");
        Actor eng2 = createAndActivateEmployee("iso2-" + shortTag() + "@promanage.test", "Eng Two");
        Actor lead1 = createAndActivateEmployee("lead1-" + shortTag() + "@promanage.test", "Lead One");

        UUID team1Id = createTeam("Iso Team1 " + shortTag(), "iso-t1-" + shortTag(), lead1.employeeId());
        UUID team2Id = createTeam("Iso Team2 " + shortTag(), "iso-t2-" + shortTag(), null);
        addTeamMember(team1Id, eng1.employeeId(), "ENGINEER");
        addTeamMember(team2Id, eng2.employeeId(), "ENGINEER");
        drainOutbox();

        UUID room1Id = chatRoomRepository.findByTeamId(team1Id).orElseThrow().getId();
        UUID room2Id = chatRoomRepository.findByTeamId(team2Id).orElseThrow().getId();
        UUID leadershipId = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow()
            .getId();

        // Send a message into room2 so we have a messageId to probe
        MvcResult msg2Res = mockMvc.perform(post("/api/v1/chats/{roomId}/messages", room2Id)
                .header("Authorization", "Bearer " + eng2.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Secret team2 msg"))))
            .andExpect(status().isCreated())
            .andReturn();
        String room2MsgId = objectMapper.readTree(msg2Res.getResponse().getContentAsString()).get("messageId").asText();

        // eng1 sees ONLY room1 in GET /chats
        MvcResult eng1List = mockMvc.perform(get("/api/v1/chats")
                .header("Authorization", "Bearer " + eng1.token()))
            .andExpect(status().isOk())
            .andReturn();
        List<String> eng1Rooms = roomIdsFromList(eng1List);
        assertThat(eng1Rooms).containsExactly(room1Id.toString());

        // lead1 sees room1 + leadership
        MvcResult lead1List = mockMvc.perform(get("/api/v1/chats")
                .header("Authorization", "Bearer " + lead1.token()))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(roomIdsFromList(lead1List)).contains(room1Id.toString(), leadershipId.toString())
            .doesNotContain(room2Id.toString());

        // PM sees all 3 (room1, room2, leadership + defaults)
        MvcResult pmList = mockMvc.perform(get("/api/v1/chats")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(roomIdsFromList(pmList)).contains(room1Id.toString(), room2Id.toString(), leadershipId.toString());
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages", room2Id)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());

        // eng1 gets 404 everywhere for room2, leadership, and random UUID
        for (UUID forbiddenRoom : List.of(room2Id, leadershipId, UUID.randomUUID())) {
            mockMvc.perform(get("/api/v1/chats/{roomId}", forbiddenRoom)
                    .header("Authorization", "Bearer " + eng1.token()))
                .andExpect(status().isNotFound());
            mockMvc.perform(get("/api/v1/chats/{roomId}/messages", forbiddenRoom)
                    .header("Authorization", "Bearer " + eng1.token()))
                .andExpect(status().isNotFound());
            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", forbiddenRoom)
                    .header("Authorization", "Bearer " + eng1.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "probe"))))
                .andExpect(status().isNotFound());
            mockMvc.perform(post("/api/v1/chats/{roomId}/read", forbiddenRoom)
                    .header("Authorization", "Bearer " + eng1.token())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("lastReadMessageId", room2MsgId))))
                .andExpect(status().isNotFound());
        }
    }

    @Test
    void memberAddAndRemoveImmediatelyUpdatesRestAccessAndReAddedMemberSeesFullHistory() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("readd-" + shortTag() + "@promanage.test", "ReAdded Eng");
        UUID teamId = createTeam("ReAdd Team " + shortTag(), "readd-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // Warm Redis membership cache and send message #1
        mockMvc.perform(get("/api/v1/chats/{roomId}", roomId)
                .header("Authorization", "Bearer " + eng.token()))
            .andExpect(status().isOk());
        sendMessage(pmToken, roomId, "Message before removal", null, null)
            .andExpect(status().isCreated());

        // Remove member -> drain -> cached membership evicted post-commit -> immediate 404 on REST
        mockMvc.perform(delete("/api/v1/teams/{teamId}/members/{empId}", teamId, eng.employeeId())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
        drainOutbox();

        mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Should fail"))))
            .andExpect(status().isNotFound());

        // PM posts a message while eng is absent
        sendMessage(pmToken, roomId, "Message during absence", null, null)
            .andExpect(status().isCreated());

        // Re-add member -> drain -> sees full history from seq=1 including message before, during, and after absence
        addTeamMember(teamId, eng.employeeId(), "SENIOR");
        drainOutbox();
        sendMessage(eng.token(), roomId, "Back again", null, null)
            .andExpect(status().isCreated());

        MvcResult histRes = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("limit", "50"))
            .andExpect(status().isOk())
            .andReturn();
        List<String> bodies = new ArrayList<>();
        for (JsonNode item : objectMapper.readTree(histRes.getResponse().getContentAsString()).get("items")) {
            bodies.add(item.get("body").asText());
        }
        assertThat(bodies).contains(
            "Message before removal",
            "Message during absence",
            "Back again"
        );
        assertThat(objectMapper.readTree(histRes.getResponse().getContentAsString()).get("items").get(0).get("seq").asLong())
            .isEqualTo(1L);
    }

    @Test
    void parallelSendersAllocateUniqueContiguousSeqAndWriteSenderSnapshot() throws Exception {
        ensureProjectBootstrapped();

        Actor eng1 = createAndActivateEmployee("p1-" + shortTag() + "@promanage.test", "Parallel One");
        Actor eng2 = createAndActivateEmployee("p2-" + shortTag() + "@promanage.test", "Parallel Two");
        UUID teamId = createTeam("Parallel " + shortTag(), "parallel-" + shortTag(), null);
        addTeamMember(teamId, eng1.employeeId(), "ENGINEER");
        addTeamMember(teamId, eng2.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        Document beforeCounter = mongoTemplate.findById(roomId.toString(), Document.class, "room_counters");
        long baseSeq = beforeCounter == null ? 0L : ((Number) beforeCounter.get("seq")).longValue();

        int senderCount = 8;
        ExecutorService pool = Executors.newFixedThreadPool(senderCount);
        CountDownLatch ready = new CountDownLatch(senderCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < senderCount; i++) {
                final int idx = i;
                final String tok = (i % 2 == 0) ? eng1.token() : eng2.token();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    MvcResult res = sendMessage(tok, roomId, "parallel-" + idx, null, UUID.randomUUID())
                        .andExpect(status().isCreated())
                        .andReturn();
                    JsonNode node = objectMapper.readTree(res.getResponse().getContentAsString());
                    assertThat(node.get("senderSnapshotName").asText()).isNotBlank();
                    return node.get("seq").asLong();
                }));
            }
            ready.await();
            start.countDown();

            Set<Long> seqs = new HashSet<>();
            for (Future<Long> f : futures) {
                seqs.add(f.get());
            }
            assertThat(seqs).hasSize(senderCount);
            List<Long> sorted = seqs.stream().sorted().toList();
            assertThat(sorted.getFirst()).isEqualTo(baseSeq + 1L);
            assertThat(sorted.getLast()).isEqualTo(baseSeq + senderCount);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void duplicateClientMessageIdReturns200WithOriginalWithoutAdvancingSeq() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("dup-" + shortTag() + "@promanage.test", "Dup Sender");
        UUID teamId = createTeam("DupTeam " + shortTag(), "dup-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        UUID clientMsgId = UUID.randomUUID();

        MvcResult firstRes = sendMessage(eng.token(), roomId, "Original body", null, clientMsgId)
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode firstJson = objectMapper.readTree(firstRes.getResponse().getContentAsString());

        long counterBeforeRetry = ((Number) mongoTemplate.findById(roomId.toString(), Document.class, "room_counters")
            .get("seq")).longValue();

        MvcResult retryRes = sendMessage(eng.token(), roomId, "Original body", null, clientMsgId)
            .andExpect(status().isOk())
            .andReturn();
        JsonNode retryJson = objectMapper.readTree(retryRes.getResponse().getContentAsString());

        assertThat(retryJson.get("messageId").asText()).isEqualTo(firstJson.get("messageId").asText());
        assertThat(retryJson.get("seq").asLong()).isEqualTo(firstJson.get("seq").asLong());
        long counterAfterRetry = ((Number) mongoTemplate.findById(roomId.toString(), Document.class, "room_counters")
            .get("seq")).longValue();
        assertThat(counterAfterRetry).isEqualTo(counterBeforeRetry);
    }

    @Test
    void concurrentDuplicateClientMessageIdReturnsOriginalWithoutDuplicateMessageAndAllowsSeqHoles() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("concdup-" + shortTag() + "@promanage.test", "ConcDup Sender");
        UUID teamId = createTeam("ConcDupTeam " + shortTag(), "concdup-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        UUID sharedClientMsgId = UUID.randomUUID();
        int threads = 8;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        record SendOutcome(int status, String messageId, long seq) {}
        List<Future<SendOutcome>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    MvcResult res = sendMessage(eng.token(), roomId, "Race body", null, sharedClientMsgId)
                        .andReturn();
                    int status = res.getResponse().getStatus();
                    assertThat(status).isIn(200, 201);
                    JsonNode body = objectMapper.readTree(res.getResponse().getContentAsString());
                    return new SendOutcome(status, body.get("messageId").asText(), body.get("seq").asLong());
                }));
            }
            ready.await();
            start.countDown();

            List<SendOutcome> outcomes = new ArrayList<>();
            for (Future<SendOutcome> f : futures) {
                outcomes.add(f.get());
            }

            long createdCount = outcomes.stream().filter(o -> o.status() == 201).count();
            long dupCount = outcomes.stream().filter(o -> o.status() == 200).count();
            assertThat(createdCount).isEqualTo(1);
            assertThat(dupCount).isEqualTo(threads - 1);

            Set<String> messageIds = outcomes.stream().map(SendOutcome::messageId).collect(java.util.stream.Collectors.toSet());
            Set<Long> seqs = outcomes.stream().map(SendOutcome::seq).collect(java.util.stream.Collectors.toSet());
            assertThat(messageIds).hasSize(1);
            assertThat(seqs).hasSize(1);

            long winningSeq = seqs.iterator().next();
            long storedDocs = mongoTemplate.count(
                Query.query(Criteria.where("roomId").is(roomId.toString()).and("clientMessageId").is(sharedClientMsgId.toString())),
                ChatMessageDocument.class
            );
            assertThat(storedDocs).isEqualTo(1L);

            // Racing unique-index losers increment room_counters before catching DuplicateKeyException, so counter >= winningSeq (holes allowed)
            long counterSeq = ((Number) mongoTemplate.findById(roomId.toString(), Document.class, "room_counters")
                .get("seq")).longValue();
            assertThat(counterSeq).isGreaterThanOrEqualTo(winningSeq);

            // Subsequent message lands cleanly at counterSeq + 1 even if holes exist below it
            MvcResult nextRes = sendMessage(eng.token(), roomId, "After race", null, UUID.randomUUID())
                .andExpect(status().isCreated())
                .andReturn();
            long nextSeq = objectMapper.readTree(nextRes.getResponse().getContentAsString()).get("seq").asLong();
            assertThat(nextSeq).isEqualTo(counterSeq + 1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cursorPaginationReturnsDeterministicSlicesAndRejectsInvalidBounds() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("page-" + shortTag() + "@promanage.test", "Page Eng");
        UUID teamId = createTeam("PageTeam " + shortTag(), "page-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        for (int i = 1; i <= 7; i++) {
            sendMessage(eng.token(), roomId, "msg-" + i, null, UUID.randomUUID())
                .andExpect(status().isCreated());
        }

        // Total messages = 2 system (ROOM_CREATED, MEMBER_JOINED) + 7 USER = 9 messages (seq 1..9)
        MvcResult p1 = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("limit", "4"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(true))
            .andExpect(jsonPath("$.items.length()").value(4))
            .andReturn();
        JsonNode p1Json = objectMapper.readTree(p1.getResponse().getContentAsString());
        assertThat(p1Json.get("oldestSeq").asLong()).isEqualTo(6L);
        assertThat(p1Json.get("newestSeq").asLong()).isEqualTo(9L);

        MvcResult p2 = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("beforeSeq", "6")
                .param("limit", "4"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(true))
            .andExpect(jsonPath("$.items.length()").value(4))
            .andReturn();
        JsonNode p2Json = objectMapper.readTree(p2.getResponse().getContentAsString());
        assertThat(p2Json.get("oldestSeq").asLong()).isEqualTo(2L);
        assertThat(p2Json.get("newestSeq").asLong()).isEqualTo(5L);

        MvcResult p3 = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("beforeSeq", "2")
                .param("limit", "4"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andReturn();
        assertThat(objectMapper.readTree(p3.getResponse().getContentAsString()).get("oldestSeq").asLong()).isEqualTo(1L);

        // Forward catch-up afterSeq=5
        MvcResult catchUp = mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("afterSeq", "5")
                .param("limit", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(false))
            .andExpect(jsonPath("$.items.length()").value(4))
            .andReturn();
        assertThat(objectMapper.readTree(catchUp.getResponse().getContentAsString()).get("items").get(0).get("seq").asLong())
            .isEqualTo(6L);

        // Invalid page limits and conflicting cursors -> 400
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("limit", "101"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .param("beforeSeq", "5")
                .param("afterSeq", "2"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void unreadCountsOnlyOthersUserMessagesAndRecomputesIdenticallyAfterRedisFlush() throws Exception {
        ensureProjectBootstrapped();

        Actor alice = createAndActivateEmployee("ua-" + shortTag() + "@promanage.test", "Alice U");
        Actor bob = createAndActivateEmployee("ub-" + shortTag() + "@promanage.test", "Bob U");
        UUID teamId = createTeam("UnreadTeam " + shortTag(), "unread-" + shortTag(), null);
        addTeamMember(teamId, alice.employeeId(), "ENGINEER");
        addTeamMember(teamId, bob.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // System messages exist (ROOM_CREATED, 2x MEMBER_JOINED) -> unread for Alice must be 0
        assertThat(unreadForRoom(alice.token(), roomId)).isZero();

        // Alice sends 2 messages -> Alice's unread stays 0; Bob's unread becomes 2
        sendMessage(alice.token(), roomId, "Alice 1", null, UUID.randomUUID()).andExpect(status().isCreated());
        sendMessage(alice.token(), roomId, "Alice 2", null, UUID.randomUUID()).andExpect(status().isCreated());
        assertThat(unreadForRoom(alice.token(), roomId)).isZero();
        assertThat(unreadForRoom(bob.token(), roomId)).isEqualTo(2L);

        // Bob sends 3 messages -> Alice's unread becomes 3; Bob's stays 2
        sendMessage(bob.token(), roomId, "Bob 1", null, UUID.randomUUID()).andExpect(status().isCreated());
        sendMessage(bob.token(), roomId, "Bob 2", null, UUID.randomUUID()).andExpect(status().isCreated());
        sendMessage(bob.token(), roomId, "Bob 3", null, UUID.randomUUID()).andExpect(status().isCreated());
        assertThat(unreadForRoom(alice.token(), roomId)).isEqualTo(3L);
        assertThat(unreadForRoom(bob.token(), roomId)).isEqualTo(2L);

        // Flush Redis completely and verify identical unread recomputation
        try (var conn = redisTemplate.getConnectionFactory().getConnection()) {
            conn.serverCommands().flushDb();
        }
        assertThat(unreadForRoom(alice.token(), roomId)).isEqualTo(3L);
        assertThat(unreadForRoom(bob.token(), roomId)).isEqualTo(2L);
    }

    @Test
    void readCursorsNeverMoveBackwardAndWorkInArchivedReadOnlyRoomsWhileSendsReturn409() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("rc-" + shortTag() + "@promanage.test", "ReadCursor Eng");
        UUID teamId = createTeam("CursorTeam " + shortTag(), "cursor-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        MvcResult m1Res = sendMessage(pmToken, roomId, "PM msg 1", null, UUID.randomUUID())
            .andExpect(status().isCreated())
            .andReturn();
        MvcResult m2Res = sendMessage(pmToken, roomId, "PM msg 2", null, UUID.randomUUID())
            .andExpect(status().isCreated())
            .andReturn();
        MvcResult m3Res = sendMessage(pmToken, roomId, "PM msg 3", null, UUID.randomUUID())
            .andExpect(status().isCreated())
            .andReturn();

        JsonNode m1 = objectMapper.readTree(m1Res.getResponse().getContentAsString());
        JsonNode m2 = objectMapper.readTree(m2Res.getResponse().getContentAsString());
        JsonNode m3 = objectMapper.readTree(m3Res.getResponse().getContentAsString());

        // Advance cursor to m2 (1 unread remaining: m3)
        mockMvc.perform(post("/api/v1/chats/{roomId}/read", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("lastReadMessageId", m2.get("messageId").asText()))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lastReadSeq").value(m2.get("seq").asLong()))
            .andExpect(jsonPath("$.unreadCount").value(1));

        // Attempt to move backward to m1 -> stays at m2!
        mockMvc.perform(post("/api/v1/chats/{roomId}/read", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("lastReadMessageId", m1.get("messageId").asText()))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lastReadMessageId").value(m2.get("messageId").asText()))
            .andExpect(jsonPath("$.lastReadSeq").value(m2.get("seq").asLong()))
            .andExpect(jsonPath("$.unreadCount").value(1));

        // Archive team -> READ_ONLY: sends rejected with 409, read cursor update to m3 SUCCEEDS with 200!
        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();

        sendMessage(eng.token(), roomId, "Cannot send when archived", null, UUID.randomUUID())
            .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/chats/{roomId}/read", roomId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("lastReadMessageId", m3.get("messageId").asText()))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lastReadSeq").value(m3.get("seq").asLong()))
            .andExpect(jsonPath("$.unreadCount").value(0));
    }

    @Test
    void crossRoomReplyToRejectedAndSameRoomReplyHydrated() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("rep-" + shortTag() + "@promanage.test", "Reply Eng");
        UUID teamA = createTeam("ReplyA " + shortTag(), "repa-" + shortTag(), null);
        UUID teamB = createTeam("ReplyB " + shortTag(), "repb-" + shortTag(), null);
        addTeamMember(teamA, eng.employeeId(), "ENGINEER");
        addTeamMember(teamB, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomA = chatRoomRepository.findByTeamId(teamA).orElseThrow().getId();
        UUID roomB = chatRoomRepository.findByTeamId(teamB).orElseThrow().getId();

        MvcResult msgARes = sendMessage(eng.token(), roomA, "Anchor in A", null, UUID.randomUUID())
            .andExpect(status().isCreated())
            .andReturn();
        UUID msgAId = UUID.fromString(objectMapper.readTree(msgARes.getResponse().getContentAsString()).get("messageId").asText());

        // Replying in roomB to a message from roomA -> 400 Bad Request
        sendMessage(eng.token(), roomB, "Cross-room reply", msgAId, UUID.randomUUID())
            .andExpect(status().isBadRequest());

        // Replying in roomA to msgAId -> 201 with hydrated replyTo preview
        sendMessage(eng.token(), roomA, "Same-room reply", msgAId, UUID.randomUUID())
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.replyTo.messageId").value(msgAId.toString()))
            .andExpect(jsonPath("$.replyTo.body").value("Anchor in A"))
            .andExpect(jsonPath("$.replyTo.senderName").value("Reply Eng"));
    }

    @Test
    void listRoomsSupportsPaginationHeadersAndBoundaries() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("pg-" + shortTag() + "@promanage.test", "Paged Eng");
        UUID team1 = createTeam("Pg1 " + shortTag(), "pg1-" + shortTag(), null);
        UUID team2 = createTeam("Pg2 " + shortTag(), "pg2-" + shortTag(), null);
        UUID team3 = createTeam("Pg3 " + shortTag(), "pg3-" + shortTag(), null);
        addTeamMember(team1, eng.employeeId(), "ENGINEER");
        addTeamMember(team2, eng.employeeId(), "ENGINEER");
        addTeamMember(team3, eng.employeeId(), "ENGINEER");
        drainOutbox();

        MvcResult p0 = mockMvc.perform(get("/api/v1/chats")
                .param("page", "0")
                .param("size", "2")
                .header("Authorization", "Bearer " + eng.token()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Total-Count", "3"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Has-More", "true"))
            .andReturn();
        assertThat(objectMapper.readTree(p0.getResponse().getContentAsString())).hasSize(2);

        MvcResult p1 = mockMvc.perform(get("/api/v1/chats")
                .param("page", "1")
                .param("size", "2")
                .header("Authorization", "Bearer " + eng.token()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Total-Count", "3"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Has-More", "false"))
            .andReturn();
        assertThat(objectMapper.readTree(p1.getResponse().getContentAsString())).hasSize(1);
    }

    @Test
    void bodyLengthAndRedisRateLimitsEnforced() throws Exception {
        ensureProjectBootstrapped();

        Actor eng = createAndActivateEmployee("rl-" + shortTag() + "@promanage.test", "RateLimit Eng");
        UUID teamId = createTeam("RateLimit " + shortTag(), "rl-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // Blank & > 4000 char bodies rejected with 400 without consuming message slot
        sendMessage(eng.token(), roomId, "   ", null, null).andExpect(status().isBadRequest());
        sendMessage(eng.token(), roomId, "x".repeat(4001), null, null).andExpect(status().isBadRequest());

        // Configured limit in @DynamicPropertySource is 12 messages / 60s
        for (int i = 0; i < 12; i++) {
            sendMessage(eng.token(), roomId, "msg-" + i, null, UUID.randomUUID())
                .andExpect(status().isCreated());
        }

        // 13th message returns 429 Too Many Requests with Retry-After header
        sendMessage(eng.token(), roomId, "msg-overflow", null, UUID.randomUUID())
            .andExpect(status().isTooManyRequests())
            .andExpect(header().exists("Retry-After"));
    }

    private org.springframework.test.web.servlet.ResultActions sendMessage(
        String token,
        UUID roomId,
        String body,
        UUID replyToMessageId,
        UUID clientMessageId
    ) throws Exception {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("body", body);
        if (replyToMessageId != null) {
            payload.put("replyToMessageId", replyToMessageId.toString());
        }
        if (clientMessageId != null) {
            payload.put("clientMessageId", clientMessageId.toString());
        }
        return mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(payload)));
    }

    private long unreadForRoom(String token, UUID roomId) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/chats")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andReturn();
        for (JsonNode room : objectMapper.readTree(res.getResponse().getContentAsString())) {
            if (roomId.toString().equals(room.get("id").asText())) {
                return room.get("unreadCount").asLong();
            }
        }
        throw new IllegalStateException("Room " + roomId + " not listed for user");
    }

    private List<String> roomIdsFromList(MvcResult res) throws Exception {
        List<String> ids = new ArrayList<>();
        for (JsonNode room : objectMapper.readTree(res.getResponse().getContentAsString())) {
            ids.add(room.get("id").asText());
        }
        return ids;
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
        String token = login(email, "EmployeePass123!");
        return new Actor(email, token, userId, employeeId);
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
}
