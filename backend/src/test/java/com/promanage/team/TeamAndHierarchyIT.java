package com.promanage.team;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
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
class TeamAndHierarchyIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("team");
    private static final String PM_EMAIL = "pm-team@promanage.test";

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
    private UUID pmEmployeeId;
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
                    "fullName", "Lead PM"
                ))))
            .andExpect(status().isOk());

        pmAccess = login(PM_EMAIL, "PmStrongPass123!").get("accessToken").asText();

        MvcResult projRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Teams Workspace",
                    "slug", "teams-workspace"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        pmEmployeeId = jdbcTemplate.queryForObject(
            "SELECT e.id FROM employees e JOIN users u ON u.id = e.user_id WHERE u.email = ?",
            UUID.class,
            PM_EMAIL
        );
        outboxDispatcher.dispatchBatch();
        initialized = true;
    }

    @Test
    void projectCreationSeedsFiveDefaultTeamsWithPmMembershipAndOutboxEvents() throws Exception {
        List<String> defaultSlugs = jdbcTemplate.queryForList(
            "SELECT slug FROM teams WHERE project_id = ? ORDER BY slug ASC",
            String.class,
            projectId
        );
        assertThat(defaultSlugs).contains("backend", "database", "devops", "frontend", "qa");

        for (String slug : List.of("frontend", "backend", "database", "devops", "qa")) {
            UUID teamId = jdbcTemplate.queryForObject(
                "SELECT id FROM teams WHERE project_id = ? AND slug = ?",
                UUID.class,
                projectId,
                slug
            );
            String pmRole = jdbcTemplate.queryForObject(
                "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
                String.class,
                teamId,
                pmEmployeeId
            );
            assertThat(pmRole).isEqualTo("PM");

            Integer leadCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_memberships WHERE team_id = ? AND role = 'LEAD' AND status = 'ACTIVE'",
                Integer.class,
                teamId
            );
            assertThat(leadCount).isZero();
        }

        Integer deadEvents = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Integer.class
        );
        assertThat(deadEvents).isZero();
    }

    @Test
    void teamsAndHierarchyAreScopedToCallerWith404ForNonMembers() throws Exception {
        String teamAlphaId = createTeam("Alpha Scope", "alpha-scope", null);
        String teamBetaId = createTeam("Beta Scope", "beta-scope", null);
        String empId = createAndActivateEmployee("scope-eng@promanage.test", "Scoped Eng", "scope-eng");
        String empAccess = login("scope-eng@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        addMember(teamAlphaId, empId, "ENGINEER");

        // PM sees both Alpha and Beta in /teams and /hierarchy
        MvcResult pmTeams = mockMvc.perform(get("/api/v1/teams?size=50")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(pmTeams.getResponse().getContentAsString()).contains("alpha-scope", "beta-scope");

        MvcResult pmHierarchy = mockMvc.perform(get("/api/v1/hierarchy")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.pm.email").value(PM_EMAIL))
            .andReturn();
        assertThat(pmHierarchy.getResponse().getContentAsString()).contains("alpha-scope", "beta-scope");

        // Employee only sees Alpha in /teams and /hierarchy, 200 on Alpha, 404 on Beta
        MvcResult empTeams = mockMvc.perform(get("/api/v1/teams?size=50")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value(teamAlphaId))
            .andReturn();
        assertThat(empTeams.getResponse().getContentAsString()).doesNotContain("beta-scope");

        MvcResult empHierarchy = mockMvc.perform(get("/api/v1/hierarchy")
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.teams.length()").value(1))
            .andExpect(jsonPath("$.teams[0].id").value(teamAlphaId))
            .andReturn();
        assertThat(empHierarchy.getResponse().getContentAsString()).doesNotContain("beta-scope");

        mockMvc.perform(get("/api/v1/teams/" + teamAlphaId)
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(teamAlphaId));

        mockMvc.perform(get("/api/v1/teams/" + teamBetaId)
                .header("Authorization", "Bearer " + empAccess))
            .andExpect(status().isNotFound());
    }

    @Test
    void assignLeadAutoAddsPromotesExistingDemotesOldLeadAndSupportsTeamsWithoutLead() throws Exception {
        String teamId = createTeam("Lead Rules Team", "lead-rules", null);
        String empA = createAndActivateEmployee("lead-a@promanage.test", "Lead A", "lead-a-gh");
        String empB = createAndActivateEmployee("lead-b@promanage.test", "Lead B", "lead-b-gh");
        String empC = createAndActivateEmployee("lead-c@promanage.test", "Lead C", "lead-c-gh");

        // Team starts with no lead
        mockMvc.perform(get("/api/v1/teams/" + teamId)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead").isEmpty());

        // 1) Assigning non-member empA auto-adds them directly as LEAD in the same transaction
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", empA))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(empA))
            .andExpect(jsonPath("$.lead.role").value("LEAD"));

        // 2) Add empB as ENGINEER, then promote empB -> empA demoted to default SENIOR
        addMember(teamId, empB, "ENGINEER");
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", empB))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(empB));

        String empARole = jdbcTemplate.queryForObject(
            "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
            String.class,
            UUID.fromString(teamId),
            UUID.fromString(empA)
        );
        assertThat(empARole).isEqualTo("SENIOR");

        // 3) Assign empC with previousLeadRole = ENGINEER -> empB demoted to ENGINEER
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", empC,
                    "previousLeadRole", "ENGINEER"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(empC));

        String empBRole = jdbcTemplate.queryForObject(
            "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
            String.class,
            UUID.fromString(teamId),
            UUID.fromString(empB)
        );
        assertThat(empBRole).isEqualTo("ENGINEER");

        // 4) Assign empA back with previousLeadRole = REMOVE -> empC removed from team completely
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", empA,
                    "previousLeadRole", "REMOVE"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(empA));

        String empCStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM team_memberships WHERE team_id = ? AND employee_id = ?",
            String.class,
            UUID.fromString(teamId),
            UUID.fromString(empC)
        );
        assertThat(empCStatus).isEqualTo("REMOVED");

        // 5) Assigning PM as team lead -> 409
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", pmEmployeeId.toString()))))
            .andExpect(status().isConflict());
    }

    @Test
    void postTeamsCreatesPmRowAndOutboxSeqIncreasesMonotonically() throws Exception {
        MvcResult createRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Security Eng",
                    "slug", "security-eng"
                ))))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.members[0].employeeId").value(pmEmployeeId.toString()))
            .andExpect(jsonPath("$.members[0].role").value("PM"))
            .andReturn();
        String secTeamId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText();

        String pmRowRole = jdbcTemplate.queryForObject(
            "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
            String.class,
            UUID.fromString(secTeamId),
            pmEmployeeId
        );
        assertThat(pmRowRole).isEqualTo("PM");

        mockMvc.perform(patch("/api/v1/teams/" + secTeamId)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Security Platform"))))
            .andExpect(status().isOk());

        List<Long> seqs = jdbcTemplate.queryForList(
            "SELECT seq FROM outbox_events WHERE aggregate_id = ? ORDER BY seq ASC",
            Long.class,
            secTeamId
        );
        assertThat(seqs).hasSize(2);
        assertThat(seqs.get(1)).isGreaterThan(seqs.get(0));
    }

    @Test
    void multiTeamMembershipIndependenceAndLeadPermissionBoundaries() throws Exception {
        String team1Id = createTeam("Multi One", "multi-one", null);
        String team2Id = createTeam("Multi Two", "multi-two", null);
        String multiEmp = createAndActivateEmployee("multi@promanage.test", "Multi Emp", "multi-gh");
        String leadEmp = createAndActivateEmployee("teamlead@promanage.test", "Team Lead", "teamlead-gh");
        String targetEmp = createAndActivateEmployee("target@promanage.test", "Target Eng", "target-gh");

        String multiAccess = login("multi@promanage.test", "EmpStrongPass123!").get("accessToken").asText();
        String leadAccess = login("teamlead@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        // Multi-team independence: SENIOR in team1, ENGINEER in team2
        addMember(team1Id, multiEmp, "SENIOR");
        addMember(team2Id, multiEmp, "ENGINEER");

        // Change role in team1 -> team2 unaffected
        mockMvc.perform(patch("/api/v1/teams/" + team1Id + "/members/" + multiEmp)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("role", "ENGINEER"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.role").value("ENGINEER"));

        // Promote multiEmp in team2 -> team1 stays ENGINEER
        mockMvc.perform(patch("/api/v1/teams/" + team2Id + "/members/" + multiEmp)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("role", "SENIOR"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.role").value("SENIOR"));

        String roleInTeam1 = jdbcTemplate.queryForObject(
            "SELECT role FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
            String.class,
            UUID.fromString(team1Id),
            UUID.fromString(multiEmp)
        );
        assertThat(roleInTeam1).isEqualTo("ENGINEER");

        // Make leadEmp LEAD of team1
        mockMvc.perform(put("/api/v1/teams/" + team1Id + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", leadEmp))))
            .andExpect(status().isOk());

        // Lead can add/update/remove ENGINEER & SENIOR on team1
        mockMvc.perform(post("/api/v1/teams/" + team1Id + "/members")
                .header("Authorization", "Bearer " + leadAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", targetEmp, "role", "ENGINEER"))))
            .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/v1/teams/" + team1Id + "/members/" + targetEmp)
                .header("Authorization", "Bearer " + leadAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("role", "SENIOR"))))
            .andExpect(status().isOk());

        // Lead cannot assign LEAD or PM role (403) and cannot assign team lead via PUT /lead (403)
        mockMvc.perform(patch("/api/v1/teams/" + team1Id + "/members/" + targetEmp)
                .header("Authorization", "Bearer " + leadAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("role", "LEAD"))))
            .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/teams/" + team1Id + "/lead")
                .header("Authorization", "Bearer " + leadAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", targetEmp))))
            .andExpect(status().isForbidden());

        // Lead cannot manage team2 (non-member -> 404)
        mockMvc.perform(post("/api/v1/teams/" + team2Id + "/members")
                .header("Authorization", "Bearer " + leadAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", targetEmp, "role", "ENGINEER"))))
            .andExpect(status().isNotFound());

        // Regular ENGINEER cannot manage own team's members (403)
        mockMvc.perform(post("/api/v1/teams/" + team1Id + "/members")
                .header("Authorization", "Bearer " + multiAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", targetEmp, "role", "ENGINEER"))))
            .andExpect(status().isForbidden());

        // Lead can remove ENGINEER targetEmp from team1
        mockMvc.perform(delete("/api/v1/teams/" + team1Id + "/members/" + targetEmp)
                .header("Authorization", "Bearer " + leadAccess))
            .andExpect(status().isNoContent());
    }

    @Test
    void soleLeadRemovalGuardBlocksUntilReplacementProvided() throws Exception {
        String lead1 = createAndActivateEmployee("sole-g-l1@promanage.test", "Sole Guard Lead", "sole-g-l1");
        String rep1 = createAndActivateEmployee("sole-g-r1@promanage.test", "Sole Guard Rep", "sole-g-r1");
        String teamFromId = createTeam("Guard From", "guard-from", lead1);
        String teamToId = createTeam("Guard To", "guard-to", null);

        mockMvc.perform(delete("/api/v1/teams/" + teamFromId + "/members/" + lead1)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/sole-lead-replacement-required"));

        mockMvc.perform(post("/api/v1/teams/transfer-member")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fromTeamId", teamFromId,
                    "toTeamId", teamToId,
                    "employeeId", lead1,
                    "toRole", "SENIOR"
                ))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/sole-lead-replacement-required"));

        // Removing with replacement promotes replacement atomically
        mockMvc.perform(delete("/api/v1/teams/" + teamFromId + "/members/" + lead1 + "?replacementEmployeeId=" + rep1)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/teams/" + teamFromId)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(rep1));
    }

    @Test
    void atomicMemberTransferRequiresPmAndMovesSoleLeadWithReplacement() throws Exception {
        String lead1 = createAndActivateEmployee("sole-l1@promanage.test", "Sole Lead 1", "sole-l1");
        String rep1 = createAndActivateEmployee("sole-r1@promanage.test", "Replacement 1", "sole-r1");
        String devAccess = login("sole-r1@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        String teamFromId = createTeam("Transfer From", "transfer-from", lead1);
        String teamToId = createTeam("Transfer To", "transfer-to", null);

        // Non-PM cannot transfer -> 403
        mockMvc.perform(post("/api/v1/teams/transfer-member")
                .header("Authorization", "Bearer " + devAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fromTeamId", teamFromId,
                    "toTeamId", teamToId,
                    "employeeId", lead1,
                    "toRole", "SENIOR",
                    "replacementLeadEmployeeId", rep1
                ))))
            .andExpect(status().isForbidden());

        // Atomic transfer of sole lead WITH replacementLeadEmployeeId succeeds
        mockMvc.perform(post("/api/v1/teams/transfer-member")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "fromTeamId", teamFromId,
                    "toTeamId", teamToId,
                    "employeeId", lead1,
                    "toRole", "SENIOR",
                    "replacementLeadEmployeeId", rep1
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(teamToId));

        mockMvc.perform(get("/api/v1/teams/" + teamFromId)
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lead.employeeId").value(rep1));
    }

    @Test
    void archivedTeamRejectsModificationsWhileKeepingMemberReadAccess() throws Exception {
        String memberId = createAndActivateEmployee("arch-m@promanage.test", "Arch Member", "arch-m-gh");
        String outsiderId = createAndActivateEmployee("arch-out@promanage.test", "Arch Outsider", "arch-out-gh");
        String memberAccess = login("arch-m@promanage.test", "EmpStrongPass123!").get("accessToken").asText();
        String outsiderAccess = login("arch-out@promanage.test", "EmpStrongPass123!").get("accessToken").asText();

        String teamId = createTeam("Archive Me", "archive-me", null);
        addMember(teamId, memberId, "ENGINEER");

        mockMvc.perform(post("/api/v1/teams/" + teamId + "/archive")
                .header("Authorization", "Bearer " + pmAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ARCHIVED"))
            .andExpect(jsonPath("$.archivedAt").isNotEmpty());

        // Modifications rejected with 409 for PM / members
        mockMvc.perform(patch("/api/v1/teams/" + teamId)
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Renamed Archived"))))
            .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", outsiderId, "role", "ENGINEER"))))
            .andExpect(status().isConflict());

        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", memberId))))
            .andExpect(status().isConflict());

        // Non-member still gets 404 (not 409) on archived team read & mutation
        mockMvc.perform(get("/api/v1/teams/" + teamId)
                .header("Authorization", "Bearer " + outsiderAccess))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                .header("Authorization", "Bearer " + outsiderAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", outsiderId, "role", "ENGINEER"))))
            .andExpect(status().isNotFound());

        // Member keeps read access & includeArchived=true lists it
        mockMvc.perform(get("/api/v1/teams/" + teamId)
                .header("Authorization", "Bearer " + memberAccess))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ARCHIVED"));

        MvcResult listedArchived = mockMvc.perform(get("/api/v1/teams?includeArchived=true&size=50")
                .header("Authorization", "Bearer " + memberAccess))
            .andExpect(status().isOk())
            .andReturn();
        assertThat(listedArchived.getResponse().getContentAsString()).contains("archive-me");
    }

    @Test
    void uniqueConstraintViolationsMapTo409AndDbRejectsSecondActiveLead() throws Exception {
        String teamId = createTeam("Unique Name", "unique-slug", null);
        String emp1 = createAndActivateEmployee("uq1@promanage.test", "Uq One", "uq-gh-1");
        String emp2 = createAndActivateEmployee("uq2@promanage.test", "Uq Two", "uq-gh-2");

        // Duplicate team slug -> 409 problem+json
        mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Different Name",
                    "slug", "unique-slug"
                ))))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Duplicate active team name -> 409 problem+json
        mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "unique name",
                    "slug", "other-slug"
                ))))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Duplicate githubUsername on POST /employees -> 409
        mockMvc.perform(post("/api/v1/employees")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "uq3@promanage.test",
                    "fullName", "Uq Three",
                    "githubUsername", "UQ-GH-1"
                ))))
            .andExpect(status().isConflict())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        // Duplicate active team member -> 409
        addMember(teamId, emp1, "ENGINEER");
        mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", emp1,
                    "role", "SENIOR"
                ))))
            .andExpect(status().isConflict());

        // DB partial unique index uq_team_active_lead enforces at most one active LEAD per team (SQLState 23505)
        mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("employeeId", emp1))))
            .andExpect(status().isOk());

        try (Connection conn = DriverManager.getConnection(DB_URL, APP_USER, APP_PASSWORD);
             Statement st = conn.createStatement()) {
            String insertSecondLead = String.format(
                "INSERT INTO team_memberships (id, project_id, team_id, employee_id, role, status) "
                    + "VALUES ('%s', '%s', '%s', '%s', 'LEAD', 'ACTIVE')",
                UUID.randomUUID(),
                projectId,
                teamId,
                emp2
            );
            assertThatThrownBy(() -> st.executeUpdate(insertSecondLead))
                .isInstanceOf(SQLException.class)
                .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("23505"));
        }

        // Dispatch all Phase 2a outbox events -> zero DEAD rows
        while (outboxDispatcher.dispatchBatch() > 0) {
            // drain
        }
        Integer deadCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Integer.class
        );
        assertThat(deadCount).isZero();
    }

    @Test
    void concurrentAssignLeadResultsInExactlyOneActiveLead() throws Exception {
        String teamId = createTeam("Concurrent Lead Team", "concurrent-lead", null);
        String cand1 = createAndActivateEmployee("conc-l1@promanage.test", "Conc Lead 1", "conc-l1");
        String cand2 = createAndActivateEmployee("conc-l2@promanage.test", "Conc Lead 2", "conc-l2");

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            var f1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                        .header("Authorization", "Bearer " + pmAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("employeeId", cand1))))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            });
            var f2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(put("/api/v1/teams/" + teamId + "/lead")
                        .header("Authorization", "Bearer " + pmAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("employeeId", cand2))))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            });

            ready.await();
            start.countDown();

            int status1 = f1.get();
            int status2 = f2.get();
            assertThat(status1).isEqualTo(200);
            assertThat(status2).isEqualTo(200);

            Integer activeLeadCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_memberships WHERE team_id = ? AND role = 'LEAD' AND status = 'ACTIVE'",
                Integer.class,
                UUID.fromString(teamId)
            );
            assertThat(activeLeadCount).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentAddSameEmployeeToTeamProducesOneRowAndOne409() throws Exception {
        String teamId = createTeam("Concurrent Add Team", "concurrent-add", null);
        String empId = createAndActivateEmployee("conc-add@promanage.test", "Conc Add", "conc-add");

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            var f1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                        .header("Authorization", "Bearer " + pmAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                            "employeeId", empId,
                            "role", "ENGINEER"
                        ))))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            });
            var f2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                        .header("Authorization", "Bearer " + pmAccess)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                            "employeeId", empId,
                            "role", "SENIOR"
                        ))))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            });

            ready.await();
            start.countDown();

            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);

            Integer activeRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM team_memberships WHERE team_id = ? AND employee_id = ? AND status = 'ACTIVE'",
                Integer.class,
                UUID.fromString(teamId),
                UUID.fromString(empId)
            );
            assertThat(activeRows).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private String createTeam(String name, String slug, String leadEmployeeId) throws Exception {
        Map<String, Object> body = leadEmployeeId == null
            ? Map.of("name", name, "slug", slug)
            : Map.of("name", name, "slug", slug, "leadEmployeeId", leadEmployeeId);
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
    }

    private void addMember(String teamId, String employeeId, String role) throws Exception {
        mockMvc.perform(post("/api/v1/teams/" + teamId + "/members")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "employeeId", employeeId,
                    "role", role
                ))))
            .andExpect(status().isCreated());
    }

    private String createAndActivateEmployee(String email, String fullName, String gh) throws Exception {
        MvcResult inviteRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmAccess)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "fullName", fullName,
                    "githubUsername", gh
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
