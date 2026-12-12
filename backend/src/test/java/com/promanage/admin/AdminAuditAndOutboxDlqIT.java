package com.promanage.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
class AdminAuditAndOutboxDlqIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("adminit");
    private static final String PM_EMAIL = "pm-admin@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Admin");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxPublisher outboxPublisher;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private CapturingEmailSender emailSender;

    private static String pmToken;
    private static UUID projectId;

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

        MvcResult projRes = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Admin Project",
                    "slug", "admin-project"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        projectId = UUID.fromString(objectMapper.readTree(projRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();
    }

    @Test
    void nonPmGets403OnAdminEndpoints() throws Exception {
        ensureBootstrapped();
        MvcResult invRes = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", "emp-admin-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test",
                    "fullName", "Regular Emp",
                    "jobTitle", "Engineer"
                ))))
            .andExpect(status().isCreated())
            .andReturn();
        String empEmail = objectMapper.readTree(invRes.getResponse().getContentAsString()).get("email").asText();
        drainOutbox();
        String actTok = emailSender.latestTokenFor(empEmail).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", actTok,
                    "password", "EmployeePass123!"
                ))))
            .andExpect(status().isOk());
        String empToken = login(empEmail, "EmployeePass123!");

        mockMvc.perform(get("/api/v1/admin/audit-logs").header("Authorization", "Bearer " + empToken))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/outbox/dead").header("Authorization", "Bearer " + empToken))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/admin/outbox/{id}/retry", UUID.randomUUID())
                .header("Authorization", "Bearer " + empToken))
            .andExpect(status().isForbidden());
    }

    @Test
    void pmCanFilterAuditLogsAndSecretsAreRedactedRecursively() throws Exception {
        ensureBootstrapped();
        UUID sensitiveAuditId = UUID.randomUUID();
        jdbcTemplate.update(
            """
            INSERT INTO audit_logs (id, project_id, actor_user_id, actor_email, action, target_type, target_id, correlation_id, metadata, created_at)
            VALUES (?, ?, NULL, 'system@promanage.test', 'SENSITIVE_TEST', 'TEST', 't1', 'corr-1', ?::jsonb, now())
            """,
            sensitiveAuditId,
            projectId,
            objectMapper.writeValueAsString(Map.of(
                "Password", "plain-pw",
                "teamName", "Core",
                "nested", Map.of("api_Key", "k123", "encryptedMaterial", "enc-xyz"),
                "items", List.of(
                    Map.of("AccessToken", "tok-1", "label", "keep"),
                    Map.of("webhookSecret", "whsec-2")
                )
            ))
        );

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                .param("action", "SENSITIVE_TEST")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].metadata.Password").value("[REDACTED]"))
            .andExpect(jsonPath("$.items[0].metadata.teamName").value("Core"))
            .andExpect(jsonPath("$.items[0].metadata.nested.api_Key").value("[REDACTED]"))
            .andExpect(jsonPath("$.items[0].metadata.nested.encryptedMaterial").value("[REDACTED]"))
            .andExpect(jsonPath("$.items[0].metadata.items[0].AccessToken").value("[REDACTED]"))
            .andExpect(jsonPath("$.items[0].metadata.items[0].label").value("keep"))
            .andExpect(jsonPath("$.items[0].metadata.items[1].webhookSecret").value("[REDACTED]"));
    }

    @Test
    void dlqRetryTransitionsDeadToDoneAndConcurrentRetryReturns409() throws Exception {
        ensureBootstrapped();
        UUID eventId = outboxPublisher.enqueue(
            projectId,
            "TEAM",
            UUID.randomUUID().toString(),
            "team:dlq-test",
            OutboxEventType.TEAM_CREATED,
            Map.of("name", "DLQ Team")
        );
        jdbcTemplate.update(
            "UPDATE outbox_events SET status = 'DEAD', attempts = max_attempts, last_error = 'Simulated fault' WHERE id = ?",
            eventId
        );

        mockMvc.perform(get("/api/v1/admin/outbox/dead").header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].id").value(eventId.toString()))
            .andExpect(jsonPath("$.items[0].lastError").value("Simulated fault"));

        mockMvc.perform(get("/api/v1/admin/outbox/dlq/summary").header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deadPostgresCount").value(1))
            .andExpect(jsonPath("$.dlqStreamNote").isNotEmpty());

        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Integer> f1 = pool.submit(() -> {
                gate.await();
                return mockMvc.perform(post("/api/v1/admin/outbox/{id}/retry", eventId)
                        .header("Authorization", "Bearer " + pmToken))
                    .andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                gate.await();
                return mockMvc.perform(post("/api/v1/admin/outbox/{id}/retry", eventId)
                        .header("Authorization", "Bearer " + pmToken))
                    .andReturn().getResponse().getStatus();
            });
            gate.countDown();
            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(204, 409);
        }

        drainOutbox();
        String finalStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM outbox_events WHERE id = ?",
            String.class,
            eventId
        );
        assertThat(finalStatus).isEqualTo("DONE");

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                .param("action", "OUTBOX_EVENT_RETRIED")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void auditLogsFilterByActorEmailAndTargetId() throws Exception {
        ensureBootstrapped();
        String targetA = UUID.randomUUID().toString();
        String targetB = UUID.randomUUID().toString();
        jdbcTemplate.update(
            """
            INSERT INTO audit_logs (id, project_id, actor_user_id, actor_email, action, target_type, target_id, metadata)
            VALUES (?::uuid, NULL, NULL, 'alice.filter@promanage.test', 'FILTER_TEST', 'TASK', ?, '{}'::jsonb),
                   (?::uuid, NULL, NULL, 'bob.other@promanage.test', 'FILTER_TEST', 'TASK', ?, '{}'::jsonb)
            """,
            UUID.randomUUID().toString(), targetA,
            UUID.randomUUID().toString(), targetB
        );

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                .param("actorEmail", "ALICE.FILTER")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].targetId").value(targetA));

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                .param("targetId", targetB)
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].actorEmail").value("bob.other@promanage.test"));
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
}
