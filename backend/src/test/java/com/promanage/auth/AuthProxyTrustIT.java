package com.promanage.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.support.IntegrationTestSupport;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class AuthProxyTrustIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("proxytrust");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> "pm-proxy@promanage.test");
        registry.add("app.bootstrap.pm-full-name", () -> "PM Proxy");
        registry.add("app.security.login-rate-limit.max-attempts", () -> 2);
        registry.add("app.security.login-rate-limit.window", () -> "30s");
        registry.add("app.security.trusted-proxies[0]", () -> "10.10.0.0/24");
        registry.add("app.security.trusted-proxies[1]", () -> "192.168.50.10");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RedisLoginRateLimiter rateLimiter;

    @BeforeEach
    void resetLimiter() {
        rateLimiter.reset();
    }

    @Test
    void untrustedRemotePeerCannotBypassRateLimitWithForgedXForwardedFor() throws Exception {
        String body = loginBody("forged@promanage.test");

        // Rotating forged X-Forwarded-For from untrusted peer 203.0.113.5 still hits the same bucket
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("203.0.113.5"); return req; })
                .header("X-Forwarded-For", "1.2.3.4")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("203.0.113.5"); return req; })
                .header("X-Forwarded-For", "5.6.7.8")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("203.0.113.5"); return req; })
                .header("X-Forwarded-For", "9.9.9.9")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isTooManyRequests());
    }

    @Test
    void trustedProxyResolvesClientAcrossMultiHopChainAndIsolatesClients() throws Exception {
        String body = loginBody("trusted@promanage.test");

        // Multi-hop: client 198.51.100.42 -> trusted proxy 192.168.50.10 -> trusted edge 10.10.0.5
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.5"); return req; })
                .header("X-Forwarded-For", "198.51.100.42, 192.168.50.10")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        // Equivalent request arriving via another trusted proxy 10.10.0.6 shares the same client identity
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.6"); return req; })
                .header("X-Forwarded-For", "198.51.100.42")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.5"); return req; })
                .header("X-Forwarded-For", "198.51.100.42, 192.168.50.10")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isTooManyRequests());

        // Different client behind the same trusted proxy has its own bucket
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.5"); return req; })
                .header("X-Forwarded-For", "198.51.100.99")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void trustedProxyWithMalformedOrMissingForwardedHeaderFallsBackToRemoteAddr() throws Exception {
        String body = loginBody("malformed@promanage.test");

        // Malformed values fall back to remoteAddr 10.10.0.77
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.77"); return req; })
                .header("X-Forwarded-For", "evil.attacker.local")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        // No X-Forwarded-For header from the same peer shares 10.10.0.77 bucket
        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.77"); return req; })
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                .with(req -> { req.setRemoteAddr("10.10.0.77"); return req; })
                .header("X-Forwarded-For", "198.51.100.1, not-an-ip")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isTooManyRequests());
    }

    private String loginBody(String email) throws Exception {
        return objectMapper.writeValueAsString(Map.of("email", email, "password", "WrongPassword123!"));
    }
}
