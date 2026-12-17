package com.promanage.config;

import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Fails startup in the {@code prod} profile when a development default, a blank
 * secret or a weak value is still configured. The dev and test profiles keep
 * their convenience defaults.
 */
@Component
public class ProductionConfigValidator implements InitializingBean {

    /** Values shipped in dev/test configuration; never valid in production. */
    static final Set<String> DEV_DEFAULTS = Set.of(
        "dev-only-jwt-secret-change-me-at-least-32-bytes-long",
        "test-jwt-secret-must-be-at-least-32-bytes-long-123456",
        "cHJvbWFuYWdlLWRldi1naXRodWIta2V5LTMyYnl0ZXM=",
        "cHJvbWFuYWdlLXRlc3QtZ2l0aHViLWtleS0zMmJ5dGU=",
        "promanage_app_dev_pw",
        "promanage_migrator_dev_pw",
        "promanage_mongo_dev_pw",
        "promanage_redis_dev_pw",
        "minioadmin"
    );

    static final int MAX_LOGIN_ATTEMPTS = 100;
    static final int MAX_ACTIVATE = 1_000;
    static final int MAX_WS_TICKET = 600;
    static final int MAX_CHAT_MESSAGES = 600;

    private final Environment environment;
    private final AppProperties properties;

    public ProductionConfigValidator(Environment environment, AppProperties properties) {
        this.environment = environment;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }
        requireStrong("JWT_SECRET", properties.getSecurity().getJwt().getSecret(), 32);
        requireStrong(
            "APP_GITHUB_SECRET_ENCRYPTION_KEY",
            properties.getGithub().getSecretEncryptionKey(),
            0
        );
        requireStrong("DB_APP_PASSWORD", environment.getProperty("spring.datasource.password"), 0);
        requireStrong("FLYWAY_PASSWORD", environment.getProperty("spring.flyway.password"), 0);
        requireStrong("REDIS_PASSWORD", environment.getProperty("spring.data.redis.password"), 0);
        requireStrong(
            "MONGO_URI",
            environment.getProperty("spring.mongodb.uri", environment.getProperty("spring.data.mongodb.uri")),
            0
        );
        if (properties.getStorage().getMinio().isEnabled()) {
            requireStrong("MINIO_ACCESS_KEY", properties.getStorage().getMinio().getAccessKey(), 0);
            requireStrong("MINIO_SECRET_KEY", properties.getStorage().getMinio().getSecretKey(), 0);
        }
        requireReasonableRateLimits();
        // The bootstrap PM email may be intentionally empty after first deployment; log only.
    }

    /**
     * Rate-limit overrides above these values are treated as an accident (usually a load-test
     * setting that leaked into production). Load tests must use their own profile or stack.
     */
    private void requireReasonableRateLimits() {
        requireAtMost(
            "APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS",
            properties.getSecurity().getLoginRateLimit().getMaxAttempts(),
            MAX_LOGIN_ATTEMPTS
        );
        requireAtMost(
            "CHAT_RATE_LIMIT_MAX_MESSAGES",
            properties.getChat().getRateLimit().getMaxMessages(),
            MAX_CHAT_MESSAGES
        );
        requireEndpointAtMost("activate", "APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX", MAX_ACTIVATE);
        requireEndpointAtMost("ws-ticket", "APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX", MAX_WS_TICKET);
    }

    private void requireEndpointAtMost(String name, String envName, int maxAllowed) {
        AppProperties.EndpointRateLimit limit =
            properties.getSecurity().getEndpointRateLimits().get(name);
        if (limit != null) {
            requireAtMost(envName, limit.getMax(), maxAllowed);
        }
    }

    private static void requireAtMost(String name, int value, int maxAllowed) {
        if (value > maxAllowed) {
            throw new IllegalStateException(
                name + " is " + value + " in the 'prod' profile, above the sanity limit of "
                    + maxAllowed + ". Load-test overrides must never be set in production."
            );
        }
        if (value <= 0) {
            throw new IllegalStateException(
                name + " must be a positive number in the 'prod' profile."
            );
        }
    }

    private static void requireStrong(String name, String value, int minLength) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException(
                name + " must be set in the 'prod' profile; the development default is not accepted."
            );
        }
        String normalized = value.trim();
        if (DEV_DEFAULTS.contains(normalized) || containsDevMarker(normalized)) {
            throw new IllegalStateException(
                name + " still uses a development default value; set a real secret for the 'prod' profile."
            );
        }
        if (minLength > 0 && normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < minLength) {
            throw new IllegalStateException(
                name + " must be at least " + minLength + " bytes in the 'prod' profile."
            );
        }
    }

    private static boolean containsDevMarker(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.contains("_dev_pw") || lower.contains("dev_pw") || lower.contains("change-me");
    }
}
