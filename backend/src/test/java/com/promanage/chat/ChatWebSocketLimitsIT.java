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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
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
class ChatWebSocketLimitsIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("chatwslim");
    private static final String PM_EMAIL = "pm-wslim@promanage.test";
    private static final String PUBSUB_PREFIX = "promanage:test:" + UUID.randomUUID().toString().substring(0, 8) + ":wslim";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM WS Limits");
        registry.add("spring.task.scheduling.enabled", () -> "true");
        registry.add("app.outbox.poll-interval", () -> "1h");
        registry.add("app.outbox.redis.consumer-poll-interval", () -> "1h");
        registry.add("app.outbox.redis.published-sweep-interval", () -> "1h");
        registry.add("app.chat.reconcile-sweep-interval", () -> "1h");
        registry.add("app.chat.ws.pubsub-prefix", () -> PUBSUB_PREFIX);
        registry.add("app.chat.ws.auth-timeout", () -> "400ms");
        registry.add("app.chat.ws.ticket-ttl", () -> "500ms");
        registry.add("app.chat.ws.idle-timeout", () -> "1200ms");
        registry.add("app.chat.ws.heartbeat-interval", () -> "250ms");
        registry.add("app.chat.ws.revalidation-interval", () -> "1h");
        registry.add("app.chat.ws.send-time-limit", () -> "50ms");
        registry.add("app.chat.ws.send-buffer-size-limit", () -> 4096);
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
    private ChatRealtimePublisher realtimePublisher;

    @Autowired
    private ChatWebSocketSessionRegistry sessionRegistry;

    @Autowired
    private CapturingEmailSender emailSender;

    private static String pmToken;

    private void ensureProjectBootstrapped() throws Exception {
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
        pmToken = login(PM_EMAIL);

        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "ProManage WS Limits",
                    "slug", "promanage-ws-limits"
                ))))
            .andExpect(status().isCreated());
        drainOutbox();
    }

    @Test
    void authTimeoutAndIdleTimeoutCloseSessionsCleanly() throws Exception {
        ensureProjectBootstrapped();

        // 1) Auth timeout (400ms): connect without sending auth frame -> server closes with 4401
        try (TestWsClient unauth = TestWsClient.connectRaw(port, objectMapper)) {
            JsonNode err = unauth.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("AUTH_TIMEOUT");
            assertThat(unauth.awaitCloseCode(3)).isEqualTo(4401);
        }

        // 2) Idle timeout (700ms): authenticate and stay silent -> server closes with 4008
        String ticket = issueTicket(pmToken);
        try (TestWsClient idle = TestWsClient.connectRaw(port, objectMapper)) {
            idle.send("auth", Map.of("ticket", ticket));
            idle.awaitType("auth.ok", 3);

            JsonNode err = idle.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("IDLE_TIMEOUT");
            assertThat(idle.awaitCloseCode(3)).isEqualTo(4008);
        }
    }

    @Test
    void slowConsumerBufferOverflowDisconnectsStalledClientWithoutBlockingHealthyPeers() throws Exception {
        ensureProjectBootstrapped();

        UUID teamId = createTeam("SlowTeam " + UUID.randomUUID().toString().substring(0, 6));
        UUID healthyTeamId = createTeam("HealthyTeam " + UUID.randomUUID().toString().substring(0, 6));
        drainOutbox();
        UUID roomId = chatRoomRepository.findByTeamId(teamId).orElseThrow().getId();
        UUID healthyRoomId = chatRoomRepository.findByTeamId(healthyTeamId).orElseThrow().getId();

        // Raw TCP WebSocket client that authenticates + subscribes, then stops reading TCP bytes cleanly
        String slowTicket = issueTicket(pmToken);
        try (Socket stalledTcp = new Socket("127.0.0.1", port);
             TestWsClient healthyWs = TestWsClient.connectRaw(port, objectMapper)) {

            stalledTcp.setReceiveBufferSize(1024);
            stalledTcp.setSoTimeout(2000);
            OutputStream out = stalledTcp.getOutputStream();
            InputStream in = stalledTcp.getInputStream();

            String wsKey = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
            String upgrade = "GET /ws/chat HTTP/1.1\r\n"
                + "Host: localhost:" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(upgrade.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            // Read only the 101 HTTP response headers so upgrade finishes cleanly, then stall reads completely
            StringBuilder respBuf = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                respBuf.append((char) b);
                if (respBuf.toString().endsWith("\r\n\r\n")) {
                    break;
                }
            }
            assertThat(respBuf.toString()).contains("101");

            out.write(maskedTextFrame(objectMapper.writeValueAsString(Map.of(
                "type", "auth", "id", "a1", "payload", Map.of("ticket", slowTicket)
            ))));
            out.write(maskedTextFrame(objectMapper.writeValueAsString(Map.of(
                "type", "room.sync", "id", "s1", "payload", Map.of("roomId", roomId.toString())
            ))));
            out.flush();

            healthyWs.send("auth", Map.of("ticket", issueTicket(pmToken)));
            healthyWs.awaitType("auth.ok", 3);
            healthyWs.send("room.sync", Map.of("roomId", healthyRoomId.toString()));
            healthyWs.awaitType("room.synced", 3);

            long authDeadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < authDeadline && sessionRegistry.activeAuthenticatedCount() < 2) {
                Thread.sleep(25L);
            }
            int sessionsBeforeFlood = sessionRegistry.activeAuthenticatedCount();
            assertThat(sessionsBeforeFlood).isGreaterThanOrEqualTo(2);

            // Rapidly flood roomId with 2KB payloads via Redis pub/sub until stalled TCP window backs up and drops stalledTcp
            String largePayload = "z".repeat(2048);
            for (int i = 0; i < 600 && sessionRegistry.activeAuthenticatedCount() >= sessionsBeforeFlood; i++) {
                realtimePublisher.publishRoomEnvelope(roomId, "message.new", Map.of(
                    "roomId", roomId.toString(),
                    "body", largePayload + "-" + i
                ));
            }

            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline
                && sessionRegistry.activeAuthenticatedCount() >= sessionsBeforeFlood) {
                Thread.sleep(50L);
            }
            assertThat(sessionRegistry.activeAuthenticatedCount()).isLessThan(sessionsBeforeFlood);

            // Healthy socket on healthyRoomId remained connected and still receives new events
            healthyWs.send("ping", Map.of());
            healthyWs.awaitType("pong", 3);
            realtimePublisher.publishRoomEnvelope(healthyRoomId, "message.new", Map.of(
                "roomId", healthyRoomId.toString(),
                "body", "Healthy still alive"
            ));
            JsonNode alive = healthyWs.awaitMessageWithBody("Healthy still alive", 5);
            assertThat(alive.get("payload").get("body").asText()).isEqualTo("Healthy still alive");
        }
    }

    @Test
    void expiredTicketIsRejectedAtAuth() throws Exception {
        ensureProjectBootstrapped();
        String ticket = issueTicket(pmToken);
        Thread.sleep(700);

        try (TestWsClient client = TestWsClient.connectRaw(port, objectMapper)) {
            client.send("auth", Map.of("ticket", ticket));
            JsonNode err = client.awaitType("error", 3);
            assertThat(err.get("payload").get("code").asText()).isEqualTo("UNAUTHORIZED");
            assertThat(client.awaitCloseCode(3)).isEqualTo(4401);
        }
    }

    private static byte[] maskedTextFrame(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        int len = data.length;
        int headerLen = len < 126 ? 2 : 4;
        byte[] frame = new byte[headerLen + 4 + len];
        frame[0] = (byte) 0x81;
        if (len < 126) {
            frame[1] = (byte) (0x80 | len);
        } else {
            frame[1] = (byte) (0x80 | 126);
            frame[2] = (byte) ((len >> 8) & 0xFF);
            frame[3] = (byte) (len & 0xFF);
        }
        System.arraycopy(mask, 0, frame, headerLen, 4);
        for (int i = 0; i < len; i++) {
            frame[headerLen + 4 + i] = (byte) (data[i] ^ mask[i % 4]);
        }
        return frame;
    }

    private String issueTicket(String jwt) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/ws/ticket")
                .header("Authorization", "Bearer " + jwt))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("ticket").asText();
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

    private String login(String email) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "password", "PmStrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private UUID createTeam(String name) throws Exception {
        String slug = name.toLowerCase().replace(" ", "-");
        MvcResult res = mockMvc.perform(post("/api/v1/teams")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", name, "slug", slug))))
            .andExpect(status().isCreated())
            .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }
}
