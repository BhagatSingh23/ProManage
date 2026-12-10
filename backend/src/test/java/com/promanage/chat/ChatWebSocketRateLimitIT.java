package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.chat.ChatWebSocketIT.TestWsClient;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class ChatWebSocketRateLimitIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("chatwsrl");
    private static final String PM_EMAIL = "pm-wsrl@promanage.test";
    private static final String PUBSUB_PREFIX = "promanage:test:" + UUID.randomUUID().toString().substring(0, 8) + ":wsrl";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Rate Limit");
        registry.add("app.chat.ws.pubsub-prefix", () -> PUBSUB_PREFIX);
        registry.add("app.chat.rate-limit.max-messages", () -> 4);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private ChatRoomRepository chatRoomRepository;

    @Autowired
    private CapturingEmailSender emailSender;

    @Test
    void sendRateLimitIsSharedAcrossRestAndWebSocket() throws Exception {
        drainOutbox();
        String pmActivation = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", pmActivation,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", PM_EMAIL,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        String pmToken = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("accessToken").asText();

        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "RL Proj", "slug", "rl-proj"))))
            .andExpect(status().isCreated());
        drainOutbox();

        MvcResult teamRes = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "RL Team", "slug", "rl-team"))))
            .andExpect(status().isCreated())
            .andReturn();
        UUID teamId = UUID.fromString(objectMapper.readTree(teamRes.getResponse().getContentAsString()).get("id").asText());
        drainOutbox();

        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();

        // 3 sends via REST
        for (int i = 1; i <= 3; i++) {
            mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                    .header("Authorization", "Bearer " + pmToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("body", "REST msg " + i))))
                .andExpect(status().isCreated());
        }

        // 4th send via WS succeeds, 5th send via WS hits shared rate limit (429)
        MvcResult ticketRes = mockMvc.perform(post("/api/v1/ws/ticket")
                .header("Authorization", "Bearer " + pmToken))
            .andExpect(status().isOk())
            .andReturn();
        String ticket = objectMapper.readTree(ticketRes.getResponse().getContentAsString()).get("ticket").asText();

        try (TestWsClient ws = TestWsClient.connectRaw(port, objectMapper)) {
            ws.send("auth", Map.of("ticket", ticket));
            ws.awaitType("auth.ok", 3);

            ws.send("message.send", Map.of("roomId", roomId.toString(), "body", "WS msg 4"));
            JsonNode ack = ws.awaitType("ack", 3);
            assertThat(ack.get("payload").get("seq").asLong()).isGreaterThan(0);

            ws.send("message.send", Map.of("roomId", roomId.toString(), "body", "WS msg 5 over limit"));
            JsonNode err = ws.awaitType("error", 3);
            assertThat(err.get("payload").get("status").asInt()).isEqualTo(429);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("TOO_MANY_REQUESTS");
        }

        // REST is also rate-limited for the same user
        mockMvc.perform(post("/api/v1/chats/{roomId}/messages", roomId)
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("body", "REST msg 6 over limit"))))
            .andExpect(status().isTooManyRequests());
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
