package com.promanage.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.chat.ChatRoomRepository;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
class NotificationIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("notifit");
    private static final String PM_EMAIL = "pm-notif@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Notif");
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
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private NotificationService notificationService;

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
                    "name", "Notif Project",
                    "slug", "notif-project"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
    }

    @Test
    void taskEventsGenerateIdempotentNotifications() throws Exception {
        ensureBootstrapped();

        Actor assignee = createAndActivateEmployee("ntask-" + shortTag() + "@promanage.test", "Notif Task Assignee");
        UUID teamId = createTeam("Notif Task Team " + shortTag(), "notif-task-team-" + shortTag());
        addMember(teamId, assignee.employeeId());
        drainOutbox();

        MvcResult taskRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Fix Redis TTL",
                    "priority", "HIGH",
                    "assigneeEmployeeId", assignee.employeeId().toString()
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        UUID taskId = UUID.fromString(objectMapper.readTree(taskRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();

        // Verify idempotency: calling createIdempotent again with the same outbox_event_id inserts 0 duplicates
        Map<String, Object> existingNotif = jdbcTemplate.queryForMap(
            "SELECT outbox_event_id, user_id, project_id FROM notifications WHERE user_id = ? AND kind = 'TASK_ASSIGNED' LIMIT 1",
            assignee.userId()
        );
        int countBeforeDup = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notifications WHERE user_id = ?",
            Integer.class,
            assignee.userId()
        );
        notificationService.createIdempotent(
            (UUID) existingNotif.get("outbox_event_id"),
            assignee.userId(),
            (UUID) existingNotif.get("project_id"),
            "TASK_ASSIGNED",
            "Duplicate attempt",
            "Should be ignored",
            "/tasks/" + taskId
        );
        Integer countAfterDup = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notifications WHERE user_id = ?",
            Integer.class,
            assignee.userId()
        );
        assertThat(countAfterDup).isEqualTo(countBeforeDup);

        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "IN_PROGRESS"))))
            .andExpect(status().isOk());
        drainOutbox();

        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='TASK_ASSIGNED')]").isNotEmpty())
            .andExpect(jsonPath("$.items[?(@.kind=='TASK_STATUS_CHANGED')]").isNotEmpty());
    }

    @Test
    void invitationMembershipLeadAndUnassignedGithubEventsGenerateNotifications() throws Exception {
        ensureBootstrapped();

        Actor member = createAndActivateEmployee("nmem-" + shortTag() + "@promanage.test", "Notif Member");
        UUID teamId = createTeam("Notif Mem Team " + shortTag(), "notif-mem-team-" + shortTag());
        addMember(teamId, member.employeeId());
        mockMvc.perform(put("/api/v1/teams/{teamId}/lead", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", member.employeeId().toString(),
                    "previousLeadRole", "SENIOR"
                ))))
            .andExpect(status().isOk());
        drainOutbox();

        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='INVITATION')]").isNotEmpty())
            .andExpect(jsonPath("$.items[?(@.kind=='TEAM_MEMBERSHIP')]").isNotEmpty())
            .andExpect(jsonPath("$.items[?(@.kind=='LEAD_ASSIGNED')]").isNotEmpty());

        // Unassigned GitHub repo event notifies PM when notifyUnassignedRepoEvents=true
        String connSecret = "unassigned-secret-1234";
        MvcResult connRes = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "NotifConn-" + shortTag(),
                    "notifyUnassignedRepoEvents", true
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode connJson = objectMapper.readTree(connRes.getResponse().getContentAsString());
        String connId = connJson.get("connection").get("id").asText();
        String secret = connJson.get("secret").asText();

        String payload = """
            {
              "ref": "refs/heads/main",
              "repository": {"id": 998877, "full_name": "acme/unmapped-notif-repo"},
              "sender": {"login": "octocat"},
              "commits": [{"id": "abc1234", "message": "init"}]
            }
            """;
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] sig = mac.doFinal(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : sig) {
            hex.append(String.format("%02x", b));
        }

        mockMvc.perform(post("/api/v1/github/webhooks/{connectionId}", connId)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "push")
                .header("X-GitHub-Delivery", "deliv-" + shortTag())
                .header("X-Hub-Signature-256", hex.toString())
                .content(payload))
            .andExpect(status().isAccepted());
        drainOutbox();

        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='GITHUB_UNASSIGNED_EVENT')]").isNotEmpty());
    }

    @Test
    void crossUserNotificationIsolationPreventsReadingOrMarkingOthersNotifications() throws Exception {
        ensureBootstrapped();

        Actor assignee = createAndActivateEmployee("niso-a-" + shortTag() + "@promanage.test", "Iso Assignee");
        Actor peer = createAndActivateEmployee("niso-p-" + shortTag() + "@promanage.test", "Iso Peer");
        UUID teamId = createTeam("Iso Team " + shortTag(), "iso-team-" + shortTag());
        addMember(teamId, assignee.employeeId());
        addMember(teamId, peer.employeeId());
        drainOutbox();

        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Isolated Task",
                    "priority", "MEDIUM",
                    "assigneeEmployeeId", assignee.employeeId().toString()
                ))))
            .andExpect(status().isCreated());
        drainOutbox();

        MvcResult listRes = mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode items = objectMapper.readTree(listRes.getResponse().getContentAsString()).get("items");
        String taskNotifId = null;
        for (JsonNode n : items) {
            if ("TASK_ASSIGNED".equals(n.get("kind").asText())) {
                taskNotifId = n.get("id").asText();
                break;
            }
        }
        assertThat(taskNotifId).isNotBlank();

        // Peer cannot see assignee's TASK_ASSIGNED notification in their list or mark it read (404)
        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + peer.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='TASK_ASSIGNED')]").isEmpty());

        mockMvc.perform(put("/api/v1/notifications/{id}/read", taskNotifId)
                .header("Authorization", "Bearer " + peer.token()))
            .andExpect(status().isNotFound());
    }

    @Test
    void markReadAndMarkAllReadUpdateUnreadCount() throws Exception {
        ensureBootstrapped();

        Actor assignee = createAndActivateEmployee("nread-" + shortTag() + "@promanage.test", "Notif Reader");
        UUID teamId = createTeam("Read Team " + shortTag(), "read-team-" + shortTag());
        addMember(teamId, assignee.employeeId());
        drainOutbox();

        MvcResult taskRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Read Test Task",
                    "priority", "LOW",
                    "assigneeEmployeeId", assignee.employeeId().toString()
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        UUID taskId = UUID.fromString(objectMapper.readTree(taskRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();

        MvcResult listRes = mockMvc.perform(get("/api/v1/notifications")
                .param("unreadOnly", "true")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode items = objectMapper.readTree(listRes.getResponse().getContentAsString()).get("items");
        assertThat(items.size()).isGreaterThanOrEqualTo(2);
        String firstNotifId = items.get(0).get("id").asText();
        int beforeCount = objectMapper.readTree(listRes.getResponse().getContentAsString()).get("unreadCount").asInt();

        mockMvc.perform(put("/api/v1/notifications/{id}/read", firstNotifId)
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.readAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/notifications/unread-count")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(beforeCount - 1));

        mockMvc.perform(put("/api/v1/notifications/read-all")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(0));
    }

    @Test
    void chatMessageNotificationsAreBatchedExcludeSenderAndAreIdempotent() throws Exception {
        ensureBootstrapped();

        Actor sender = createAndActivateEmployee("nchat-s-" + shortTag() + "@promanage.test", "Chat Sender");
        Actor recipient = createAndActivateEmployee("nchat-r-" + shortTag() + "@promanage.test", "Chat Recipient");
        UUID teamId = createTeam("ChatNotif " + shortTag(), "chatnotif-" + shortTag());
        addMember(teamId, sender.employeeId());
        addMember(teamId, recipient.employeeId());
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // Mark all existing notifications read for clean count
        mockMvc.perform(put("/api/v1/notifications/read-all").header("Authorization", "Bearer " + sender.token()))
            .andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/notifications/read-all").header("Authorization", "Bearer " + recipient.token()))
            .andExpect(status().isOk());

        // Sender posts two messages
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + sender.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "First ping"))))
            .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + sender.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "Second ping"))))
            .andExpect(status().isCreated());
        drainOutbox();

        // Sender never receives CHAT_MESSAGE notification
        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + sender.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='CHAT_MESSAGE')]").isEmpty());

        // Recipient receives exactly 1 batched CHAT_MESSAGE notification with latest preview
        MvcResult recRes = mockMvc.perform(get("/api/v1/notifications")
                .param("unreadOnly", "true")
                .header("Authorization", "Bearer " + recipient.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='CHAT_MESSAGE')]").isNotEmpty())
            .andReturn();
        JsonNode recItems = objectMapper.readTree(recRes.getResponse().getContentAsString()).get("items");
        int chatNotifCount = 0;
        String latestBody = null;
        for (JsonNode item : recItems) {
            if ("CHAT_MESSAGE".equals(item.get("kind").asText())) {
                chatNotifCount++;
                latestBody = item.get("body").asText();
            }
        }
        assertThat(chatNotifCount).isEqualTo(1);
        assertThat(latestBody).contains("Second ping");

        // Idempotency: re-calling upsertBatchedChatNotification with same outboxEventId is a no-op
        UUID projectId = jdbcTemplate.queryForObject("SELECT id FROM projects LIMIT 1", UUID.class);
        UUID fixedEventId = UUID.randomUUID();
        UUID recipientUserId = jdbcTemplate.queryForObject(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            recipient.employeeId()
        );
        assertThat(notificationService.upsertBatchedChatNotification(
            fixedEventId, recipientUserId, projectId, roomId, "Room", "Chat Sender", "Third"
        )).isTrue();
        assertThat(notificationService.upsertBatchedChatNotification(
            fixedEventId, recipientUserId, projectId, roomId, "Room", "Chat Sender", "Third"
        )).isFalse();
    }

    @Test
    void githubActivityNotificationsTargetActiveTeamMembersOnlyAndSkipArchivedTeams() throws Exception {
        ensureBootstrapped();

        Actor activeMember = createAndActivateEmployee("ngh-a-" + shortTag() + "@promanage.test", "GH Active");
        Actor archivedMember = createAndActivateEmployee("ngh-r-" + shortTag() + "@promanage.test", "GH Archived");
        Actor outsider = createAndActivateEmployee("ngh-o-" + shortTag() + "@promanage.test", "GH Outsider");

        UUID activeTeam = createTeam("GHActive " + shortTag(), "gha-" + shortTag());
        UUID archivedTeam = createTeam("GHArch " + shortTag(), "ghr-" + shortTag());
        addMember(activeTeam, activeMember.employeeId());
        addMember(archivedTeam, archivedMember.employeeId());
        drainOutbox();

        // Archive archivedTeam
        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", archivedTeam)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        drainOutbox();

        // Create GitHub connection, repo, and map to both teams
        MvcResult connRes = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "NotifActConn-" + shortTag(),
                    "notifyUnassignedRepoEvents", false
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode connJson = objectMapper.readTree(connRes.getResponse().getContentAsString());
        String connId = connJson.get("connection").get("id").asText();
        String secret = connJson.get("secret").asText();

        long ghRepoId = 77889911L;
        String repoFullName = "acme/notif-act-" + shortTag();
        MvcResult repoRes = mockMvc.perform(post("/api/v1/github/connections/{id}/repositories", connId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubRepoId", ghRepoId,
                    "fullName", repoFullName
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String repoId = objectMapper.readTree(repoRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(put("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repoId, activeTeam)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("eventTypes", java.util.List.of("push")))))
            .andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/github/repositories/{repoId}/mappings/{teamId}", repoId, archivedTeam)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("eventTypes", java.util.List.of("push")))))
            .andExpect(status().isOk());

        String payload = """
            {
              "ref": "refs/heads/main",
              "repository": {"id": %d, "full_name": "%s"},
              "sender": {"login": "octocat"},
              "commits": [{"id": "abc1234", "message": "ship it"}]
            }
            """.formatted(ghRepoId, repoFullName);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] sig = mac.doFinal(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : sig) {
            hex.append(String.format("%02x", b));
        }

        mockMvc.perform(post("/api/v1/github/webhooks/{connectionId}", connId)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "push")
                .header("X-GitHub-Delivery", "deliv-act-" + shortTag())
                .header("X-Hub-Signature-256", hex.toString())
                .content(payload))
            .andExpect(status().isAccepted());
        drainOutbox();

        // Active team member gets GITHUB_ACTIVITY
        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + activeMember.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='GITHUB_ACTIVITY')]").isNotEmpty());

        // Archived team member and outsider get NO GITHUB_ACTIVITY
        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + archivedMember.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='GITHUB_ACTIVITY')]").isEmpty());

        mockMvc.perform(get("/api/v1/notifications")
                .header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.kind=='GITHUB_ACTIVITY')]").isEmpty());
    }

    private UUID createTeam(String name, String slug) throws Exception {
        MvcResult teamRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", name,
                    "slug", slug
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(teamRes.getResponse().getContentAsString()).get("id").asText());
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
        return new Actor(login(email, "EmployeePass123!"), userId, employeeId);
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

    private void addMember(UUID teamId, UUID employeeId) throws Exception {
        mockMvc.perform(post("/api/v1/teams/{teamId}/members", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId.toString(),
                    "role", "ENGINEER"
                ))))
            .andExpect(status().isCreated());
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 6);
    }

    private record Actor(String token, UUID userId, UUID employeeId) {}
}
