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
    private CapturingEmailSender emailSender;

    @Autowired
    private InMemoryLoginRateLimiter rateLimiter;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        rateLimiter.reset();
    }

    @Test
    void fullAuthLifecycleActivationSingleUseResetRevokesSessionsAndUniformErrors() throws Exception {
        // 1) Before activation, login returns uniform 401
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

        // 2) Dispatch outbox to generate and send activation token
        outboxDispatcher.dispatchBatch();
        String activationToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();

        // Activate PM account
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

        // Single-use: replaying same activation token must fail
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activationToken,
                    "password", "AnotherPass123!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-activation-token"));

        // Wrong password returns same uniform 401 detail
        String wrongPassBody = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "WrongPass!"))))
            .andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        assertThat(objectMapper.readTree(wrongPassBody).get("detail").asText())
            .isEqualTo(unknownError.get("detail").asText());

        // 3) Login succeeds & /me returns user info
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", PM_EMAIL, "password", "InitialPass123!"))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.refreshToken").isNotEmpty())
            .andReturn();
        JsonNode loginJson = objectMapper.readTree(loginResult.getResponse().getContentAsString());
        String accessToken = loginJson.get("accessToken").asText();
        String refreshTokenBeforeReset = loginJson.get("refreshToken").asText();

        mockMvc.perform(get("/api/v1/auth/me")
                .header("Authorization", "Bearer " + accessToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value(PM_EMAIL))
            .andExpect(jsonPath("$.fullName").value("Alice PM"));

        // 4) Password reset request always returns 202 (even for unknown email) and enqueues nothing for unknown email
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

        // Confirm password reset
        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", resetToken,
                    "newPassword", "ResetPass456!"
                ))))
            .andExpect(status().isOk());

        // Single-use reset token cannot be reused
        mockMvc.perform(post("/api/v1/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", resetToken,
                    "newPassword", "ResetPass789!"
                ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.type").value("https://promanage.dev/problems/invalid-reset-token"));

        // Prior refresh session MUST be revoked by password reset
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", refreshTokenBeforeReset))))
            .andExpect(status().isUnauthorized());

        // Old password fails, new password succeeds, and logout revokes family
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
    void expiredActivationAndResetTokensAreRejectedAndLoginIsRateLimited() throws Exception {
        // Seed an expired activation token and an expired reset token directly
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

        // Login rate limit (max-attempts=6 configured for this class)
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
}
