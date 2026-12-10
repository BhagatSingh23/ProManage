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
    void taskEventsGenerateIdempotentNotificationsAndRespectUserScoping() throws Exception {
        ensureBootstrapped();

        Actor assignee = createAndActivateEmployee("nass-" + shortTag() + "@promanage.test", "Notif Assignee");
        Actor peer = createAndActivateEmployee("npeer-" + shortTag() + "@promanage.test", "Notif Peer");

        MvcResult teamRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Notif Team " + shortTag(),
                    "slug", "notif-team-" + shortTag()
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        UUID teamId = UUID.fromString(objectMapper.readTree(teamRes.getResponse().getContentAsString()).get("id").asText());

        addMember(teamId, assignee.employeeId());
        addMember(teamId, peer.employeeId());
        drainOutbox();

        // PM creates task assigned to assignee -> TASK_ASSIGNED notification for assignee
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
            "SELECT outbox_event_id, user_id, project_id FROM notifications WHERE user_id = ? LIMIT 1",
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
        assertThat(countAfterDup).isEqualTo(1);

        // PM moves task to IN_PROGRESS -> TASK_STATUS_CHANGED notification for assignee
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "IN_PROGRESS"))))
            .andExpect(status().isOk());
        drainOutbox();

        // Assignee sees 2 unread notifications; peer sees 0
        mockMvc.perform(get("/api/v1/notifications/unread-count")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(2));

        mockMvc.perform(get("/api/v1/notifications/unread-count")
                .header("Authorization", "Bearer " + peer.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(0));

        MvcResult listRes = mockMvc.perform(get("/api/v1/notifications")
                .param("unreadOnly", "true")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(2))
            .andExpect(jsonPath("$.unreadCount").value(2))
            .andReturn();
        String firstNotifId = objectMapper.readTree(listRes.getResponse().getContentAsString())
            .get("items").get(0).get("id").asText();

        // Peer cannot mark assignee's notification read -> 404
        mockMvc.perform(put("/api/v1/notifications/{id}/read", firstNotifId)
                .header("Authorization", "Bearer " + peer.token()))
            .andExpect(status().isNotFound());

        // Assignee marks one read -> unreadCount becomes 1, then read-all -> 0
        mockMvc.perform(put("/api/v1/notifications/{id}/read", firstNotifId)
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.readAt").isNotEmpty());

        mockMvc.perform(put("/api/v1/notifications/read-all")
                .header("Authorization", "Bearer " + assignee.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.unreadCount").value(0));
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
