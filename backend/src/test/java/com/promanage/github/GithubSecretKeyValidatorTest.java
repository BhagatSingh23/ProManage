package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.promanage.config.AppProperties;
import com.promanage.config.GithubSecretKeyValidator;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class GithubSecretKeyValidatorTest {

    private static AppProperties properties(String key) {
        AppProperties properties = new AppProperties();
        properties.getGithub().setSecretEncryptionKey(key);
        return properties;
    }

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    @Test
    void missingKeyFailsStartupOutsideDev() {
        GithubSecretKeyValidator validator = new GithubSecretKeyValidator(properties(""), environment("prod"));
        assertThatThrownBy(validator::afterPropertiesSet).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void missingKeyIsAllowedInDevBecauseTheProfileSuppliesADefault() {
        GithubSecretKeyValidator validator = new GithubSecretKeyValidator(properties(null), environment("dev"));
        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void wrongSizeOrInvalidBase64FailsStartupInEveryProfile() {
        GithubSecretKeyValidator shortKey = new GithubSecretKeyValidator(
            properties(Base64.getEncoder().encodeToString(new byte[31])),
            environment("dev")
        );
        assertThatThrownBy(shortKey::afterPropertiesSet).isInstanceOf(IllegalStateException.class);

        GithubSecretKeyValidator invalidBase64 = new GithubSecretKeyValidator(
            properties("%%%not-base64%%%"),
            environment("prod")
        );
        assertThatThrownBy(invalidBase64::afterPropertiesSet).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void valid32ByteKeyPasses() {
        GithubSecretKeyValidator validator = new GithubSecretKeyValidator(
            properties(Base64.getEncoder().encodeToString(new byte[32])),
            environment("prod")
        );
        assertThatCode(validator::afterPropertiesSet).doesNotThrowAnyException();
    }
}
