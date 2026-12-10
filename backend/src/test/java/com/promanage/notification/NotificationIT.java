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
