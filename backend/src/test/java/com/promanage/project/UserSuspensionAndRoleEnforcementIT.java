package com.promanage.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
class UserSuspensionAndRoleEnforcementIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("proj");
    private static final String PM_EMAIL = "pm-proj@promanage.test";
    private static final String EMP_EMAIL = "dev-proj@promanage.test";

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

    @Test
    void projectCreation409CasesInviteRoleEnforcementAndImmediateSuspension() throws Exception {
        // Activate and log in as PM
        outboxDispatcher.dispatchBatch();
        String pmActToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmActToken,
                    "password", "PmStrongPass123!",
                    "fullName", "Lead PM"
                ))))
            .andExpect(status().isOk());

        MvcResult pmLogin = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", PM_EMAIL,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        String pmAccess = objectMapper.readTree(pmLogin.getResponse().getContentAsString())
            .get("accessToken").asText();

        // 1) Invite before project exists returns 409 Conflict
        mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", EMP_EMAIL,
                    "fullName", "Bob Dev",
                    "jobTitle", "Backend Engineer"
                ))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/project-not-initialized"));

        // 2) PM creates project (caller becomes PM; PM employee row & membership created)
        MvcResult createProjectRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Core Platform",
                    "slug", "core-platform",
                    "description", "Main engineering workspace"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.slug").value("core-platform"))
            .andExpect(jsonPath("$.pm.email").value(PM_EMAIL))
            .andReturn();
        String projectId = objectMapper.readTree(createProjectRes.getResponse().getContentAsString())
            .get("id").asText();

        Integer pmEmployeeRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM employees WHERE project_id = ? AND email = ? AND status = 'ACTIVE'",
            Integer.class,
            UUID.fromString(projectId),
            PM_EMAIL
        );
        assertThat(pmEmployeeRows).isEqualTo(1);

        // 3) Second project creation returns 409 Conflict
        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Second Project",
                    "slug", "second-project"
                ))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/project-already-exists"));

        // 4) PM invites EMPLOYEE (EMPLOYEE-only)
        MvcResult inviteRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", EMP_EMAIL,
                    "fullName", "Bob Dev",
                    "jobTitle", "Backend Engineer"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.globalRole").value("EMPLOYEE"))
            .andExpect(jsonPath("$.status").value("PENDING_ACTIVATION"))
            .andReturn();
        String empUserId = objectMapper.readTree(inviteRes.getResponse().getContentAsString())
            .get("userId").asText();

        // Dispatch outbox -> employee activates -> logs in
        outboxDispatcher.dispatchBatch();
        String empActToken = emailSender.latestTokenFor(EMP_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", empActToken,
                    "password", "DevStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user.globalRole").value("EMPLOYEE"));

        MvcResult empLogin = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", EMP_EMAIL,
                    "password", "DevStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode empAuth = objectMapper.readTree(empLogin.getResponse().getContentAsString());
        String empAccess = empAuth.get("accessToken").asText();
        String empRefresh = empAuth.get("refreshToken").asText();

        // Employee can read project & /me
        mockMvc.perform(get("/api/v1/projects/current")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(projectId));

        // 5) Role enforcement: EMPLOYEE is forbidden from PM endpoints (403 ProblemDetail)
        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + empAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Rogue", "slug", "rogue"))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/forbidden"));

        mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + empAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", "other@promanage.test", "fullName", "Other"))))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/users/" + empUserId + "/suspend")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isForbidden());

        // 6) PM suspends employee -> existing access token immediately rejected, refresh token revoked
        mockMvc.perform(post("/api/v1/users/" + empUserId + "/suspend")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", "Contract ended"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("SUSPENDED"));

        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", empRefresh))))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", EMP_EMAIL,
                    "password", "DevStrongPass123!"
                ))))
            .andExpect(status().isUnauthorized());

        // 7) PM reactivates employee -> employee can log in again
        mockMvc.perform(post("/api/v1/users/" + empUserId + "/reactivate")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ACTIVE"));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", EMP_EMAIL,
                    "password", "DevStrongPass123!"
                ))))
            .andExpect(status().isOk());
    }
}
