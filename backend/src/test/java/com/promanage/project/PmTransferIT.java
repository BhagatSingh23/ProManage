package com.promanage.project;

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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Import(IntegrationTestSupport.TestMailConfig.class)
class PmTransferIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("pmxfer");
    private static final String PM_EMAIL = "pm-xfer@promanage.test";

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
    private UUID projectId;
    private UUID oldPmEmployeeId;
    private boolean initialized;

    @BeforeEach
    void initWorkspace() throws Exception {
        if (initialized) {
            return;
        }
        outboxDispatcher.dispatchBatch();
        String pmToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmToken,
                    "password", "PmStrongPass123!",
                    "fullName", "Original PM"
                ))))
            .andExpect(status().isOk());

        pmAccess = login(PM_EMAIL, "PmStrongPass123!").get("accessToken").asText();

        MvcResult projRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "PM Transfer Workspace",
                    "slug", "pm-xfer-workspace"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        oldPmEmployeeId = jdbcTemplate.queryForObject(
            "SELECT e.id FROM employees e JOIN users u ON u.id = e.user_id WHERE u.email = ?",
            UUID.class,
            PM_EMAIL
        );
        outboxDispatcher.dispatchBatch();
        initialized = true;
    }

    @Test
    @Order(1)
    void pmTransferRejectsNonActiveAndLeadTargetsWith409() throws Exception {
        // 1) Self (current PM) -> 409
        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", oldPmEmployeeId.toString()))))
            .andExpect(status().isConflict());

        // 2) UNINVITED employee -> 409
        MvcResult uninvitedRes = mockMvc.perform(post("/api/v1/employees")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "uninv-xfer@promanage.test",
                    "fullName", "Uninvited Target"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String uninvitedId = objectMapper.readTree(uninvitedRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", uninvitedId))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/target-user-not-active"));

        // 3) INVITED (PENDING_ACTIVATION) employee -> 409
        MvcResult invitedRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "inv-xfer@promanage.test",
                    "fullName", "Invited Target"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String invitedId = objectMapper.readTree(invitedRes.getResponse().getContentAsString()).get("employeeId").asText();

        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", invitedId))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/target-user-not-active"));

        // 4) SUSPENDED employee -> 409
        String suspendedEmpId = createAndActivateEmployee("susp-xfer@promanage.test", "Suspended Target");
        UUID suspendedUserId = jdbcTemplate.queryForObject(
            "SELECT user_id FROM employees WHERE id = ?",
            UUID.class,
            UUID.fromString(suspendedEmpId)
        );
        mockMvc.perform(post("/api/v1/users/" + suspendedUserId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", suspendedEmpId))))
            .andExpect(status().isConflict());

        // 5) LEFT employee -> 409
        String leftEmpId = createAndActivateEmployee("left-xfer@promanage.test", "Left Target");
        mockMvc.perform(post("/api/v1/employees/" + leftEmpId + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", leftEmpId))))
            .andExpect(status().isConflict());

        // 6) Active team LEAD -> 409
        String leadEmpId = createAndActivateEmployee("lead-xfer@promanage.test", "Lead Target");
        String backendTeamId = jdbcTemplate.queryForObject(
            "SELECT id::text FROM teams WHERE project_id = ? AND slug = 'backend'",
            String.class,
            projectId
        );
        mockMvc.perform(put("/api/v1/teams/" + backendTeamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", leadEmpId))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", leadEmpId))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/target-is-team-lead"));
    }

    @Test
    @Order(2)
    void pmTransferUpdatesRolesTeamMembershipsAndEnforcesDbRolePerRequest() throws Exception {
        String newPmEmpId = createAndActivateEmployee("new-pm@promanage.test", "New PM");
        // Capture JWTs BEFORE transfer: oldPmAccess has PM claim, newPmExistingAccess has EMPLOYEE claim
        String oldPmExistingAccess = pmAccess;
        String newPmExistingAccess = login("new-pm@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        // Make newPm a SENIOR in Frontend and create an archived team to ensure all teams are updated
        String frontendTeamId = jdbcTemplate.queryForObject(
            "SELECT id::text FROM teams WHERE project_id = ? AND slug = 'frontend'",
            String.class,
            projectId
        );
        mockMvc.perform(post("/api/v1/teams/" + frontendTeamId + "/members")
                .header("Authorization", "Bearer " + oldPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", newPmEmpId,
                    "role", "SENIOR"
                ))))
            .andExpect(status().isCreated());

        MvcResult archRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + oldPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Legacy Team",
                    "slug", "legacy-team"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String legacyTeamId = objectMapper.readTree(archRes.getResponse().getContentAsString()).get("id").asText();
        mockMvc.perform(post("/api/v1/teams/" + legacyTeamId + "/archive")
                .header("Authorization", "Bearer " + oldPmExistingAccess))
            .andExpect(status().isOk());

        // Non-PM cannot call transfer-pm
        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + newPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", newPmEmpId))))
            .andExpect(status().isForbidden());

        // Perform PM transfer
        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + oldPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", newPmEmpId))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.pm.email").value("new-pm@promanage.test"));

        // Verify DB state: old PM becomes EMPLOYEE & all old PM team rows become REMOVED
        String oldPmGlobalRole = jdbcTemplate.queryForObject(
            "SELECT global_role FROM users WHERE email = ?",
            String.class,
            PM_EMAIL
        );
        assertThat(oldPmGlobalRole).isEqualTo("EMPLOYEE");

        Integer oldPmActiveTeamRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM team_memberships WHERE employee_id = ? AND status = 'ACTIVE'",
            Integer.class,
            oldPmEmployeeId
        );
        assertThat(oldPmActiveTeamRows).isZero();

        Integer oldPmRemovedRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM team_memberships WHERE employee_id = ? AND status = 'REMOVED' AND role = 'PM'",
            Integer.class,
            oldPmEmployeeId
        );
        assertThat(oldPmRemovedRows).isGreaterThanOrEqualTo(6);

        // New PM has ACTIVE PM row on every team (including archived team)
        List<String> allTeamIds = jdbcTemplate.queryForList(
            "SELECT id::text FROM teams WHERE project_id = ?",
            String.class,
            projectId
        );
        for (String tid : allTeamIds) {
            String role = jdbcTemplate.queryForObject(
                "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
                String.class,
                UUID.fromString(tid),
                UUID.fromString(newPmEmpId)
            );
            assertThat(role).isEqualTo("PM");
        }

        // Roles read from DB per request:
        // 1) Old PM's EXISTING JWT (which still had PM claim) immediately loses PM access -> 403
        mockMvc.perform(get("/api/v1/employees")
                .header("Authorization", "Bearer " + oldPmExistingAccess))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + oldPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Denied", "slug", "denied"))))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + oldPmExistingAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.globalRole").value("EMPLOYEE"));

        // 2) New PM's EXISTING JWT (issued when EMPLOYEE) immediately gains PM access -> 200/201 without re-login
        mockMvc.perform(get("/api/v1/employees")
                .header("Authorization", "Bearer " + newPmExistingAccess))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + newPmExistingAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Post Transfer Team", "slug", "post-xfer"))))
            .andExpect(status().isCreated());

        // PM_TRANSFERRED outbox event dispatches cleanly
        while (outboxDispatcher.dispatchBatch() > 0) {
            // drain
        }
        Integer deadCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Integer.class
        );
        assertThat(deadCount).isZero();
    }

    private String createAndActivateEmployee(String email, String fullName) throws Exception {
        MvcResult inviteRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "fullName", fullName
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String empId = objectMapper.readTree(inviteRes.getResponse().getContentAsString()).get("employeeId").asText();

        outboxDispatcher.dispatchBatch();
        String token = emailSender.latestTokenFor(email).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", token,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());
        outboxDispatcher.dispatchBatch();
        return empId;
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
