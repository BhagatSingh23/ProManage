package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
class GithubRetentionIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("githubretention");
    private static final String PM_EMAIL = "pm-github-retention@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Retention");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.github.webhook.rate-limit.max-per-ip-per-minute", () -> 10000);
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
    private GithubRetentionService retentionService;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private org.springframework.data.mongodb.core.MongoTemplate mongoTemplate;

    @Test
    void payloadAndEventsExpireBeforeDedupeRows() throws Exception {
        String pmToken = bootstrap();
        MvcResult connectionRes = mockMvc.perform(post("/api/v1/github/connections")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Retention Connection"))))
            .andExpect(status().isCreated())
            .andReturn();
        JsonNode connection = objectMapper.readTree(connectionRes.getResponse().getContentAsString());
        UUID connectionId = UUID.fromString(connection.path("connection").path("id").asText());
        String secret = connection.path("secret").asText();

        String deliveryId = UUID.randomUUID().toString();
        byte[] body = """
            {"ref":"refs/heads/main","repository":{"id":818181,"full_name":"acme/retention"},
             "sender":{"login":"bhagat"},"commits":[{"id":"a"}]}
            """.getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(secret, body)))
            .andExpect(status().isAccepted());
        drainOutbox();

        assertThat(deliveryStatus(deliveryId)).isEqualTo("UNASSIGNED");
        assertThat(eventCount(deliveryId)).isEqualTo(1);
        assertThat(payloadOf(deliveryId)).isNotNull();

        Thread.sleep(20);
        GithubRetentionService.Result first = retentionService.purge(
            Duration.ofMillis(1),
            Duration.ofMillis(1),
            Duration.ofDays(90)
        );
        assertThat(first.payloadsPurged()).isEqualTo(1);
        assertThat(first.eventsDeleted()).isEqualTo(1);
        assertThat(first.deliveriesDeleted()).isZero();
        assertThat(payloadOf(deliveryId)).isNull();
        assertThat(eventCount(deliveryId)).isZero();
        assertThat(deliveryStatus(deliveryId)).isEqualTo("UNASSIGNED");

        Thread.sleep(20);
        GithubRetentionService.Result second = retentionService.purge(
            Duration.ofDays(90),
            Duration.ofDays(90),
            Duration.ofMillis(1)
        );
        assertThat(second.deliveriesDeleted()).isEqualTo(1);
        assertThat(deliveryCount(deliveryId)).isZero();

        mockMvc.perform(post("/api/v1/github/webhooks/{id}", connectionId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-GitHub-Delivery", deliveryId)
                .header("X-GitHub-Event", "push")
                .header("X-Hub-Signature-256", GithubWebhookSignature.signatureHeader(secret, body)))
            .andExpect(status().isAccepted());
        assertThat(deliveryCount(deliveryId)).isEqualTo(1);
    }

    private String bootstrap() throws Exception {
        drainOutbox();
        String activation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activation,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk());
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", PM_EMAIL,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        String token = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "ProManage GitHub Retention",
                    "slug", "promanage-github-retention"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
        return token;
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

    private String deliveryStatus(String deliveryId) {
        return jdbcTemplate.queryForObject(
            "SELECT status FROM github_deliveries WHERE delivery_id = ?",
            String.class,
            deliveryId
        );
    }

    private byte[] payloadOf(String deliveryId) {
        return jdbcTemplate.queryForObject(
            "SELECT raw_payload FROM github_deliveries WHERE delivery_id = ?",
            byte[].class,
            deliveryId
        );
    }

    private long deliveryCount(String deliveryId) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM github_deliveries WHERE delivery_id = ?",
            Long.class,
            deliveryId
        );
        return count == null ? 0L : count;
    }

    private long eventCount(String deliveryId) {
        return mongoTemplate.count(
            org.springframework.data.mongodb.core.query.Query.query(
                org.springframework.data.mongodb.core.query.Criteria.where("deliveryId").is(deliveryId)
            ),
            GithubActivityEventDocument.class
        );
    }
}
