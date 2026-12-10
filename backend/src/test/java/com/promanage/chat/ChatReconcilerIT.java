package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.MongoSecurityException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Import({IntegrationTestSupport.TestMailConfig.class, ChatReconcilerIT.FailOnceSequenceConfig.class})
class ChatReconcilerIT extends IntegrationTestSupport {

    @TestConfiguration
    static class FailOnceSequenceConfig {
        static final AtomicInteger FAIL_NEXT = new AtomicInteger(0);

        @Bean
        @Primary
        RoomSequenceGenerator failingAwareSequenceGenerator(MongoTemplate mongoTemplate) {
            MongoRoomSequenceGenerator delegate = new MongoRoomSequenceGenerator(mongoTemplate);
            return roomId -> {
                if (FAIL_NEXT.getAndUpdate(v -> Math.max(0, v - 1)) > 0) {
                    throw new MongoException("Simulated Mongo outage");
                }
                return delegate.nextSeq(roomId);
            };
        }
    }

    private static final String DB_URL = createFreshDatabase("chatrec");
    private static final String PM_EMAIL = "pm-chatrec@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "Alice PM");
        // Disable background interference so tests drive outbox & sweep deterministically
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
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
    private ChatReconcilerService reconcilerService;

    @Autowired
    private ChatSystemMessageService systemMessageService;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private ChatMemberRepository chatMemberRepository;

    @Autowired
    private ChatReconcilerOutboxHandler reconcilerOutboxHandler;

    @Autowired
    private CapturingEmailSender emailSender;

    @Value("${spring.data.mongodb.uri}")
    private String appMongoUri;

    private static String pmToken;
    private static UUID pmUserId;
    private static UUID projectId;

    private void ensureProjectBootstrapped() throws Exception {
        if (pmToken != null) {
            return;
        }
        drainOutbox();
        String pmActivation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        activateUser(pmActivation, "PmStrongPass123!");
        pmToken = login(PM_EMAIL, "PmStrongPass123!");
        pmUserId = jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, PM_EMAIL);

        MvcResult projRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "ProManage Chat",
                    "slug", "promanage-chat"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    @Test
    @Order(1)
    void projectCreationCreatesLeadershipAndDefaultTeamChatsWithPmAndSystemMessages() throws Exception {
        ensureProjectBootstrapped();

        ChatRoomEntity leadership = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow();
        assertThat(leadership.getName()).isEqualTo("Leadership");
        assertThat(leadership.getStatus()).isEqualTo(ChatRoomStatus.ACTIVE);
        assertThat(chatMemberRepository.findAllByRoomId(leadership.getId()))
            .extracting(ChatMemberEntity::getUserId)
            .containsExactly(pmUserId);

        List<ChatRoomEntity> rooms = chatRoomRepository.findAllByProjectIdOrderByCreatedAtAsc(projectId);
        // 1 leadership + 5 default teams
        assertThat(rooms).hasSize(6);

        List<ChatMessageDocument> leadershipMsgs = messagesInRoom(leadership.getId());
        assertThat(leadershipMsgs).hasSize(1);
        assertThat(leadershipMsgs.getFirst().getSenderType()).isEqualTo("SYSTEM");
        assertThat(leadershipMsgs.getFirst().getSenderSnapshotName()).isEqualTo("System");
        assertThat(leadershipMsgs.getFirst().getSystemEventType()).isEqualTo("ROOM_CREATED");
        assertThat(leadershipMsgs.getFirst().getSeq()).isEqualTo(1L);
    }

    @Test
    @Order(2)
    void teamCreationAddsPmAndMemberAddRemoveAndUserActivatedTriggerReconcile() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth preActivated = createAndActivateEmployee("dev1-" + shortTag() + "@promanage.test", "Dev One");
        EmployeeAuth invitedNotActive = createAndInviteWithoutActivating(
            "dev2-" + shortTag() + "@promanage.test",
            "Dev Two"
        );

        UUID teamId = createTeam("Core API", "core-api-" + shortTag(), null);
        drainOutbox();

        ChatRoomEntity room = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        assertThat(room.getStatus()).isEqualTo(ChatRoomStatus.ACTIVE);
        assertThat(memberUserIds(room.getId())).containsExactly(pmUserId);

        // Add active employee + invited-not-activated employee to team
        addTeamMember(teamId, preActivated.employeeId(), "SENIOR");
        addTeamMember(teamId, invitedNotActive.employeeId(), "ENGINEER");
        drainOutbox();

        // Only active users belong to chat_members right now
        assertThat(memberUserIds(room.getId())).containsExactlyInAnyOrder(pmUserId, preActivated.userId());

        // Fix #2: USER_ACTIVATED reconciles the already-assigned member immediately upon activation
        String token2 = emailSender.latestTokenFor(invitedNotActive.email()).orElseThrow();
        activateUser(token2, "DevTwoPass123!");
        drainOutbox();
        assertThat(memberUserIds(room.getId()))
            .containsExactlyInAnyOrder(pmUserId, preActivated.userId(), invitedNotActive.userId());

        // Removing a member deletes from chat_members and records MEMBER_REMOVED system message
        mockMvc.perform(delete("/api/v1/teams/{teamId}/members/{employeeId}", teamId, preActivated.employeeId())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());
        drainOutbox();

        assertThat(memberUserIds(room.getId())).containsExactlyInAnyOrder(pmUserId, invitedNotActive.userId());
        List<ChatMessageDocument> roomMessages = messagesInRoom(room.getId());
        assertThat(roomMessages)
            .extracting(ChatMessageDocument::getSystemEventType)
            .contains("ROOM_CREATED", "MEMBER_JOINED", "MEMBER_REMOVED");
        assertThat(roomMessages)
            .allSatisfy(m -> {
                assertThat(m.getSenderSnapshotName()).isEqualTo("System");
                assertThat(m.getMessageId()).isNotBlank();
            });
    }

    @Test
    @Order(3)
    void threeTeamLeadAppearsOnceInLeadershipAndRemovedOnlyAfterLastEndsAndArchivedLeadRule() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth multiLead = createAndActivateEmployee("lead3-" + shortTag() + "@promanage.test", "Multi Lead");
        EmployeeAuth backupLead = createAndActivateEmployee("backup-" + shortTag() + "@promanage.test", "Backup Lead");

        UUID teamA = createTeam("Alpha " + shortTag(), "alpha-" + shortTag(), multiLead.employeeId());
        UUID teamB = createTeam("Beta " + shortTag(), "beta-" + shortTag(), multiLead.employeeId());
        UUID teamC = createTeam("Gamma " + shortTag(), "gamma-" + shortTag(), multiLead.employeeId());
        drainOutbox();

        ChatRoomEntity leadership = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow();
        // Appears exactly once in leadership chat
        long countForMultiLead = memberUserIds(leadership.getId()).stream()
            .filter(id -> id.equals(multiLead.userId()))
            .count();
        assertThat(countForMultiLead).isEqualTo(1L);

        // Reassign lead on Team A -> still leads B & C -> stays in leadership
        assignLead(teamA, backupLead.employeeId(), "ENGINEER");
        drainOutbox();
        assertThat(memberUserIds(leadership.getId())).contains(multiLead.userId(), backupLead.userId());

        // Rename Team B -> team chat room updates name & writes ROOM_RENAMED
        mockMvc.perform(patch("/api/v1/teams/{teamId}", teamB)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Beta Renamed " + shortTag()))))
            .andExpect(status().isOk());
        drainOutbox();
        ChatRoomEntity roomB = chatRoomRepository.findByTeamId(teamB).orElseThrow();
        assertThat(roomB.getName()).startsWith("Beta Renamed ");

        // Reassign lead on Team B -> still leads C -> stays in leadership
        assignLead(teamB, backupLead.employeeId(), "ENGINEER");
        drainOutbox();
        assertThat(memberUserIds(leadership.getId())).contains(multiLead.userId());

        // Archived-team lead rule: archive Team C (multiLead's ONLY remaining team)
        // Team C room becomes READ_ONLY (members keep read access), AND multiLead loses LEADERSHIP membership!
        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamC)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();

        ChatRoomEntity roomC = chatRoomRepository.findByTeamId(teamC).orElseThrow();
        assertThat(roomC.getStatus()).isEqualTo(ChatRoomStatus.READ_ONLY);
        assertThat(memberUserIds(roomC.getId())).contains(pmUserId, multiLead.userId());
        assertThat(memberUserIds(leadership.getId()))
            .contains(pmUserId, backupLead.userId())
            .doesNotContain(multiLead.userId());

        assertThat(messagesInRoom(leadership.getId()))
            .extracting(ChatMessageDocument::getSystemEventType)
            .contains("LEAD_CHANGED", "MEMBER_JOINED", "MEMBER_REMOVED");
        assertThat(messagesInRoom(roomC.getId()))
            .extracting(ChatMessageDocument::getSystemEventType)
            .contains("ROOM_ARCHIVED");
    }

    @Test
    @Order(4)
    void pmTransferSuspensionReactivationAndLeaveReconcileRooms() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth tempDev = createAndActivateEmployee("tempdev-" + shortTag() + "@promanage.test", "Temp Dev");
        EmployeeAuth nextPm = createAndActivateEmployee("nextpm-" + shortTag() + "@promanage.test", "Bob NextPm");
        UUID teamId = createTeam("Platform " + shortTag(), "platform-" + shortTag(), null);
        addTeamMember(teamId, tempDev.employeeId(), "ENGINEER");
        drainOutbox();

        ChatRoomEntity teamRoom = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        assertThat(memberUserIds(teamRoom.getId())).contains(pmUserId, tempDev.userId());

        // Suspend user -> removed from chat_members; Reactivate -> restored
        mockMvc.perform(post("/api/v1/users/{id}/suspend", tempDev.userId())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", "security review"))))
            .andExpect(status().isOk());
        drainOutbox();
        assertThat(memberUserIds(teamRoom.getId())).doesNotContain(tempDev.userId());

        mockMvc.perform(post("/api/v1/users/{id}/reactivate", tempDev.userId())
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();
        assertThat(memberUserIds(teamRoom.getId())).contains(tempDev.userId());

        // Employee leave -> removed from chat_members permanently
        mockMvc.perform(post("/api/v1/employees/{id}/leave", tempDev.employeeId())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", "resigned"))))
            .andExpect(status().isOk());
        drainOutbox();
        assertThat(memberUserIds(teamRoom.getId())).doesNotContain(tempDev.userId());

        // PM transfer -> old PM removed, new PM added to leadership + all teams, PM_TRANSFERRED message routed
        UUID oldPmId = pmUserId;
        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", nextPm.employeeId().toString()))))
            .andExpect(status().isOk());
        drainOutbox();

        ChatRoomEntity leadership = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow();
        assertThat(memberUserIds(leadership.getId())).contains(nextPm.userId()).doesNotContain(oldPmId);
        assertThat(memberUserIds(teamRoom.getId())).contains(nextPm.userId()).doesNotContain(oldPmId);
        assertThat(messagesInRoom(leadership.getId()))
            .extracting(ChatMessageDocument::getSystemEventType)
            .contains("PM_TRANSFERRED");
        assertThat(messagesInRoom(teamRoom.getId()))
            .extracting(ChatMessageDocument::getSystemEventType)
            .contains("PM_TRANSFERRED");

        // Update cached pmToken/pmUserId so later tests in this class keep using current PM cleanly
        pmToken = login(nextPm.email(), "EmployeePass123!");
        pmUserId = nextPm.userId();
    }

    @Test
    @Order(5)
    void concurrentReconcilersCreateNoDuplicateMembersAndSafetySweepRepairsDrift() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth eng = createAndActivateEmployee("conc-" + shortTag() + "@promanage.test", "Conc Eng");
        UUID teamId = createTeam("Concurrency " + shortTag(), "conc-" + shortTag(), eng.employeeId());
        drainOutbox();

        ChatRoomEntity teamRoom = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        ChatRoomEntity leadership = chatRoomRepository
            .findByProjectIdAndRoomType(projectId, ChatRoomType.LEADERSHIP)
            .orElseThrow();

        // Simulate missing drift in chat_members, then hammer reconciler with 4 concurrent threads behind a latch
        jdbcTemplate.update("DELETE FROM chat_members WHERE room_id = ? AND user_id = ?", teamRoom.getId(), eng.userId());
        jdbcTemplate.update("DELETE FROM chat_members WHERE room_id = ? AND user_id = ?", leadership.getId(), eng.userId());

        long teamJoinBefore = countMessagesWithBody(teamRoom.getId(), "Conc Eng joined the chat.");
        long leadJoinBefore = countMessagesWithBody(leadership.getId(), "Conc Eng joined the chat.");

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        UUID syntheticSourceEvent = UUID.randomUUID();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    reconcilerService.reconcileTeamRoom(teamId, syntheticSourceEvent);
                    reconcilerService.reconcileLeadershipRoom(projectId, syntheticSourceEvent);
                    return null;
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        drainOutbox();

        Integer exactTeamRowCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM chat_members WHERE room_id = ? AND user_id = ?",
            Integer.class,
            teamRoom.getId(),
            eng.userId()
        );
        assertThat(exactTeamRowCount).isEqualTo(1);
        assertThat(memberUserIds(leadership.getId())).contains(eng.userId());
        assertThat(countMessagesWithBody(teamRoom.getId(), "Conc Eng joined the chat.")).isEqualTo(teamJoinBefore + 1);
        assertThat(countMessagesWithBody(leadership.getId(), "Conc Eng joined the chat.")).isEqualTo(leadJoinBefore + 1);

        // Safety sweep test: remove member row directly, invoke reconcileAllProjects(), verify self-heal
        jdbcTemplate.update("DELETE FROM chat_members WHERE room_id = ? AND user_id = ?", teamRoom.getId(), eng.userId());
        reconcilerService.reconcileAllProjects();
        assertThat(memberUserIds(teamRoom.getId())).contains(eng.userId());
    }

    @Test
    @Order(6)
    void multiHandlerOutboxDispatchUsesHandlerConsumerGroupAndDeterministicSystemMessageIdempotency() throws Exception {
        ensureProjectBootstrapped();

        UUID teamId = createTeam("Dispatch " + shortTag(), "dispatch-" + shortTag(), null);
        UUID eventId = jdbcTemplate.queryForObject(
            """
            SELECT id FROM outbox_events
            WHERE event_type = 'TEAM_CREATED' AND aggregate_id = ?
            ORDER BY seq DESC LIMIT 1
            """,
            UUID.class,
            teamId.toString()
        );
        drainOutbox();

        List<String> groups = jdbcTemplate.queryForList(
            "SELECT consumer_group FROM processed_events WHERE event_id = ?",
            String.class,
            eventId
        );
        assertThat(groups).containsExactlyInAnyOrder(
            "Phase1DomainOutboxHandler",
            "ChatReconcilerOutboxHandler"
        );

        // Deterministic CHAT_SYSTEM_MESSAGE persistence idempotency
        ChatRoomEntity room = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        UUID deterministicId = UUID.randomUUID();
        ChatMessageDocument first = systemMessageService.persistSystemMessageIdempotently(
            deterministicId, room.getId(), "MEMBER_JOINED", "Idempotent system body"
        );
        ChatMessageDocument second = systemMessageService.persistSystemMessageIdempotently(
            deterministicId, room.getId(), "MEMBER_JOINED", "Idempotent system body"
        );
        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(second.getSeq()).isEqualTo(first.getSeq());
        assertThat(second.getSenderSnapshotName()).isEqualTo("System");
    }

    @Test
    @Order(7)
    void mongoIndexesVersionedLeastPrivilegeEnforcedAndReadinessIncludesMongo() throws Exception {
        ensureProjectBootstrapped();

        Document migrationDoc = mongoTemplate.findById(
            MongoIndexInitializer.MIGRATION_001,
            Document.class,
            "_mongo_migrations"
        );
        assertThat(migrationDoc).isNotNull();

        List<String> msgIndexes = mongoTemplate.indexOps("messages").getIndexInfo().stream()
            .map(IndexInfo::getName)
            .toList();
        assertThat(msgIndexes).contains(
            "idx_messages_room_seq",
            "uq_messages_message_id",
            "uq_messages_client_msg_id",
            "idx_messages_room_created_at"
        );

        List<String> cursorIndexes = mongoTemplate.indexOps("read_cursors").getIndexInfo().stream()
            .map(IndexInfo::getName)
            .toList();
        assertThat(cursorIndexes).contains(
            "uq_read_cursors_room_user",
            "idx_read_cursors_user_id"
        );

        // Least-privilege check: app user cannot perform admin/createUser operations
        try (MongoClient appClient = MongoClients.create(appMongoUri)) {
            assertThatThrownBy(() ->
                appClient.getDatabase("admin").runCommand(new Document("usersInfo", 1))
            ).isInstanceOfAny(MongoCommandException.class, MongoSecurityException.class);
        }

        // Readiness health includes db, redis, mongo UP
        mockMvc.perform(get("/actuator/health/readiness")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"))
            .andExpect(jsonPath("$.components.db.status").value("UP"))
            .andExpect(jsonPath("$.components.redis.status").value("UP"))
            .andExpect(jsonPath("$.components.mongo.status").value("UP"));
    }

    @Test
    @Order(8)
    void outOfOrderRemovedBeforeAddedConvergesToPostgresTruth() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth eng = createAndActivateEmployee("ooo-" + shortTag() + "@promanage.test", "OutOfOrder Eng");
        UUID teamId = createTeam("OutOfOrder " + shortTag(), "ooo-" + shortTag(), null);
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        drainOutbox();

        ChatRoomEntity room = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        jdbcTemplate.update("DELETE FROM chat_members WHERE room_id = ? AND user_id = ?", room.getId(), eng.userId());

        String payloadJson = objectMapper.writeValueAsString(
            Map.of("teamId", teamId.toString(), "employeeId", eng.employeeId().toString())
        );
        OutboxEventRecord removedEvent = new OutboxEventRecord(
            UUID.randomUUID(), projectId, "TEAM", teamId.toString(), teamId.toString(),
            OutboxEventType.TEAM_MEMBER_REMOVED, payloadJson, 1, 5, "ooo-1"
        );
        OutboxEventRecord addedEvent = new OutboxEventRecord(
            UUID.randomUUID(), projectId, "TEAM", teamId.toString(), teamId.toString(),
            OutboxEventType.TEAM_MEMBER_ADDED, payloadJson, 1, 5, "ooo-2"
        );

        // Process REMOVED before ADDED while Postgres membership is ACTIVE -> converges to present
        reconcilerOutboxHandler.handle(removedEvent);
        reconcilerOutboxHandler.handle(addedEvent);
        drainOutbox();

        assertThat(memberUserIds(room.getId())).contains(eng.userId());
        assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_members WHERE room_id = ? AND user_id = ?",
                Integer.class,
                room.getId(),
                eng.userId()
            )
        ).isEqualTo(1);
    }

    @Test
    @Order(9)
    void mongoOutageDuringSystemMessageRetriesAndLandsOnceAfterRecovery() throws Exception {
        ensureProjectBootstrapped();

        EmployeeAuth eng = createAndActivateEmployee("mfail-" + shortTag() + "@promanage.test", "MongoFail Eng");
        UUID teamId = createTeam("MongoFail " + shortTag(), "mfail-" + shortTag(), null);
        drainOutbox();

        ChatRoomEntity room = chatRoomRepository.findByTeamId(teamId).orElseThrow();
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");

        FailOnceSequenceConfig.FAIL_NEXT.set(1);
        try {
            outboxDispatcher.dispatchBatch();

            UUID sysEventId = jdbcTemplate.queryForObject(
                """
                SELECT id FROM outbox_events
                WHERE event_type = 'CHAT_SYSTEM_MESSAGE' AND aggregate_id = ?
                ORDER BY seq DESC LIMIT 1
                """,
                UUID.class,
                room.getId().toString()
            );

            // If dispatchBatch already attempted CHAT_SYSTEM_MESSAGE in the loop above, ensure it's FAILED; otherwise drive it once
            String statusBeforeRecovery = jdbcTemplate.queryForObject(
                "SELECT status FROM outbox_events WHERE id = ?",
                String.class,
                sysEventId
            );
            if ("PENDING".equals(statusBeforeRecovery)) {
                outboxDispatcher.dispatchBatch();
                statusBeforeRecovery = jdbcTemplate.queryForObject(
                    "SELECT status FROM outbox_events WHERE id = ?",
                    String.class,
                    sysEventId
                );
            }
            assertThat(statusBeforeRecovery).isEqualTo("FAILED");
            assertThat(countMessagesWithBody(room.getId(), "MongoFail Eng joined the chat.")).isZero();

            // Allow immediate retry after Mongo recovery
            jdbcTemplate.update(
                "UPDATE outbox_events SET next_attempt_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)),
                sysEventId
            );
            drainOutbox();

            assertThat(
                jdbcTemplate.queryForObject("SELECT status FROM outbox_events WHERE id = ?", String.class, sysEventId)
            ).isEqualTo("DONE");
            assertThat(countMessagesWithBody(room.getId(), "MongoFail Eng joined the chat.")).isEqualTo(1);
        } finally {
            FailOnceSequenceConfig.FAIL_NEXT.set(0);
        }
    }

    @Test
    @Order(10)
    void healthySafetySweepProducesZeroNewEventsOrMessages() throws Exception {
        ensureProjectBootstrapped();
        drainOutbox();

        Integer outboxBefore = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events", Integer.class);
        long mongoBefore = mongoTemplate.getCollection("messages").countDocuments();

        reconcilerService.reconcileAllProjects();

        Integer outboxAfter = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events", Integer.class);
        long mongoAfter = mongoTemplate.getCollection("messages").countDocuments();

        assertThat(outboxAfter).isEqualTo(outboxBefore);
        assertThat(mongoAfter).isEqualTo(mongoBefore);
    }

    private long countMessagesWithBody(UUID roomId, String body) {
        return mongoTemplate.count(
            Query.query(Criteria.where("roomId").is(roomId.toString()).and("body").is(body)),
            ChatMessageDocument.class
        );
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

    private List<UUID> memberUserIds(UUID roomId) {
        return chatMemberRepository.findAllByRoomId(roomId).stream()
            .map(ChatMemberEntity::getUserId)
            .toList();
    }

    private List<ChatMessageDocument> messagesInRoom(UUID roomId) {
        return mongoTemplate.find(
            Query.query(Criteria.where("roomId").is(roomId.toString()))
                .with(Sort.by(Sort.Direction.ASC, "seq")),
            ChatMessageDocument.class
        );
    }

    private void activateUser(String token, String password) throws Exception {
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", token,
                    "password", password
                ))))
            .andExpect(status().isOk());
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

    private EmployeeAuth createAndInviteWithoutActivating(String email, String fullName) throws Exception {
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
        return new EmployeeAuth(email, userId, employeeId);
    }

    private EmployeeAuth createAndActivateEmployee(String email, String fullName) throws Exception {
        EmployeeAuth invited = createAndInviteWithoutActivating(email, fullName);
        String token = emailSender.latestTokenFor(email).orElseThrow();
        activateUser(token, "EmployeePass123!");
        drainOutbox();
        return invited;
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

    private void assignLead(UUID teamId, UUID employeeId, String previousLeadRole) throws Exception {
        mockMvc.perform(put("/api/v1/teams/{teamId}/lead", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId.toString(),
                    "previousLeadRole", previousLeadRole
                ))))
            .andExpect(status().isOk());
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private record EmployeeAuth(String email, UUID userId, UUID employeeId) {}
}
