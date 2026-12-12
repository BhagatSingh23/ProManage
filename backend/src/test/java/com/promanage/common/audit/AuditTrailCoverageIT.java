package com.promanage.common.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class AuditTrailCoverageIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("auditcov");
    private static final String PM_EMAIL = "pm-audit@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.security.jwt.refresh-grace-window", () -> "0s");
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

    @BeforeAll
    void exerciseAllStateChangingOperations() throws Exception {
        // 1) PM activation + login + password reset + logout + refresh reuse
        outboxDispatcher.dispatchBatch();
        String pmActToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmActToken,
                    "password", "PmStrongPass123!",
                    "fullName", "Audit PM"
                ))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL))))
            .andExpect(status().isAccepted());
        outboxDispatcher.dispatchBatch();
        String resetToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", resetToken,
                    "newPassword", "PmStrongPass456!"
                ))))
            .andExpect(status().isOk());

        JsonNode pmAuth = login(PM_EMAIL, "PmStrongPass456!");
        String pmAccess = pmAuth.get("accessToken").asText();
        String pmRefresh = pmAuth.get("refreshToken").asText();

        // Rotate refresh token once, then reuse old token (grace=0s) to trigger REFRESH_TOKEN_REUSE_DETECTED
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", pmRefresh))))
            .andExpect(status().isOk());
        Thread.sleep(15);
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", pmRefresh))))
            .andExpect(status().isUnauthorized());

        JsonNode pmAuth2 = login(PM_EMAIL, "PmStrongPass456!");
        pmAccess = pmAuth2.get("accessToken").asText();
        mockMvc.perform(post("/api/v1/auth/logout")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", pmAuth2.get("refreshToken").asText()))))
            .andExpect(status().isNoContent());

        pmAccess = login(PM_EMAIL, "PmStrongPass456!").get("accessToken").asText();

        // 2) Create project + teams + employees
        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Audit Project",
                    "slug", "audit-project"
                ))))
            .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Audit Project Renamed",
                    "description", "Audited settings change"
                ))))
            .andExpect(status().isOk());

        // Create uninvited employee -> invite -> activate -> update -> suspend -> reactivate
        MvcResult empCreate = mockMvc.perform(post("/api/v1/employees")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "audit-emp1@promanage.test",
                    "fullName", "Audit Emp One",
                    "department", "Core",
                    "githubUsername", "audit-emp-1"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String emp1Id = objectMapper.readTree(empCreate.getResponse().getContentAsString()).get("id").asText();

        MvcResult emp1Invite = mockMvc.perform(post("/api/v1/employees/" + emp1Id + "/invite")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andReturn();
        String emp1UserId = objectMapper.readTree(emp1Invite.getResponse().getContentAsString()).get("userId").asText();
        outboxDispatcher.dispatchBatch();
        String emp1Token = emailSender.latestTokenFor("audit-emp1@promanage.test").orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", emp1Token,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());

        mockMvc.perform(patch("/api/v1/employees/" + emp1Id)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("jobTitle", "Staff Engineer"))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/users/" + emp1UserId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/users/" + emp1UserId + "/reactivate")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());

        // Second employee for lead/transfer/leave/PM-transfer
        MvcResult emp2Invite = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "audit-emp2@promanage.test",
                    "fullName", "Audit Emp Two"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String emp2Id = objectMapper.readTree(emp2Invite.getResponse().getContentAsString()).get("employeeId").asText();
        outboxDispatcher.dispatchBatch();
        String emp2Token = emailSender.latestTokenFor("audit-emp2@promanage.test").orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", emp2Token,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());

        // 3) Teams: create, rename, add member, change role, assign lead, transfer member, remove member, archive
        String team1Id = createTeam(pmAccess, "Audit Team One", "audit-t1");
        String team2Id = createTeam(pmAccess, "Audit Team Two", "audit-t2");
        String teamArchId = createTeam(pmAccess, "Audit Archive", "audit-arch");

        mockMvc.perform(patch("/api/v1/teams/" + team1Id)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Audit Team One Renamed"))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/teams/" + team1Id + "/members")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", emp1Id, "role", "ENGINEER"))))
            .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/v1/teams/" + team1Id + "/members/" + emp1Id)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("role", "SENIOR"))))
            .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/teams/" + team1Id + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", emp1Id))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/teams/transfer-member")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fromTeamId", team1Id,
                    "toTeamId", team2Id,
                    "employeeId", emp1Id,
                    "toRole", "ENGINEER",
                    "replacementLeadEmployeeId", emp2Id
                ))))
            .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/teams/" + team2Id + "/members/" + emp1Id)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/teams/" + teamArchId + "/archive")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());

        // Employee leave
        mockMvc.perform(post("/api/v1/employees/" + emp1Id + "/leave")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk());

        // Reassign team1 lead away from emp2 before PM transfer using a 3rd employee
        MvcResult emp3Invite = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "audit-emp3@promanage.test",
                    "fullName", "Audit Emp Three"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String emp3Id = objectMapper.readTree(emp3Invite.getResponse().getContentAsString()).get("employeeId").asText();
        outboxDispatcher.dispatchBatch();
        String emp3Token = emailSender.latestTokenFor("audit-emp3@promanage.test").orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", emp3Token,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());

        mockMvc.perform(put("/api/v1/teams/" + team1Id + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", emp3Id))))
            .andExpect(status().isOk());

        // PM transfer
        mockMvc.perform(post("/api/v1/projects/current/transfer-pm")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("targetEmployeeId", emp2Id))))
            .andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "PM_BOOTSTRAP_SEEDED",
        "USER_ACTIVATED",
        "USER_LOGIN_SUCCEEDED",
        "PASSWORD_RESET_REQUESTED",
        "PASSWORD_RESET_COMPLETED",
        "REFRESH_TOKEN_REUSE_DETECTED",
        "USER_LOGOUT",
        "PROJECT_CREATED",
        "PROJECT_UPDATED",
        "TEAM_CREATED",
        "EMPLOYEE_CREATED",
        "EMPLOYEE_INVITED",
        "EMPLOYEE_UPDATED",
        "USER_SUSPENDED",
        "USER_REACTIVATED",
        "TEAM_RENAMED",
        "TEAM_ARCHIVED",
        "TEAM_MEMBER_ADDED",
        "TEAM_MEMBER_ROLE_CHANGED",
        "TEAM_LEAD_ASSIGNED",
        "TEAM_MEMBER_TRANSFERRED",
        "TEAM_MEMBER_REMOVED",
        "EMPLOYEE_LEFT",
        "PM_TRANSFERRED"
    })
    void auditLogRecordedForEveryStateChangingOperation(String action) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "SELECT actor_user_id, target_type, target_id, created_at FROM audit_logs WHERE action = ?",
            action
        );
        assertThat(rows)
            .withFailMessage("Expected at least one audit_logs row for action=%s", action)
            .isNotEmpty();
        Map<String, Object> row = rows.getFirst();
        assertThat(row.get("actor_user_id")).isInstanceOf(UUID.class);
        assertThat(row.get("target_type")).asString().isNotBlank();
        assertThat(row.get("target_id")).asString().isNotBlank();
        assertThat(row.get("created_at")).isNotNull();
    }

    private String createTeam(String pmAccess, String name, String slug) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString());
    }
}
