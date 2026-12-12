package com.promanage.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import com.promanage.user.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AuthLifecycleIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("auth");
    private static final String PM_EMAIL = "pm-auth@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.security.login-rate-limit.max-attempts", () -> 6);
        registry.add("app.security.login-rate-limit.window", () -> "1m");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OutboxDispatcher outboxDispatcher;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private CapturingEmailSender emailSender;

    @Autowired
    private RedisLoginRateLimiter rateLimiter;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        rateLimiter.reset();
    }

    @Test
    @Order(1)
    void bootstrapPmActivationWorksAndTokenIsSingleUse() throws Exception {
        String pendingLoginBody = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "Str0ngPass!"))))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        JsonNode pendingError = objectMapper.readTree(pendingLoginBody);

        String unknownLoginBody = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", "nobody@promanage.test", "password", "Str0ngPass!"))))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        JsonNode unknownError = objectMapper.readTree(unknownLoginBody);
        assertThat(pendingError.get("detail").asText()).isEqualTo(unknownError.get("detail").asText());
        assertThat(pendingError.get("type").asText()).isEqualTo(unknownError.get("type").asText());

        outboxDispatcher.dispatchBatch();
        String activationToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();

        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activationToken,
                    "password", "InitialPass123!",
                    "fullName", "Alice PM"
                ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user.status").value("ACTIVE"))
            .andExpect(jsonPath("$.user.globalRole").value("PM"));

        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activationToken,
                    "password", "AnotherPass123!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-activation-token"));
    }

    @Test
    @Order(2)
    void loginReturnsUniform401OnWrongPasswordAndSucceedsWithValidCredentials() throws Exception {
        ensurePmActivated();
        String unknownBody = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", "nobody2@promanage.test", "password", "Str0ngPass!"))))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();

        String wrongPassBody = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "WrongPass!"))))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(wrongPassBody).get("detail").asText())
            .isEqualTo(objectMapper.readTree(unknownBody).get("detail").asText());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "InitialPass123!"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.refreshToken").isNotEmpty())
            .andReturn();
        String accessToken = objectMapper.readTree(loginResult.getResponse().getContentAsString())
            .get("accessToken").asText();

        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value(PM_EMAIL))
            .andExpect(jsonPath("$.fullName").value("Alice PM"));
    }

    @Test
    @Order(3)
    void passwordResetUpdatesPasswordRevokesSessionsAndLogoutRevokesRefreshFamily() throws Exception {
        ensurePmActivated();
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "InitialPass123!"))))
            .andExpect(status().isOk())
            .andReturn();
        String refreshTokenBeforeReset = objectMapper.readTree(loginResult.getResponse().getContentAsString())
            .get("refreshToken").asText();

        int outboxBeforeUnknown = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'PASSWORD_RESET_EMAIL'",
            Integer.class
        );
        mockMvc.perform(post("/api/v1/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", "unknown@promanage.test"))))
            .andExpect(status().isAccepted());
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE event_type = 'PASSWORD_RESET_EMAIL'",
            Integer.class
        )).isEqualTo(outboxBeforeUnknown);
        assertThat(emailSender.latestTokenFor("unknown@promanage.test")).isEmpty();

        mockMvc.perform(post("/api/v1/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL))))
            .andExpect(status().isAccepted());

        String resetPayload = jdbcTemplate.queryForObject(
            "SELECT payload::text FROM outbox_events WHERE event_type = 'PASSWORD_RESET_EMAIL' LIMIT 1",
            String.class
        );
        JsonNode resetPayloadNode = objectMapper.readTree(resetPayload);
        assertThat(resetPayloadNode.size()).isEqualTo(1);
        assertThat(resetPayloadNode.has("userId")).isTrue();

        outboxDispatcher.dispatchBatch();
        String resetToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();

        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", resetToken,
                    "newPassword", "ResetPass456!"
                ))))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", resetToken,
                    "newPassword", "ResetPass789!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-reset-token"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshTokenBeforeReset))))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "InitialPass123!"))))
            .andExpect(status().isUnauthorized());

        MvcResult newLogin = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "ResetPass456!"))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode newLoginJson = objectMapper.readTree(newLogin.getResponse().getContentAsString());

        mockMvc.perform(post("/api/v1/auth/logout")
                .header("Authorization", "Bearer " + newLoginJson.get("accessToken").asText())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", newLoginJson.get("refreshToken").asText()))))
            .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", newLoginJson.get("refreshToken").asText()))))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void expiredActivationTokenIsRejected() throws Exception {
        UUID pendingId = UUID.randomUUID();
        String expiredActToken = "expired-activation-token-value-123456";
        String expiredActHash = new TokenCodec().sha256Hex(expiredActToken);
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, global_role, status, activation_token_hash, activation_token_expires_at)
            VALUES (?, 'expired-act@promanage.test', 'Expired User', 'EMPLOYEE', 'PENDING_ACTIVATION', ?, ?)
            """,
            pendingId,
            expiredActHash,
            Timestamp.from(Instant.now().minusSeconds(60))
        );

        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", expiredActToken, "password", "ValidPass123!"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-activation-token"));
    }

    @Test
    void expiredPasswordResetTokenIsRejected() throws Exception {
        UUID activeId = UUID.randomUUID();
        String expiredResetToken = "expired-reset-token-value-123456";
        String expiredResetHash = new TokenCodec().sha256Hex(expiredResetToken);
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, password_hash, global_role, status, password_reset_token_hash, password_reset_token_expires_at)
            VALUES (?, 'expired-reset@promanage.test', 'Active User', 'dummy-hash', 'EMPLOYEE', 'ACTIVE', ?, ?)
            """,
            activeId,
            expiredResetHash,
            Timestamp.from(Instant.now().minusSeconds(60))
        );

        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", expiredResetToken, "newPassword", "ValidPass123!"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-reset-token"));
    }

    @Test
    void loginRateLimiterReturns429WithRetryAfter() throws Exception {
        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                    .header("X-Forwarded-For", "203.0.113.55")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("email", "ratelimit@promanage.test", "password", "bad"))))
                .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/login")
                .header("X-Forwarded-For", "203.0.113.55")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", "ratelimit@promanage.test", "password", "bad"))))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().exists("Retry-After"))
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/rate-limit-exceeded"));
    }

    private void ensurePmActivated() throws Exception {
        Integer active = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM users WHERE email = ? AND status = 'ACTIVE'",
            Integer.class,
            PM_EMAIL
        );
        if (active != null && active > 0) {
            return;
        }
        outboxDispatcher.dispatchBatch();
        String activationToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activationToken,
                    "password", "InitialPass123!",
                    "fullName", "Alice PM"
                ))))
            .andExpect(status().isOk());
    }

    @Test
    void secondPasswordResetRequestOverwritesFirstToken() throws Exception {
        UUID userId = UUID.randomUUID();
        String email = "overwrite-reset@promanage.test";
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, password_hash, global_role, status)
            VALUES (?, ?, 'Overwrite User', 'dummy-hash', 'EMPLOYEE', 'ACTIVE')
            """,
            userId,
            email
        );

        mockMvc.perform(post("/api/v1/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email))))
            .andExpect(status().isAccepted());
        outboxDispatcher.dispatchBatch();
        String firstToken = emailSender.latestTokenFor(email).orElseThrow();

        mockMvc.perform(post("/api/v1/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email))))
            .andExpect(status().isAccepted());
        outboxDispatcher.dispatchBatch();
        String secondToken = emailSender.latestTokenFor(email).orElseThrow();
        assertThat(secondToken).isNotEqualTo(firstToken);

        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", firstToken, "newPassword", "NewStrongPass123!"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-reset-token"));

        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("token", secondToken, "newPassword", "NewStrongPass123!"))))
            .andExpect(status().isOk());
    }

    @Test
    void changePasswordValidatesCurrentAndRevokesAllTokens() throws Exception {
        String email = "changepw-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test";
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, password_hash, global_role, status)
            VALUES (?, ?, 'Change Pw User', ?, 'EMPLOYEE', 'ACTIVE')
            """,
            UUID.randomUUID(),
            email,
            passwordEncoder.encode("InitialPass123!")
        );
        String loginRes = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "password", "InitialPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        JsonNode tokens = objectMapper.readTree(loginRes);
        String accessToken = tokens.get("accessToken").asText();
        String refreshToken = tokens.get("refreshToken").asText();

        mockMvc.perform(post("/api/v1/auth/change-password")
                .header("Authorization", "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "currentPassword", "WrongPass123!",
                    "newPassword", "RotatedPass123!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-current-password"));

        mockMvc.perform(post("/api/v1/auth/change-password")
                .header("Authorization", "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "currentPassword", "InitialPass123!",
                    "newPassword", "RotatedPass123!"
                ))))
            .andExpect(status().isOk());

        // Old refresh token is revoked
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshToken))))
            .andExpect(status().isUnauthorized());

        // New password works
        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", email,
                    "password", "RotatedPass123!"
                ))))
            .andExpect(status().isOk());
    }

    @Test
    void logoutAllRevokesAllRefreshTokensForUser() throws Exception {
        String email = "logoutall-" + UUID.randomUUID().toString().substring(0, 6) + "@promanage.test";
        jdbcTemplate.update(
            """
            INSERT INTO users (id, email, full_name, password_hash, global_role, status)
            VALUES (?, ?, 'Logout All User', ?, 'EMPLOYEE', 'ACTIVE')
            """,
            UUID.randomUUID(),
            email,
            passwordEncoder.encode("InitialPass123!")
        );
        JsonNode session1 = objectMapper.readTree(mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", "InitialPass123!"))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());
        JsonNode session2 = objectMapper.readTree(mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", "InitialPass123!"))))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString());

        mockMvc.perform(post("/api/v1/auth/logout-all")
                .header("Authorization", "Bearer " + session1.get("accessToken").asText()))
            .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", session1.get("refreshToken").asText()))))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", session2.get("refreshToken").asText()))))
            .andExpect(status().isUnauthorized());
    }
}
