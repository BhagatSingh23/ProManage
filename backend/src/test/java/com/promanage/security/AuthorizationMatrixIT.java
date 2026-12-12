package com.promanage.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxDispatcher;
import com.promanage.support.CapturingEmailSender;
import com.promanage.support.IntegrationTestSupport;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Endpoint-discovered authorization matrix.
 *
 * <p>Every REST mapping registered in {@link RequestMappingHandlerMapping} must
 * have a line in {@code authorization-matrix.tsv}. A new endpoint without a
 * declared expectation fails this test, so authorization cannot be forgotten
 * silently.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTestSupport.TestMailConfig.class)
class AuthorizationMatrixIT extends IntegrationTestSupport {

    private static final String DB_URL = createFreshDatabase("authmatrix");
    private static final String PM_EMAIL = "pm-authmatrix@promanage.test";
    private static final String ENGINEER_EMAIL = "eng-authmatrix@promanage.test";
    private static final String FIXED_ID = "11111111-1111-1111-1111-111111111111";

    /** The complete list of routes that must be reachable without a JWT. */
    private static final Set<String> EXPECTED_PUBLIC = Set.of(
        "POST /api/v1/auth/login",
        "POST /api/v1/auth/refresh",
        "POST /api/v1/auth/activate",
        "POST /api/v1/auth/password-reset/request",
        "POST /api/v1/auth/password-reset/confirm",
        "POST /api/v1/github/webhooks/{connectionId}"
    );

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registerDatabaseProperties(registry, DB_URL);
        registry.add("app.bootstrap.pm-email", () -> PM_EMAIL);
        registry.add("app.bootstrap.pm-full-name", () -> "PM Matrix");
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

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    private static String pmToken;
    private static String engineerToken;

    private record Expectation(String method, String pattern, String type) {
        String key() {
            return method + " " + pattern;
        }
    }

    @BeforeEach
    void bootstrap() throws Exception {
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
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        pmToken = login(PM_EMAIL, "PmStrongPass123!");

        mockMvc.perform(post("/api/v1/projects")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "Authorization Matrix",
                    "slug", "authorization-matrix"
                ))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated());
        drainOutbox();

        MvcResult invite = mockMvc.perform(post("/api/v1/users/invite")
                .header("Authorization", "Bearer " + pmToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "email", ENGINEER_EMAIL,
                    "fullName", "Matrix Engineer",
                    "jobTitle", "Engineer"
                ))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isCreated())
            .andReturn();
        assertThat(invite.getResponse().getStatus()).isEqualTo(201);
        drainOutbox();
        String engineerActivation = emailSender.latestTokenFor(ENGINEER_EMAIL).orElseThrow();
        mockMvc.perform(post("/api/v1/auth/activate")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "token", engineerActivation,
                    "password", "EmployeePass123!"
                ))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        engineerToken = login(ENGINEER_EMAIL, "EmployeePass123!");
    }

    @Test
    void everyRegisteredEndpointHasAnAuthorizationExpectation() throws Exception {
        Set<String> registered = registeredEndpoints();
        Set<String> declared = loadMatrix().stream()
            .map(Expectation::key)
            .collect(Collectors.toCollection(TreeSet::new));

        Set<String> missing = new TreeSet<>(registered);
        missing.removeAll(declared);
        Set<String> stale = new TreeSet<>(declared);
        stale.removeAll(registered);

        assertThat(missing)
            .as("endpoints with no declared authorization expectation (add them to authorization-matrix.tsv)")
            .isEmpty();
        assertThat(stale)
            .as("matrix rows that no longer match a registered endpoint")
            .isEmpty();
    }

    @Test
    void publicEndpointsAreAnExplicitAllowlist() throws Exception {
        Set<String> declaredPublic = loadMatrix().stream()
            .filter(e -> e.type().equals("PUBLIC"))
            .map(Expectation::key)
            .collect(Collectors.toCollection(TreeSet::new));
        assertThat(declaredPublic).isEqualTo(new TreeSet<>(EXPECTED_PUBLIC));
    }

    @Test
    void anonymousRequestsAreRejectedExceptOnPublicEndpoints() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Expectation expectation : loadMatrix()) {
            int status = perform(expectation, null);
            switch (expectation.type()) {
                case "PUBLIC" -> {
                    if (status == 403) {
                        failures.add(expectation.key() + " -> unexpected 403 for anonymous caller");
                    }
                }
                default -> {
                    if (status != 401) {
                        failures.add(expectation.key() + " -> expected 401 for anonymous caller, got " + status);
                    }
                }
            }
        }
        assertThat(failures).as("anonymous authorization mismatches").isEmpty();
    }

    @Test
    void nonManagerIsForbiddenOnProjectManagerAndLeadershipEndpoints() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Expectation expectation : loadMatrix()) {
            if (!expectation.type().equals("PM") && !expectation.type().equals("LEADERSHIP")) {
                continue;
            }
            int status = perform(expectation, engineerToken);
            if (status != 403) {
                failures.add(expectation.key() + " -> expected 403 for a non-manager, got " + status);
            }
        }
        assertThat(failures).as("manager-only authorization mismatches").isEmpty();
    }

    @Test
    void authenticatedEndpointsNeverRejectAValidTokenAtTheFilterChain() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Expectation expectation : loadMatrix()) {
            if (!expectation.type().equals("AUTHENTICATED")) {
                continue;
            }
            int status = perform(expectation, engineerToken);
            if (status == 401) {
                failures.add(expectation.key() + " -> a valid engineer token was rejected with 401");
            }
        }
        assertThat(failures).as("authenticated endpoints rejecting a valid token").isEmpty();
    }

    private int perform(Expectation expectation, String token) throws Exception {
        String path = expectation.pattern().replaceAll("\\{[^}]+}", FIXED_ID);
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders
            .request(org.springframework.http.HttpMethod.valueOf(expectation.method()), path)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        MvcResult result = mockMvc.perform(builder).andReturn();
        return result.getResponse().getStatus();
    }

    private Set<String> registeredEndpoints() {
        Set<String> endpoints = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, ?> entry : handlerMapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = entry.getKey();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            for (String pattern : info.getPatternValues()) {
                if (pattern.startsWith("/error")) {
                    continue;
                }
                String normalized = pattern.replaceAll("\\{([^}:]+):[^}]+\\}", "{$1}");
                for (RequestMethod method : methods) {
                    endpoints.add(method.name() + " " + normalized);
                }
            }
        }
        return endpoints;
    }

    private List<Expectation> loadMatrix() throws Exception {
        List<Expectation> expectations = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            new ClassPathResource("authorization-matrix.tsv").getInputStream(),
            StandardCharsets.UTF_8
        ))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\\t");
                assertThat(parts).as("matrix line must have three tab-separated columns: " + line).hasSize(3);
                expectations.add(new Expectation(parts[0].trim(), parts[1].trim(), parts[2].trim()));
            }
        }
        assertThat(expectations).isNotEmpty();
        Set<String> duplicates = expectations.stream()
            .map(Expectation::key)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(duplicates).as("duplicate matrix rows").hasSameSizeAs(expectations);
        return expectations;
    }

    private String login(String email, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("email", email, "password", password))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andReturn();
        JsonNode json = objectMapper.readTree(res.getResponse().getContentAsString());
        return json.get("accessToken").asText();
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
