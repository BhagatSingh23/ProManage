package com.promanage.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionConfigValidatorTest {

    private static final String STRONG_JWT = "a-real-production-jwt-secret-with-32-bytes";
    private static final String REAL_GITHUB_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Test
    void acceptsCompleteProductionConfiguration() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        assertThatCode(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .doesNotThrowAnyException();
    }

    @Test
    void ignoresTheDevProfile() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        AppProperties props = properties("", "");
        assertThatCode(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .doesNotThrowAnyException();
    }

    @Test
    void rejectsTheDevJwtSecret() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties("dev-only-jwt-secret-change-me-at-least-32-bytes-long", REAL_GITHUB_KEY);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void rejectsAShortJwtSecret() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties("too-short", REAL_GITHUB_KEY);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("at least 32 bytes");
    }

    @Test
    void rejectsTheDevGithubEncryptionKey() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, "cHJvbWFuYWdlLWRldi1naXRodWIta2V5LTMyYnl0ZXM=");
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("APP_GITHUB_SECRET_ENCRYPTION_KEY");
    }

    @Test
    void rejectsTheDefaultDatabasePassword() {
        MockEnvironment env = prodEnvironment();
        env.setProperty("spring.datasource.password", "promanage_app_dev_pw");
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("DB_APP_PASSWORD");
    }

    @Test
    void rejectsABlankRedisPassword() {
        MockEnvironment env = prodEnvironment();
        env.setProperty("spring.data.redis.password", "");
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("REDIS_PASSWORD");
    }

    @Test
    void rejectsAMongoUriWithTheDevPassword() {
        MockEnvironment env = prodEnvironment();
        env.setProperty(
            "spring.data.mongodb.uri",
            "mongodb://promanage_app:promanage_app_dev_pw@mongo:27017/promanage?authSource=promanage"
        );
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MONGO_URI");
    }

    @Test
    void requiresMinioCredentialsWhenStorageIsEnabled() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        props.getStorage().getMinio().setEnabled(true);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("MINIO_ACCESS_KEY");
    }

    @Test
    void rejectsAnAbnormallyHighLoginRateLimit() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        props.getSecurity().getLoginRateLimit().setMaxAttempts(1000);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS")
            .hasMessageContaining("sanity limit");
    }

    @Test
    void rejectsAnAbnormallyHighActivationRateLimit() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        props.getSecurity().getEndpointRateLimits().get("activate").setMax(5000);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX");
    }

    @Test
    void rejectsAnAbnormallyHighWsTicketRateLimit() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        props.getSecurity().getEndpointRateLimits().get("ws-ticket").setMax(10_000);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX");
    }

    @Test
    void rejectsAnAbnormallyHighChatRateLimit() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        props.getChat().getRateLimit().setMaxMessages(5000);
        assertThatThrownBy(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("CHAT_RATE_LIMIT_MAX_MESSAGES");
    }

    @Test
    void acceptsTheProductionDefaultRateLimits() {
        MockEnvironment env = prodEnvironment();
        AppProperties props = properties(STRONG_JWT, REAL_GITHUB_KEY);
        assertThatCode(() -> new ProductionConfigValidator(env, props).afterPropertiesSet())
            .doesNotThrowAnyException();
    }

    private static MockEnvironment prodEnvironment() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("spring.datasource.password", "a-real-app-password");
        env.setProperty("spring.flyway.password", "a-real-migrator-password");
        env.setProperty("spring.data.redis.password", "a-real-redis-password");
        env.setProperty(
            "spring.data.mongodb.uri",
            "mongodb://promanage_app:a-real-mongo-password@mongo:27017/promanage?authSource=promanage"
        );
        return env;
    }

    private static AppProperties properties(String jwtSecret, String githubKey) {
        AppProperties props = new AppProperties();
        props.getSecurity().getJwt().setSecret(jwtSecret);
        props.getGithub().setSecretEncryptionKey(githubKey);
        return props;
    }
}
