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
    void pmAndLeadCanManageTeamTasksAndWriteAuditAndOutbox() throws Exception {
        ensureBootstrapped();
        Actor lead = createAndActivateEmployee("tlead-" + shortTag() + "@promanage.test", "Team Lead");
        UUID teamId = createTeam("Lead Team " + shortTag(), "lead-team-" + shortTag());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/teams/{teamId}/lead", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", lead.employeeId().toString()))))
            .andExpect(status().isOk());

        MvcResult createRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + lead.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Lead Task",
                    "description", "SPEC task fields",
                    "priority", "HIGH",
                    "assigneeEmployeeId", lead.employeeId().toString(),
                    "githubPrUrl", "https://github.com/acme/repo/pull/42"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("TODO"))
            .andExpect(jsonPath("$.githubPrUrl").value("https://github.com/acme/repo/pull/42"))
            .andReturn();
        UUID taskId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        // PM can read and delete any team's task
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/tasks/{taskId}", taskId).header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isNoContent());

        Integer auditCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE target_type = 'TASK' AND target_id = ?",
            Integer.class,
            taskId.toString()
        );
        assertThat(auditCount).isGreaterThanOrEqualTo(2);

        Integer outboxCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'TASK' AND aggregate_id = ?",
            Integer.class,
            taskId.toString()
        );
        assertThat(outboxCount).isGreaterThanOrEqualTo(2);
    }

    @Test
    void seniorHasDelegatedCreateEditAndDeleteOnOwnTeam() throws Exception {
        ensureBootstrapped();
        Actor senior = createAndActivateEmployee("tsen-" + shortTag() + "@promanage.test", "Senior Eng");
        UUID teamId = createTeam("Senior Team " + shortTag(), "sen-team-" + shortTag());
        addTeamMember(teamId, senior.employeeId(), "SENIOR");

        MvcResult createRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Senior Task", "priority", "URGENT"))))
            .andExpect(status().isCreated())
            .andReturn();
        UUID taskId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "BACKLOG", "title", "Renamed by Senior"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("BACKLOG"));

        mockMvc.perform(delete("/api/v1/tasks/{taskId}", taskId).header("Authorization", "Bearer " + senior.token()))
            .andExpect(status().isNoContent());
    }

    @Test
    void engineerCanOnlyUpdateStatusOnOwnAssignedTasks() throws Exception {
        ensureBootstrapped();
        Actor eng = createAndActivateEmployee("teng-" + shortTag() + "@promanage.test", "Team Eng");
        Actor peer = createAndActivateEmployee("tpeer-" + shortTag() + "@promanage.test", "Team Peer");
        UUID teamId = createTeam("Eng Team " + shortTag(), "eng-team-" + shortTag());
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");
        addTeamMember(teamId, peer.employeeId(), "ENGINEER");

        // Engineer cannot create tasks -> 403
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Forbidden"))))
            .andExpect(status().isForbidden());

        UUID engTaskId = createTaskAsPm(teamId, "Eng Task", eng.employeeId());
        UUID peerTaskId = createTaskAsPm(teamId, "Peer Task", peer.employeeId());

        // Engineer can update status on own task
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", engTaskId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "IN_PROGRESS"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        // Engineer cannot edit title on own task, update peer's task, or delete -> 403
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", engTaskId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "New Title"))))
            .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", peerTaskId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "BLOCKED"))))
            .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/tasks/{taskId}", engTaskId)
                .header("Authorization", "Bearer " + eng.token()))
            .andExpect(status().isForbidden());
    }

    @Test
    void nonMemberReceives404AndInvalidAssigneeReturns400() throws Exception {
        ensureBootstrapped();
        Actor outsider = createAndActivateEmployee("tout-" + shortTag() + "@promanage.test", "Outsider");
        UUID teamA = createTeam("Team A " + shortTag(), "team-a-" + shortTag());
        UUID taskId = createTaskAsPm(teamA, "Secret Task", null);

        mockMvc.perform(get("/api/v1/teams/{teamId}/tasks", teamA).header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/tasks/{taskId}", taskId).header("Authorization", "Bearer " + outsider.token()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamA)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Bad Assignee",
                    "assigneeEmployeeId", outsider.employeeId().toString()
                ))))
            .andExpect(status().isBadRequest());
    }

    @Test
    void invalidSpecStatusTransitionAndStaleExpectedVersionReturn409() throws Exception {
        ensureBootstrapped();
        UUID teamId = createTeam("Trans Team " + shortTag(), "trans-team-" + shortTag());
        MvcResult createRes = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Transition Task"))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode created = objectMapper.readTree(createRes.getResponse().getContentAsString());
        UUID taskId = UUID.fromString(created.get("id").asText());
        long v0 = created.get("version").asLong();

        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "COMPLETED", "expectedVersion", v0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("COMPLETED"));

        // Stale expectedVersion -> 409
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Stale", "expectedVersion", v0))))
            .andExpect(status().isConflict());

        // Invalid COMPLETED -> TODO -> 409
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("status", "TODO"))))
            .andExpect(status().isConflict());
    }

    @Test
    void dueDateRoundTripsAndMalformedPayloadsAreRejected() throws Exception {
        ensureBootstrapped();
        UUID teamId = createTeam("Due Team " + shortTag(), "due-team-" + shortTag());

        // No due date -> null
        MvcResult noDue = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "No due date"))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.dueDate").doesNotExist())
            .andReturn();
        UUID noDueId = UUID.fromString(objectMapper.readTree(noDue.getResponse().getContentAsString()).get("id").asText());

        // End of local day in UTC round-trips exactly
        String endOfDayUtc = "2027-01-31T23:59:59.999Z";
        MvcResult withDue = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "With due date",
                    "dueDate", endOfDayUtc
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.dueDate").value(endOfDayUtc))
            .andReturn();
        UUID withDueId = UUID.fromString(objectMapper.readTree(withDue.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(get("/api/v1/tasks/{taskId}", withDueId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dueDate").value(endOfDayUtc));

        // PATCH sets and clears the due date; cleared stays null
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", noDueId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("dueDate", "2027-02-01T00:00:00Z"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dueDate").value("2027-02-01T00:00:00Z"));
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", noDueId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("clearDueDate", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dueDate").doesNotExist());

        // Malformed payloads -> 400, nothing persisted
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Bad date",
                    "dueDate", "not-a-date"
                ))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Impossible date",
                    "dueDate", "2027-13-45T00:00:00Z"
                ))))
            .andExpect(status().isBadRequest());
    }

    @Test
    void dashboardCountsOverdueAndUpcomingFromStoredDueDates() throws Exception {
        ensureBootstrapped();
        UUID teamId = createTeam("Metric Team " + shortTag(), "metric-team-" + shortTag());

        long overdueBefore = readSummaryLong("overdueTasks");
        long upcomingBefore = readSummaryLong("upcomingTasks");

        // Past due -> overdue, still accepted (SPEC sets no past-date restriction)
        createTaskWithDueDate(teamId, "Past due", "2020-01-01T00:00:00Z");
        // Two days ahead -> upcoming (dashboard window is seven days)
        createTaskWithDueDate(
            teamId,
            "Upcoming",
            java.time.Instant.now().plus(2, java.time.temporal.ChronoUnit.DAYS).toString()
        );

        assertThat(readSummaryLong("overdueTasks")).isEqualTo(overdueBefore + 1);
        assertThat(readSummaryLong("upcomingTasks")).isEqualTo(upcomingBefore + 1);
    }

    private void createTaskWithDueDate(UUID teamId, String title, String dueDate) throws Exception {
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", title,
                    "dueDate", dueDate
                ))))
            .andExpect(status().isCreated());
    }

    private long readSummaryLong(String field) throws Exception {
        MvcResult res = mockMvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get(field).asLong();
    }

    @Test
    void archivedTeamRejectsTaskMutationsWith409() throws Exception {
        ensureBootstrapped();
        UUID teamId = createTeam("Arch Team " + shortTag(), "arch-team-" + shortTag());
        UUID taskId = createTaskAsPm(teamId, "Pre-Archive", null);

        mockMvc.perform(post("/api/v1/teams/{teamId}/archive", teamId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("title", "Blocked"))))
            .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isConflict());
    }

    @Test
    void taskGithubIssueUrlValidationAndPersistence() throws Exception {
        ensureBootstrapped();
        String tag = shortTag();
        Actor senior = createAndActivateEmployee("issue-sen-" + tag + "@promanage.test", "Issue Senior");
        Actor eng = createAndActivateEmployee("issue-eng-" + tag + "@promanage.test", "Issue Eng");
        UUID teamId = createTeam("Issue Team " + tag, "issue-" + tag);
        addTeamMember(teamId, senior.employeeId(), "SENIOR");
        addTeamMember(teamId, eng.employeeId(), "ENGINEER");

        // Non-https GitHub URL is rejected
        mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Bad Issue URL",
                    "githubIssueUrl", "http://github.com/org/repo/issues/12"
                ))))
            .andExpect(status().isBadRequest());

        // Senior can create with valid https GitHub issue URL and issue number is parsed
        MvcResult created = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "title", "Linked Issue Task",
                    "assigneeEmployeeId", eng.employeeId().toString(),
                    "githubIssueUrl", "https://github.com/acme/promanage/issues/42",
                    "githubRepoId", 987654321L
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.githubIssueUrl").value("https://github.com/acme/promanage/issues/42"))
            .andExpect(jsonPath("$.githubIssueNumber").value(42))
            .andExpect(jsonPath("$.githubRepoId").value(987654321L))
            .andReturn();
        String taskId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();

        // Engineer cannot edit githubIssueUrl
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + eng.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubIssueUrl", "https://github.com/acme/promanage/issues/99"
                ))))
            .andExpect(status().isForbidden());

        // Senior can update and clear githubIssueUrl
        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "githubIssueUrl", "https://github.com/acme/promanage/issues/77"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.githubIssueNumber").value(77));

        mockMvc.perform(patch("/api/v1/tasks/{taskId}", taskId)
                .header("Authorization", "Bearer " + senior.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("clearGithubIssueUrl", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.githubIssueUrl").isEmpty())
            .andExpect(jsonPath("$.githubIssueNumber").isEmpty());
    }

    private UUID createTaskAsPm(UUID teamId, String title, UUID assigneeId) throws Exception {
        Map<String, Object> body = assigneeId == null
            ? Map.of("title", title)
            : Map.of("title", title, "assigneeEmployeeId", assigneeId.toString());
        MvcResult res = mockMvc.perform(post("/api/v1/teams/{teamId}/tasks", teamId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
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
