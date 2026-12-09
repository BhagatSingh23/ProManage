package com.promanage.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class JwtSecretValidationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withUserConfiguration(TestConfig.class);

    @Test
    void startupFailsOutsideDevWhenJwtSecretIsMissing() {
        contextRunner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasStackTraceContaining("must be at least 32 bytes outside the 'dev' profile");
        });
    }

    @Test
    void startupFailsOutsideDevWhenJwtSecretIsTooShort() {
        contextRunner
            .withPropertyValues("app.security.jwt.secret=too-short-secret")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining("must be at least 32 bytes outside the 'dev' profile");
            });
    }

    @Test
    void startupSucceedsWhenJwtSecretIsAtLeast32Bytes() {
        contextRunner
            .withPropertyValues("app.security.jwt.secret=0123456789abcdef0123456789abcdef")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    static class TestConfig {
        @org.springframework.context.annotation.Bean
        JwtSecretValidator jwtSecretValidator(
            AppProperties properties,
            org.springframework.core.env.Environment environment
        ) {
            return new JwtSecretValidator(properties, environment);
        }
    }
}
