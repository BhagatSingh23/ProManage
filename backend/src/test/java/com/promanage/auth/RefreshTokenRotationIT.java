package com.promanage.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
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
class RefreshTokenRotationIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("refresh");
    private static final String PM_EMAIL = "pm-refresh@promanage.test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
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
    private TokenCodec tokenCodec;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentRefreshWithinGraceWindowDoesNotRevokeFamilyWhileLateReuseRevokesFamily() throws Exception {
        outboxDispatcher.dispatchBatch();
        String activationToken = emailSender.latestTokenFor(PM_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", activationToken,
                    "password", "StrongPass123!"
                ))))
            .andExpect(status().isOk());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", PM_EMAIL,
                    "password", "StrongPass123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        String t1 = objectMapper.readTree(loginResult.getResponse().getContentAsString())
            .get("refreshToken").asText();

        // Concurrent refresh with T1: 5 threads simultaneously
        int threads = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<MvcResult> task = () -> {
                ready.countDown();
                go.await();
                return mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", t1))))
                    .andReturn();
            };
            futures.add(pool.submit(task));
        }
        ready.await();
        go.countDown();

        List<String> wonTokens = new ArrayList<>();
        int unauthorizedCount = 0;
        for (Future<MvcResult> f : futures) {
            MvcResult res = f.get();
            int code = res.getResponse().getStatus();
            if (code == 200) {
                JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
                wonTokens.add(json.get("refreshToken").asText());
            } else {
                assertThat(code).isEqualTo(401);
                unauthorizedCount++;
            }
        }
        pool.shutdown();

        assertThat(wonTokens).hasSize(1);
        assertThat(unauthorizedCount).isEqualTo(threads - 1);

        // Family was NOT revoked during the 10s grace window, so T2 must still refresh cleanly -> T3
        String t2 = wonTokens.getFirst();
        MvcResult t2Result = mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", t2))))
            .andExpect(status().isOk())
            .andReturn();
        String t3 = objectMapper.readTree(t2Result.getResponse().getContentAsString())
            .get("refreshToken").asText();

        // Simulate T2 having been used 20 seconds ago (outside the 10s grace window), then replayed
        jdbcTemplate.update(
            "UPDATE refresh_tokens SET used_at = ? WHERE token_hash = ?",
            Timestamp.from(Instant.now().minusSeconds(20)),
            tokenCodec.sha256Hex(t2)
        );

        // Replaying T2 after grace window returns 401 and revokes the entire token family
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", t2))))
            .andExpect(status().isUnauthorized());

        // T3 in the same family must now be rejected because the family was revoked
        mockMvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("refreshToken", t3))))
            .andExpect(status().isUnauthorized());
    }
}
