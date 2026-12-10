package com.promanage.config;

import java.util.Base64;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Fails startup when the GitHub secret encryption key is missing outside dev,
 * or when it is present but is not 32 bytes of base64.
 */
@Component
public class GithubSecretKeyValidator implements InitializingBean {

    private static final int KEY_BYTES = 32;

    private final AppProperties properties;
    private final Environment environment;

    public GithubSecretKeyValidator(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        String raw = properties.getGithub().getSecretEncryptionKey();
        if (!StringUtils.hasText(raw)) {
            if (environment.acceptsProfiles(Profiles.of("dev"))) {
                return;
            }
            throw new IllegalStateException(
                "app.github.secret-encryption-key (APP_GITHUB_SECRET_ENCRYPTION_KEY) must be configured outside the 'dev' profile"
            );
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                "app.github.secret-encryption-key (APP_GITHUB_SECRET_ENCRYPTION_KEY) must be valid base64",
                ex
            );
        }
        if (decoded.length != KEY_BYTES) {
            throw new IllegalStateException(
                "app.github.secret-encryption-key (APP_GITHUB_SECRET_ENCRYPTION_KEY) must decode to 32 bytes"
            );
        }
    }
}
