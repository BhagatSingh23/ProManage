package com.promanage.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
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

/**
 * Rate limits are applied to the public and expensive endpoints, not only to login.
 * The limits are lowered here so the test does not need to send many requests.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PublicEndpointRateLimitIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("ratelimit");
    private static final String PM_EMAIL = "pm-ratelimit@promanage.test";
    /** Valid shape so the request reaches the controller and the rate limiter. */
    private static final String REFRESH_BODY = "{\"refreshToken\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\"}";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Rate Limit");
        registry.add("app.security.endpoint-rate-limits.refresh.max", () -> 2);
        registry.add("app.security.endpoint-rate-limits.ws-ticket.max", () -> 2);
        registry.add("app.security.endpoint-rate-limit-key-prefix", () ->
            "promanage:test:" + UUID.randomUUID().toString().substring(0, 8) + ":ratelimit:");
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

    private static String pmToken;

    @Test
    @Order(1)
    void anonymousRefreshIsLimitedPerClient() throws Exception {
        int first = refreshStatus();
        int second = refreshStatus();
        MvcResult third = mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(REFRESH_BODY))
            .andReturn();

        assertThat(first).isNotEqualTo(429);
        assertThat(second).isNotEqualTo(429);
        assertThat(third.getResponse().getStatus()).isEqualTo(429);
        assertThat(third.getResponse().getHeader("Retry-After")).isNotBlank();
    }

    @Test
    @Order(2)
    void ticketIssuingIsLimitedPerUser() throws Exception {
        bootstrapPm();
        assertThat(ticketStatus()).isEqualTo(200);
        assertThat(ticketStatus()).isEqualTo(200);
        assertThat(ticketStatus()).isEqualTo(429);
    }

    private int refreshStatus() throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(REFRESH_BODY))
            .andReturn()
            .getResponse()
            .getStatus();
    }

    private int ticketStatus() throws Exception {
        return mockMvc.perform(post("/api/v1/ws/ticket")
                .header("Authorization", "Bearer " + pmToken))
            .andReturn()
            .getResponse()
            .getStatus();
    }

    private void bootstrapPm() throws Exception {
        if (pmToken != null) {
            return;
        }
        drainOutbox();
        String activation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activation,
                    "password", "PmStrongPass123!"
                ))))
            .andReturn();
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", PM_EMAIL,
                    "password", "PmStrongPass123!"
                ))))
            .andReturn();
        pmToken = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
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
