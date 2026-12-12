package com.promanage.user;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(IntegrationTestSupport.TestMailConfig.class)
class EmployeeLifecycleIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("emp");
    private static final String PM_EMAIL = "pm-emp@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String pmAccess;
    private boolean initialized;

    @BeforeEach
    void initWorkspace() throws Exception {
        if (initialized) {
            return;
        }
        drainOutbox();
        String pmToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmToken,
                    "password", "PmStrongPass123!",
                    "fullName", "Project Manager"
                ))))
            .andExpect(status().isOk());

        pmAccess = login(PM_EMAIL, "PmStrongPass123!").get("accessToken").asText();

        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Employee Test Project",
                    "slug", "emp-test-project"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
        initialized = true;
    }

    @Test
    void createUnlinkedEmployeeAndInviteSeparately() throws Exception {
        // 1) POST /employees creates UNINVITED without user account
        MvcResult createRes = mockMvc.perform(post("/api/v1/employees")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "uninvited@promanage.test",
                    "fullName", "Alice Uninvited",
                    "jobTitle", "QA Engineer",
                    "department", "Quality",
                    "githubUsername", "alice-qa"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("UNINVITED"))
            .andExpect(jsonPath("$.userId").isEmpty())
            .andExpect(jsonPath("$.department").value("Quality"))
            .andExpect(jsonPath("$.githubUsername").value("alice-qa"))
            .andReturn();
        String uninvitedId = objectMapper.readTree(createRes.getResponse().getContentAsString())
            .get("id").asText();

        // 2) POST /employees/{id}/invite links user and transitions to INVITED
        mockMvc.perform(post("/api/v1/employees/" + uninvitedId + "/invite")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.employeeId").value(uninvitedId))
            .andExpect(jsonPath("$.globalRole").value("EMPLOYEE"))
            .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION"));

        mockMvc.perform(get("/api/v1/employees/" + uninvitedId)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("INVITED"))
            .andExpect(jsonPath("$.userId").isNotEmpty());

        // Second invite returns 409
        mockMvc.perform(post("/api/v1/employees/" + uninvitedId + "/invite")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict());

        drainOutbox();
        assertThat(emailSender.latestTokenFor("uninvited@promanage.test")).isPresent();
    }

    @Test
    void usersInviteWrapperCreatesAndInvitesInOneCall() throws Exception {
        mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "wrapper@promanage.test",
                    "fullName", "Bob Wrapper",
                    "jobTitle", "Backend Engineer",
                    "department", "Platform",
                    "githubUsername", "bob-wrap"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.email").value("wrapper@promanage.test"))
            .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION"));

        drainOutbox();
        assertThat(emailSender.latestTokenFor("wrapper@promanage.test")).isPresent();
    }

    @Test
    void employeeDirectoryIsPmOnlyAndSupportsSelfReadOnly() throws Exception {
        String emp1Id = createAndActivateEmployee("dir1@promanage.test", "Dir One", "Engineering", "dir-one");
        String emp2Id = createAndActivateEmployee("dir2@promanage.test", "Dir Two", "Design", "dir-two");
        String emp1Access = login("dir1@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        // Non-PM cannot list /employees, create, patch, invite, or leave
        mockMvc.perform(get("/api/v1/employees")
                .header("Authorization", "Bearer " + emp1Access))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/employees")
                .header("Authorization", "Bearer " + emp1Access)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "rogue@promanage.test",
                    "fullName", "Rogue"
                ))))
            .andExpect(status().isForbidden());

        // Self-read allowed via /{id} and /me, other employee read forbidden
        mockMvc.perform(get("/api/v1/employees/" + emp1Id)
                .header("Authorization", "Bearer " + emp1Access))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("dir1@promanage.test"));
        mockMvc.perform(get("/api/v1/employees/me")
                .header("Authorization", "Bearer " + emp1Access))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(emp1Id));
        mockMvc.perform(get("/api/v1/employees/" + emp2Id)
                .header("Authorization", "Bearer " + emp1Access))
            .andExpect(status().isForbidden());

        // PM can list, filter by status, and search by query (including github/department)
        mockMvc.perform(get("/api/v1/employees?status=ACTIVE&q=dir-two")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(emp2Id));
    }

    @Test
    void patchEmployeeUpdatesFieldsSyncsUserAndRejectsDuplicateGithubOrLeftEmployee() throws Exception {
        String empId = createAndActivateEmployee("patch1@promanage.test", "Patch One", "Core", "patch-gh-1");
        createAndActivateEmployee("patch2@promanage.test", "Patch Two", "Core", "patch-gh-2");
        String empAccess = login("patch1@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        // Non-PM cannot PATCH
        mockMvc.perform(patch("/api/v1/employees/" + empId)
                .header("Authorization", "Bearer " + empAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("jobTitle", "Staff"))))
            .andExpect(status().isForbidden());

        // Duplicate githubUsername -> 409
        mockMvc.perform(patch("/api/v1/employees/" + empId)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("githubUsername", "PATCH-GH-2"))))
            .andExpect(status().isConflict());

        // PM PATCH succeeds and syncs fullName to users table
        mockMvc.perform(patch("/api/v1/employees/" + empId)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fullName", "Patch One Updated",
                    "jobTitle", "Staff Engineer",
                    "department", "Architecture",
                    "githubUsername", "patch-gh-1-new"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.fullName").value("Patch One Updated"))
            .andExpect(jsonPath("$.jobTitle").value("Staff Engineer"))
            .andExpect(jsonPath("$.department").value("Architecture"))
            .andExpect(jsonPath("$.githubUsername").value("patch-gh-1-new"));

        String syncedName = jdbcTemplate.queryForObject(
            "SELECT full_name FROM users WHERE email = 'patch1@promanage.test'",
            String.class
        );
        assertThat(syncedName).isEqualTo("Patch One Updated");

        // Leave -> PATCH rejected with 409
        mockMvc.perform(post("/api/v1/employees/" + empId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("LEFT"));

        mockMvc.perform(patch("/api/v1/employees/" + empId)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("jobTitle", "After Leave"))))
            .andExpect(status().isConflict());
    }

    @Test
    void leaveEmployeeRemovesTeamMembershipsSuspendsUserAndBlocksReactivation() throws Exception {
        String empId = createAndActivateEmployee("leave1@promanage.test", "Leaving Dev", "Eng", "leave-gh");
        JsonNode tokens = login("leave1@promanage.test", "EmpStrongPass123!");
        String empAccess = tokens.get("accessToken").asText();
        String empRefresh = tokens.get("refreshToken").asText();
        UUID userId = jdbcTemplate.queryForObject(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            UUID.fromString(empId)
        );

        // Add employee to Backend default team
        String backendTeamId = jdbcTemplate.queryForObject(
            "SELECT id::text FROM teams WHERE slug = 'backend'",
            String.class
        );
        mockMvc.perform(post("/api/v1/teams/" + backendTeamId + "/members")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", empId,
                    "role", "ENGINEER"
                ))))
            .andExpect(status().isCreated());

        // Mark employee as LEFT
        mockMvc.perform(post("/api/v1/employees/" + empId + "/leave")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", "Resigned"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("LEFT"));

        // Team membership & project membership removed, user suspended, tokens revoked
        Integer activeTeamRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM team_memberships WHERE employee_id = ? AND status = 'ACTIVE'",
            Integer.class,
            UUID.fromString(empId)
        );
        assertThat(activeTeamRows).isZero();

        String pmStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM project_memberships WHERE user_id = ?",
            String.class,
            userId
        );
        assertThat(pmStatus).isEqualTo("REMOVED");

        // Existing access token and refresh token rejected
        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", empRefresh))))
            .andExpect(status().isUnauthorized());

        // Cannot reactivate a user whose employee left -> 409
        mockMvc.perform(post("/api/v1/users/" + userId + "/reactivate")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict());

        // Outbox processes EMPLOYEE_LEFT & TEAM_MEMBER_REMOVED cleanly
        drainOutbox();
        Integer deadCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Integer.class
        );
        assertThat(deadCount).isZero();
    }

    @Test
    void leaveAndSuspendRequireLeadReassignmentFirstAndLeaveRejectsPm() throws Exception {
        String leadId = createAndActivateEmployee("lead-leave@promanage.test", "Lead Leaving", "Eng", "lead-leave-gh");
        String backupId = createAndActivateEmployee("backup-lead@promanage.test", "Backup Lead", "Eng", "backup-lead-gh");
        UUID leadUserId = jdbcTemplate.queryForObject(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            UUID.fromString(leadId)
        );
        UUID pmEmployeeId = jdbcTemplate.queryForObject(
            "SELECT e.id FROM employees e JOIN users u ON u.id = e.user_id WHERE u.email = ?",
            UUID.class,
            PM_EMAIL
        );

        String qaTeamId = jdbcTemplate.queryForObject("SELECT id::text FROM teams WHERE slug = 'qa'", String.class);
        mockMvc.perform(put("/api/v1/teams/" + qaTeamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", leadId))))
            .andExpect(status().isOk());

        // Leaving while active LEAD -> 409
        mockMvc.perform(post("/api/v1/employees/" + leadId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/lead-reassignment-required"));

        // Suspending while active LEAD -> 409
        mockMvc.perform(post("/api/v1/users/" + leadUserId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/lead-reassignment-required"));

        // PM leaving without transferring PM -> 409
        mockMvc.perform(post("/api/v1/employees/" + pmEmployeeId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/pm-transfer-required"));

        // Reassign lead to backup, then old lead can leave
        mockMvc.perform(put("/api/v1/teams/" + qaTeamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", backupId))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/employees/" + leadId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("LEFT"));
    }

    @Test
    void employeeLeadingThreeTeamsCannotSuspendOrLeaveUntilLastLeadershipIsReassigned() throws Exception {
        String multiLeadId = createAndActivateEmployee("lead3@promanage.test", "Lead Three", "Eng", "lead3-gh");
        String backupId = createAndActivateEmployee("backup3@promanage.test", "Backup Three", "Eng", "backup3-gh");
        UUID multiLeadUserId = jdbcTemplate.queryForObject(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            UUID.fromString(multiLeadId)
        );

        String t1 = createTeam("Lead3 Team One", "lead3-t1");
        String t2 = createTeam("Lead3 Team Two", "lead3-t2");
        String t3 = createTeam("Lead3 Team Three", "lead3-t3");

        for (String teamId : java.util.List.of(t1, t2, t3)) {
            mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                    .header("Authorization", "Bearer " + pmAccess)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("employeeId", multiLeadId))))
                .andExpect(status().isOk());
        }

        // Blocked while leading 3 teams
        assertSuspendAndLeaveBlocked(multiLeadUserId, multiLeadId);

        // Reassign team 1 -> still blocked (2 teams left)
        reassignLead(t1, backupId);
        assertSuspendAndLeaveBlocked(multiLeadUserId, multiLeadId);

        // Reassign team 2 -> still blocked (1 team left)
        reassignLead(t2, backupId);
        assertSuspendAndLeaveBlocked(multiLeadUserId, multiLeadId);

        // Reassign last (3rd) team -> now suspend, reactivate, and leave succeed
        reassignLead(t3, backupId);

        mockMvc.perform(post("/api/v1/users/" + multiLeadUserId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUSPENDED"));

        mockMvc.perform(post("/api/v1/users/" + multiLeadUserId + "/reactivate")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/employees/" + multiLeadId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("LEFT"));
    }

    private String createTeam(String name, String slug) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private void reassignLead(String teamId, String newLeadEmployeeId) throws Exception {
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", newLeadEmployeeId))))
            .andExpect(status().isOk());
    }

    private void assertSuspendAndLeaveBlocked(UUID userId, String employeeId) throws Exception {
        mockMvc.perform(post("/api/v1/users/" + userId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/lead-reassignment-required"));
        mockMvc.perform(post("/api/v1/employees/" + employeeId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/lead-reassignment-required"));
    }

    private String createAndActivateEmployee(String email, String fullName, String dept, String gh) throws Exception {
        MvcResult inviteRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "fullName", fullName,
                    "jobTitle", "Engineer",
                    "department", dept,
                    "githubUsername", gh
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String empId = objectMapper.readTree(inviteRes.getResponse().getContentAsString()).get("employeeId").asText();

        drainOutbox();
        String token = emailSender.latestTokenFor(email).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", token,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());
        drainOutbox();
        return empId;
    }

    private void drainOutbox() {
        for (int i = 0; i < 20; i++) {
            if (outboxDispatcher.dispatchBatch() == 0) {
                break;
            }
        }
    }

    private JsonNode login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "password", password
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }
}
