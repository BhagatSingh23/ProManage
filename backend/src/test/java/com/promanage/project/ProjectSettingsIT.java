package com.promanage.project;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.junit.jupiter.api.BeforeAll;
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
class ProjectSettingsIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("projsettings");
    private static final String PM_EMAIL = "pm-settings@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "Settings PM");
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

    private String pmToken;
    private String employeeToken;
    private UUID projectId;

    @BeforeAll
    void bootstrapProjectAndEmployee() throws Exception {
        outboxDispatcher.dispatchBatch();
        String pmActivation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmActivation,
                    "password", "PmStrongPass123!",
                    "fullName", "Settings PM"
                ))))
            .andExpect(status().isOk());
        pmToken = login(PM_EMAIL, "PmStrongPass123!");

        MvcResult projectRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Settings Project",
                    "slug", "settings-project",
                    "description", "Original description"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(
            objectMapper.readTree(projectRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "settings-eng@promanage.test",
                    "fullName", "Settings Engineer"
                ))))
            .andExpect(status().isCreated());
        outboxDispatcher.dispatchBatch();
        String activation = emailSender.latestTokenFor("settings-eng@promanage.test").orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activation,
                    "password", "EmpStrongPass123!"
                ))))
            .andExpect(status().isOk());
        employeeToken = login("settings-eng@promanage.test", "EmpStrongPass123!");
    }

    @Test
    void pmCanUpdateNameAndDescriptionAndChangeIsAudited() throws Exception {
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Settings Project Renamed",
                    "description", "Updated description"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Settings Project Renamed"))
            .andExpect(jsonPath("$.description").value("Updated description"))
            .andExpect(jsonPath("$.slug").value("settings-project"));

        mockMvc.perform(get("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Settings Project Renamed"))
            .andExpect(jsonPath("$.description").value("Updated description"));

        String persistedName = jdbcTemplate.queryForObject(
            "SELECT name FROM projects WHERE id = ?",
            String.class,
            projectId
        );
        assertThat(persistedName).isEqualTo("Settings Project Renamed");

        Integer auditRows = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM audit_logs WHERE action = 'PROJECT_UPDATED' AND target_type = 'PROJECT' AND target_id = ?",
            Integer.class,
            projectId.toString()
        );
        assertThat(auditRows).isGreaterThanOrEqualTo(1);
    }

    @Test
    void pmCanClearDescriptionAndNoOpUpdateKeepsProjectUnchanged() throws Exception {
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("clearDescription", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.description").doesNotExist());

        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Settings Project Renamed"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Settings Project Renamed"));
    }

    @Test
    void invalidPayloadsReturn400() throws Exception {
        // Blank name fails bean validation.
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", " "))))
            .andExpect(status().isBadRequest());

        // Over-long name fails bean validation.
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "a".repeat(151)))))
            .andExpect(status().isBadRequest());

        // Nothing to change.
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/no-project-changes"));

        // An unsupported field changes nothing, so the request is a no-op 400.
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("unknownSetting", true))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/no-project-changes"));
    }

    @Test
    void nonPmGets403AndAnonymousGets401() throws Exception {
        mockMvc.perform(patch("/api/v1/projects/current")
                .header("Authorization", "Bearer " + employeeToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Hijacked"))))
            .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/projects/current")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Hijacked"))))
            .andExpect(status().isUnauthorized());

        String persistedName = jdbcTemplate.queryForObject(
            "SELECT name FROM projects WHERE id = ?",
            String.class,
            projectId
        );
        assertThat(persistedName).isNotEqualTo("Hijacked");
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
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }
}
