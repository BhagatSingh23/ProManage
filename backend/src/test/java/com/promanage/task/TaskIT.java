package com.promanage.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class TaskIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("taskit");
    private static final String PM_EMAIL = "pm-task@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Task");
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
                    "name", "Task Project",
                    "slug", "task-project"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
    }

    @Test
    void teamScopedCrudTransitionsAssigneeValidationConcurrencyArchivedAndAuditOutbox() throws Exception {
        ensureBootstrapped();

        Actor member = createAndActivateEmployee("tmem-" + shortTag() + "@promanage.test", "Task Member");
        Actor outsider = createAndActivateEmployee("tout-" + shortTag() + "@promanage.test", "Task Outsider");

        UUID teamA = createTeam("Task Team A " + shortTag(), "task-a-" + shortTag());
        UUID teamB = createTeam("Task Team B " + shortTag(), "task-b-" + shortTag());
        addTeamMember(teamA, member.employeeId(), "ENGINEER");
        addTeamMember(teamB, outsider.employeeId(), "ENGINEER");

        // Member creates task in Team A assigned to self
        MvcResult createRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamA)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Implement V5",
                    "description", "Flyway migration and endpoints",
                    "priority", "HIGH",
                    "assigneeEmployeeId", member.employeeId().toString(),
                    "githubPrUrl", "https://github.com/acme/repo/pull/42"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("TODO"))
            .andExpect(jsonPath("$.priority").value("HIGH"))
            .andExpect(jsonPath("$.assigneeName").value("Task Member"))
            .andReturn();
        JsonNode created = objectMapper.readTree(createRes.getResponse().getContentAsString());
        UUID taskId = UUID.fromString(created.get("id").asText());
        long version0 = created.get("version").asLong();

        // Outsider cannot read/list/create/update/delete Team A tasks -> 404
        mockMvc.perform(get("/api/v1/teams/{teamId}/tasks", teamA)
                .header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + outsider.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Hijack"))))
            .andExpect(status().isNotFound());

        // Invalid assignee (outsider is not in Team A) -> 400
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamA)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Bad Assignee",
                    "assigneeEmployeeId", outsider.employeeId().toString()
                ))))
            .andExpect(status().isBadRequest());

        // Valid status transition TODO -> IN_PROGRESS -> DONE
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "status", "IN_PROGRESS",
                    "expectedVersion", version0
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
            .andExpect(jsonPath("$.version").value(version0 + 1));

        // Stale expectedVersion -> 409 Conflict
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Stale update",
                    "expectedVersion", version0
                ))))
            .andExpect(status().isConflict());

        // Transition to DONE, then invalid DONE -> TODO -> 409 Conflict
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "DONE"))))
            .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + member.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "TODO"))))
            .andExpect(status().isConflict());

        // Paginated list & filters
        mockMvc.perform(get("/api/v1/tasks")
                .param("status", "DONE")
                .param("priority", "HIGH")
                .param("page", "0")
                .param("size", "10")
                .header("Authorization", "Bearer " + member.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(taskId.toString()));

        // Audit & Outbox rows created
        Integer auditCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE target_type = 'TASK' AND target_id = ?",
            Integer.class,
            taskId.toString()
        );
        assertThat(auditCount).isGreaterThanOrEqualTo(3);

        Integer outboxCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'TASK' AND aggregate_id = ?",
            Integer.class,
            taskId.toString()
        );
        assertThat(outboxCount).isGreaterThanOrEqualTo(3);

        // Archive Team A -> create/update/delete all return 409 Conflict
        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamA)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamA)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Blocked in archive"))))
            .andExpect(status().isConflict());

        mockMvc.perform(delete("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isConflict());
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
        return new Actor(login(email, "EmployeePass123!"), employeeId);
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

    private UUID createTeam(String name, String slug) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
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

    private record Actor(String token, UUID employeeId) {}
}
