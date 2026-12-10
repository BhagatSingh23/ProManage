package com.promanage.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class MigrationAndSecurityRolesIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("mig");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> "pm-mig@promanage.test");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void freshDatabaseMigrationsCreateAllPhase1TablesAndBootstrapPmWithoutPassword() throws Exception {
        List<String> tables = jdbcTemplate.queryForList(
            """
            SELECT table_name
            FROM information_schema.tables
            WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
            """,
            String.class
        );
        assertThat(tables).contains(
            "users",
            "projects",
            "employees",
            "project_memberships",
            "refresh_tokens",
            "audit_logs",
            "outbox_events",
            "teams",
            "team_memberships",
            "processed_events",
            "chat_rooms",
            "chat_members"
        );

        List<String> outboxColumns = jdbcTemplate.queryForList(
            """
            SELECT column_name
            FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'outbox_events'
            """,
            String.class
        );
        assertThat(outboxColumns).contains("seq", "published_at");

        List<String> employeeColumns = jdbcTemplate.queryForList(
            """
            SELECT column_name
            FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'employees'
            """,
            String.class
        );
        assertThat(employeeColumns).contains("department", "github_username");

        var pmRow = jdbcTemplate.queryForMap(
            "SELECT id, email, global_role, status, password_hash FROM users WHERE email = 'pm-mig@promanage.test'"
        );
        assertThat(pmRow.get("global_role")).isEqualTo("PM");
        assertThat(pmRow.get("status")).isEqualTo("PENDING_ACTIVATION");
        assertThat(pmRow.get("password_hash")).isNull();

        String payloadJson = jdbcTemplate.queryForObject(
            "SELECT payload::text FROM outbox_events WHERE event_type = 'USER_ACTIVATION_EMAIL' AND aggregate_id = ?",
            String.class,
            pmRow.get("id").toString()
        );
        JsonNode payloadNode = objectMapper.readTree(payloadJson);
        assertThat(payloadNode.size()).isEqualTo(1);
        assertThat(payloadNode.get("userId").asText()).isEqualTo(pmRow.get("id").toString());
    }

    @Test
    void auditLogsAreImmutableForBothAppRoleAndMigratorRoleAndFkForbidsDelete() throws Exception {
        UUID auditId = jdbcTemplate.queryForObject("SELECT id FROM audit_logs LIMIT 1", UUID.class);
        UUID actorUserId = jdbcTemplate.queryForObject("SELECT actor_user_id FROM audit_logs WHERE id = ?", UUID.class, auditId);
        assertThat(auditId).isNotNull();
        assertThat(actorUserId).isNotNull();

        // 1) App role cannot UPDATE or DELETE audit_logs (PostgreSQL privilege 42501)
        try (Connection appConn = DriverManager.getConnection(DB_URL, APP_USER, APP_PASSWORD);
             Statement st = appConn.createStatement()) {
            assertThatThrownBy(() -> st.executeUpdate("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = '" + auditId + "'"))
                .isInstanceOf(SQLException.class)
                .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("42501"));

            assertThatThrownBy(() -> st.executeUpdate("DELETE FROM audit_logs WHERE id = '" + auditId + "'"))
                .isInstanceOf(SQLException.class)
                .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("42501"));
        }

        // 2) Even migrator/owner role cannot UPDATE or DELETE audit_logs (trigger enforcement)
        try (Connection migConn = DriverManager.getConnection(DB_URL, MIGRATOR_USER, MIGRATOR_PASSWORD);
             Statement st = migConn.createStatement()) {
            assertThatThrownBy(() -> st.executeUpdate("UPDATE audit_logs SET action = 'TAMPERED' WHERE id = '" + auditId + "'"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("audit_logs is append-only");

            assertThatThrownBy(() -> st.executeUpdate("DELETE FROM audit_logs WHERE id = '" + auditId + "'"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("audit_logs is append-only");

            // 3) Audit FK does NOT use ON DELETE SET NULL; deleting referenced user fails with FK violation (23503)
            assertThatThrownBy(() -> st.executeUpdate("DELETE FROM users WHERE id = '" + actorUserId + "'"))
                .isInstanceOf(SQLException.class)
                .satisfies(ex -> assertThat(((SQLException) ex).getSQLState()).isEqualTo("23503"));
        }

        List<String> deleteRules = jdbcTemplate.queryForList(
            """
            SELECT rc.delete_rule
            FROM information_schema.referential_constraints rc
            JOIN information_schema.table_constraints tc
              ON rc.constraint_name = tc.constraint_name
             AND rc.constraint_schema = tc.constraint_schema
            WHERE tc.table_name = 'audit_logs'
            """,
            String.class
        );
        assertThat(deleteRules).isNotEmpty();
        assertThat(deleteRules).doesNotContain("SET NULL", "CASCADE");
    }

    @Test
    void readinessIsHealthyAndSwaggerIsDisabledOutsideDev() throws Exception {
        mockMvc.perform(get("/actuator/health/readiness"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));

        // Non-dev profile disables springdoc -> unauthenticated request to /v3/api-docs must not serve OpenAPI JSON
        mockMvc.perform(get("/v3/api-docs"))
            .andExpect(status().isNotFound());
    }

    @Test
    void v7MigrationConvertsDoneTasksToCompleted() throws Exception {
        String v7DbUrl = createFreshDatabase("v7mig");
        org.flywaydb.core.Flyway.configure()
            .dataSource(v7DbUrl, MIGRATOR_USER, MIGRATOR_PASSWORD)
            .locations("classpath:db/migration")
            .target("6")
            .load()
            .migrate();

        UUID taskId = UUID.randomUUID();
        try (Connection conn = DriverManager.getConnection(v7DbUrl, MIGRATOR_USER, MIGRATOR_PASSWORD);
             Statement st = conn.createStatement()) {
            UUID userId = UUID.randomUUID();
            UUID projectId = UUID.randomUUID();
            UUID teamId = UUID.randomUUID();
            st.executeUpdate("INSERT INTO users (id, email, global_role, status) VALUES ('" + userId + "', 'v7@promanage.test', 'PM', 'ACTIVE')");
            st.executeUpdate("INSERT INTO projects (id, name, slug, created_by_user_id) VALUES ('" + projectId + "', 'V7 Proj', 'v7-proj', '" + userId + "')");
            st.executeUpdate("INSERT INTO teams (id, project_id, name, slug, created_by_user_id) VALUES ('" + teamId + "', '" + projectId + "', 'V7 Team', 'v7-team', '" + userId + "')");
            st.executeUpdate("INSERT INTO tasks (id, project_id, team_id, title, status, priority, created_by_user_id) VALUES ('" + taskId + "', '" + projectId + "', '" + teamId + "', 'Legacy Done', 'DONE', 'MEDIUM', '" + userId + "')");
        }

        org.flywaydb.core.Flyway.configure()
            .dataSource(v7DbUrl, MIGRATOR_USER, MIGRATOR_PASSWORD)
            .locations("classpath:db/migration")
            .target("7")
            .load()
            .migrate();

        try (Connection conn = DriverManager.getConnection(v7DbUrl, MIGRATOR_USER, MIGRATOR_PASSWORD);
             Statement st = conn.createStatement();
             var rs = st.executeQuery("SELECT status FROM tasks WHERE id = '" + taskId + "'")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("status")).isEqualTo("COMPLETED");
            assertThatThrownBy(() -> st.executeUpdate("UPDATE tasks SET status = 'DONE' WHERE id = '" + taskId + "'"))
                .isInstanceOf(SQLException.class);
        }
    }
}
