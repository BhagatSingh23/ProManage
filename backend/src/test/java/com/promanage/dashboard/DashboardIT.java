package com.promanage.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DashboardIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("dashboardit");
    private static final String PM_EMAIL = "pm-dash@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Dash");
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

    @Test
    void unauthenticatedCallerReceives401() throws Exception {
        mockMvc.perform(get("/api/v1/dashboard/summary"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @Order(1)
    void pmSeesEmptyStateAndTeamScopedAggregatesWithDlqAndDistinctMembers() throws Exception {
        String pmToken = activatePmOnly();

        // Empty state before project/teams exist
        mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scope").value("PM"))
            .andExpect(jsonPath("$.totalTeams").value(0))
            .andExpect(jsonPath("$.totalTasks").value(0))
            .andExpect(jsonPath("$.dlqCount").value(0));

        // Create project (auto-seeds 5 default teams) + 2 custom teams and one shared engineer
        ensureProjectCreated(pmToken);
        String teamAId = createTeam(pmToken, "Dash Alpha", "dash-alpha");
        String teamBId = createTeam(pmToken, "Dash Beta", "dash-beta");
        UserFixture sharedEng = inviteAndActivate(pmToken, "shared-dash@promanage.test", "Shared Eng", "Engineer");

        addMember(pmToken, teamAId, sharedEng.employeeId(), "ENGINEER");
        addMember(pmToken, teamBId, sharedEng.employeeId(), "ENGINEER");

        Instant now = Instant.now();
        // Team A: 1 overdue TODO (assigned), 1 upcoming IN_PROGRESS (unassigned), 1 COMPLETED (past due - not overdue!)
        createTask(pmToken, teamAId, "Overdue A", "HIGH", sharedEng.employeeId(), now.minus(2, ChronoUnit.DAYS));
        String t2 = createTask(pmToken, teamAId, "Upcoming Unassigned A", "MEDIUM", null, now.plus(3, ChronoUnit.DAYS));
        String t3 = createTask(pmToken, teamAId, "Done A", "LOW", sharedEng.employeeId(), now.minus(5, ChronoUnit.DAYS));
        jdbcTemplate.update("UPDATE tasks SET status = 'IN_PROGRESS' WHERE id = ?", UUID.fromString(t2));
        jdbcTemplate.update("UPDATE tasks SET status = 'COMPLETED' WHERE id = ?", UUID.fromString(t3));

        // Team B: 1 BACKLOG (unassigned, far future dueDate - not upcoming, not overdue)
        String t4 = createTask(pmToken, teamBId, "Backlog B", "LOW", null, now.plus(20, ChronoUnit.DAYS));
        jdbcTemplate.update("UPDATE tasks SET status = 'BACKLOG' WHERE id = ?", UUID.fromString(t4));

        // Seed 1 DEAD outbox row for PM DLQ visibility
        UUID projectId = jdbcTemplate.queryForObject("SELECT id FROM projects LIMIT 1", UUID.class);
        UUID aggId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO outbox_events (id, project_id, event_type, aggregate_type, aggregate_id, partition_key, payload, status, attempts)
            VALUES (?, ?, 'TASK_CREATED', 'TASK', ?, ?, '{}'::jsonb, 'DEAD', 5)
            """,
            UUID.randomUUID(),
            projectId,
            aggId.toString(),
            aggId.toString()
        );

        MvcResult res = mockMvc.perform(get("/api/v1/dashboard/summary")
                .param("activityLimit", "2")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scope").value("PM"))
            .andExpect(jsonPath("$.totalTeams").value(7)) // 5 seeded + 2 created
            .andExpect(jsonPath("$.activeTeams").value(7))
            .andExpect(jsonPath("$.totalDistinctMembers").value(2)) // PM + sharedEng (counted once across 2 teams!)
            .andExpect(jsonPath("$.totalTasks").value(4))
            .andExpect(jsonPath("$.activeTasks").value(3))
            .andExpect(jsonPath("$.completedTasks").value(1))
            .andExpect(jsonPath("$.overdueTasks").value(1))
            .andExpect(jsonPath("$.upcomingTasks").value(1))
            .andExpect(jsonPath("$.unassignedTasks").value(2))
            .andExpect(jsonPath("$.taskCountsByStatus.BACKLOG").value(1))
            .andExpect(jsonPath("$.taskCountsByStatus.TODO").value(1))
            .andExpect(jsonPath("$.taskCountsByStatus.IN_PROGRESS").value(1))
            .andExpect(jsonPath("$.taskCountsByStatus.COMPLETED").value(1))
            .andExpect(jsonPath("$.dlqCount").value(1))
            .andReturn();

        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        assertThat(json.get("recentNotifications").size()).isLessThanOrEqualTo(2);
    }

    @Test
    void leadSeesOnlyLedTeamsAndEngineerOrSeniorReceive403() throws Exception {
        String pmToken = ensurePmAndProject();

        String team1 = createTeam(pmToken, "Lead One", "lead-one-" + UUID.randomUUID().toString().substring(0, 6));
        String team2 = createTeam(pmToken, "Lead Two", "lead-two-" + UUID.randomUUID().toString().substring(0, 6));
        String otherTeam = createTeam(pmToken, "Other Three", "other-three-" + UUID.randomUUID().toString().substring(0, 6));

        UserFixture multiLead = inviteAndActivate(pmToken, "multilead-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test", "Multi Lead", "Tech Lead");
        UserFixture senior = inviteAndActivate(pmToken, "senior-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test", "Senior Dev", "Senior Engineer");
        UserFixture engineer = inviteAndActivate(pmToken, "eng-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test", "Plain Eng", "Engineer");

        assignLead(pmToken, team1, multiLead.employeeId());
        assignLead(pmToken, team2, multiLead.employeeId());
        addMember(pmToken, team1, senior.employeeId(), "SENIOR");
        addMember(pmToken, otherTeam, engineer.employeeId(), "ENGINEER");

        createTask(pmToken, team1, "Lead1 Task", "MEDIUM", multiLead.employeeId(), null);
        createTask(pmToken, team2, "Lead2 Task", "HIGH", null, null);
        createTask(pmToken, otherTeam, "Secret Other Task", "URGENT", engineer.employeeId(), null);

        // Multi-team lead sees ONLY team1 and team2, no dlqCount, and distinct member count
        mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + multiLead.token()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scope").value("TEAM_LEAD"))
            .andExpect(jsonPath("$.totalTeams").value(2))
            .andExpect(jsonPath("$.totalTasks").value(2))
            .andExpect(jsonPath("$.dlqCount").doesNotExist())
            .andExpect(jsonPath("$.teams[0].name").value("Lead One"))
            .andExpect(jsonPath("$.teams[1].name").value("Lead Two"));

        // Non-lead SENIOR -> 403
        mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + senior.token()))
            .andExpect(status().isForbidden());

        // ENGINEER -> 403
        mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + engineer.token()))
            .andExpect(status().isForbidden());
    }

    @Test
    void archivedTeamsAndSuspendedMembersAreHandledCorrectly() throws Exception {
        String pmToken = ensurePmAndProject();

        String activeTeam = createTeam(pmToken, "Active Team", "active-" + UUID.randomUUID().toString().substring(0, 6));
        String archivedTeam = createTeam(pmToken, "Archived Team", "archived-" + UUID.randomUUID().toString().substring(0, 6));

        UserFixture member = inviteAndActivate(pmToken, "susp-mem-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test", "Susp Member", "Engineer");
        addMember(pmToken, activeTeam, member.employeeId(), "ENGINEER");
        createTask(pmToken, archivedTeam, "Archived Task", "LOW", null, null);

        // Archive archivedTeam and suspend non-lead member
        mockMvc.perform(post("/api/v1/teams/{id}/archive", archivedTeam)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/users/{id}/suspend", member.userId())
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"audit\"}"))
            .andExpect(status().isOk());

        // Default excludes archived team
        MvcResult defaultRes = mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode defaultJson = objectMapper.readTree(defaultRes.getResponse().getContentAsString());
        assertThat(defaultJson.get("teams").toString()).doesNotContain("Archived Team");
        assertThat(defaultJson.get("suspendedMembers").asInt()).isGreaterThanOrEqualTo(1);

        // includeArchived=true includes archivedTeam
        MvcResult incRes = mockMvc.perform(get("/api/v1/dashboard/summary")
                .param("includeArchived", "true")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode incJson = objectMapper.readTree(incRes.getResponse().getContentAsString());
        assertThat(incJson.get("archivedTeams").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(incJson.get("teams").toString()).contains("Archived Team");
    }

    private String ensurePmAndProject() throws Exception {
        String pmToken = activatePmOnly();
        ensureProjectCreated(pmToken);
        return pmToken;
    }

    private String activatePmOnly() throws Exception {
        Integer usersCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM users WHERE email = ? AND status = 'ACTIVE'",
            Integer.class,
            PM_EMAIL
        );
        if (usersCount == null || usersCount == 0) {
            drainOutbox();
            String token = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
            mockMvc.perform(post("/api/v1/auth/activate")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("token", token, "password", "PmDashPass123!"))))
                .andExpect(status().isOk());
        }
        return login(PM_EMAIL, "PmDashPass123!");
    }

    private void ensureProjectCreated(String pmToken) throws Exception {
        Integer projCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM projects", Integer.class);
        if (projCount == null || projCount == 0) {
            mockMvc.perform(post("/api/v1/projects")
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("name", "Dash Project", "slug", "dash-proj"))))
                .andExpect(status().isCreated());
        }
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private UserFixture inviteAndActivate(String pmToken, String email, String name, String title) throws Exception {
        MvcResult inv = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "fullName", name, "jobTitle", title))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode invJson = objectMapper.readTree(inv.getResponse().getContentAsString());
        String empId = invJson.get("employeeId").asText();
        String userId = invJson.get("userId").asText();

        drainOutbox();
        String tok = emailSender.latestTokenFor(email).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", tok, "password", "UserDashPass123!"))))
            .andExpect(status().isOk());
        drainOutbox();
        return new UserFixture(empId, userId, login(email, "UserDashPass123!"));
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

    private String createTeam(String pmToken, String name, String slug) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private void addMember(String pmToken, String teamId, String employeeId, String role) throws Exception {
        mockMvc.perform(post("/api/v1/teams/{id}/members", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", employeeId, "role", role))))
            .andExpect(status().isCreated());
    }

    private void assignLead(String pmToken, String teamId, String employeeId) throws Exception {
        mockMvc.perform(put("/api/v1/teams/{id}/lead", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", employeeId, "previousLeadRole", "SENIOR"))))
            .andExpect(status().isOk());
    }

    private String createTask(
        String pmToken,
        String teamId,
        String title,
        String priority,
        String assigneeEmployeeId,
        Instant dueDate
    ) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("title", title);
        body.put("priority", priority);
        if (assigneeEmployeeId != null) {
            body.put("assigneeEmployeeId", assigneeEmployeeId);
        }
        if (dueDate != null) {
            body.put("dueDate", dueDate.toString());
        }
        MvcResult res = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private record UserFixture(String employeeId, String userId, String token) {}
}
