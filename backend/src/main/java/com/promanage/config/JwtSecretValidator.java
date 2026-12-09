package com.promanage.config;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class JwtSecretValidator implements InitializingBean {

    private final AppProperties properties;
    private final Environment environment;

    public JwtSecretValidator(AppProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        String secret = properties.getSecurity().getJwt().getSecret();
        int secretBytes = StringUtils.hasText(secret) ? secret.getBytes(StandardCharsets.UTF_8).length : 0;
        if (secretBytes < 32) {
            boolean isDev = environment.acceptsProfiles(Profiles.of("dev"));
            if (!isDev) {
                throw new IllegalStateException(
                    "app.security.jwt.secret (JWT_SECRET) must be at least 32 bytes outside the 'dev' profile"
                );
            }
            throw new IllegalStateException(
                "app.security.jwt.secret (JWT_SECRET) must be at least 32 bytes"
            );
        }
    }
}
