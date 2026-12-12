package com.promanage.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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

/**
 * The auth, ticket, webhook and presign flows must never write a credential to the log.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class LogRedactionIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("logredact");
    private static final String PM_EMAIL = "pm-logredact@promanage.test";
    private static final String PASSWORD = "PmStrongPass123!";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Log Redaction");
        // DEBUG for application classes so the flow actually emits log events that can
        // be checked; production keeps INFO.
        registry.add("logging.level.com.promanage", () -> "DEBUG");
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

    @Test
    void authTicketAndWebhookSecretsNeverAppearInLogs() throws Exception {
        drainOutbox();
        String activation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", activation, "password", PASSWORD))))
            .andReturn();
        drainOutbox();

        MvcResult projectResult = mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + login("PmStrongPass123!", activation))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Log Redaction",
                    "slug", "log-redaction"
                ))))
            .andReturn();
        assertThat(projectResult.getResponse().getStatus())
            .as(projectResult.getResponse().getContentAsString())
            .isEqualTo(201);
        drainOutbox();

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", PASSWORD))))
            .andReturn();
        JsonNode login = objectMapper.readTree(loginResult.getResponse().getContentAsString());
        String accessToken = login.get("accessToken").asText();
        String refreshToken = login.get("refreshToken").asText();

        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            // Control event: proves the appender captures what the application logs.
            LoggerFactory.getLogger(LogRedactionIT.class).info("redaction-capture-marker");
            MvcResult ticketResult = mockMvc.perform(post("/api/v1/ws/ticket")
                    .header("Authorization", "Bearer " + accessToken))
                .andReturn();
            String ticket = objectMapper.readTree(ticketResult.getResponse().getContentAsString())
                .get("ticket").asText();

            MvcResult connectionResult = mockMvc.perform(post("/api/v1/github/connections")
                    .header("Authorization", "Bearer " + accessToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("name", "Redaction Connection"))))
                .andReturn();
            JsonNode connection = objectMapper.readTree(connectionResult.getResponse().getContentAsString());
            String connectionId = connection.get("connection").get("id").asText();
            String webhookSecret = connection.get("secret").asText();

            mockMvc.perform(post("/api/v1/github/webhooks/{connectionId}", connectionId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-GitHub-Event", "push")
                    .header("X-GitHub-Delivery", "redaction-test-delivery")
                    .header("X-Hub-Signature-256", "sha256=deadbeef")
                    .content("{\"ref\":\"refs/heads/main\"}"))
                .andReturn();

            // Refresh rotation also generates a new token pair.
            MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken))))
                .andReturn();
            assertThat(refreshResult.getResponse().getStatus()).isEqualTo(200);

            String log = appender.list.stream()
                .map(event -> event.getFormattedMessage() + " " + java.util.Arrays.toString(event.getArgumentArray()))
                .reduce("", (a, b) -> a + "\n" + b);

            assertThat(log).doesNotContain(PASSWORD);
            assertThat(log).doesNotContain(accessToken);
            assertThat(log).doesNotContain(refreshToken);
            assertThat(log).doesNotContain(ticket);
            assertThat(log).doesNotContain(webhookSecret);
            assertThat(log).doesNotContain("deadbeef");
            assertThat(log).contains("redaction-capture-marker");
        } finally {
            root.detachAppender(appender);
        }
        assertThat(appender.list).isNotEmpty();
    }

    private String login(String password, String ignoredActivationToken) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", password))))
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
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
}
