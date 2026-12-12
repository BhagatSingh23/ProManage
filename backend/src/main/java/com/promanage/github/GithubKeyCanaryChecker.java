package com.promanage.github;

import com.promanage.config.AppProperties;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Verifies {@code APP_GITHUB_SECRET_ENCRYPTION_KEY} against a persisted encrypted canary row on startup.
 *
 * <p>Default (degrade) mode: a mismatch logs one clear error, marks every GitHub connection as
 * {@code secret_unreadable} and lets the application start. GitHub webhooks then return the uniform
 * {@code 401} until each connection secret is rotated. Set {@code APP_GITHUB_KEY_MISMATCH_STRICT=true}
 * to fail startup instead.
 */
@Component
public class GithubKeyCanaryChecker implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(GithubKeyCanaryChecker.class);
    private static final UUID CANARY_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final String CANARY_PLAINTEXT = "promanage-github-key-canary-v1";

    private final JdbcTemplate jdbcTemplate;
    private final GithubSecretCipher secretCipher;
    private final GithubConnectionService connectionService;
    private final AppProperties properties;

    public GithubKeyCanaryChecker(
        JdbcTemplate jdbcTemplate,
        GithubSecretCipher secretCipher,
        GithubConnectionService connectionService,
        AppProperties properties
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.secretCipher = secretCipher;
        this.connectionService = connectionService;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<CanaryRow> rows = jdbcTemplate.query(
            "SELECT ciphertext, key_version FROM github_encryption_canary WHERE id = 1",
            (rs, rowNum) -> new CanaryRow(rs.getString("ciphertext"), rs.getShort("key_version"))
        );
        if (rows.isEmpty()) {
            GithubSecretCipher.EncryptedSecret encrypted = secretCipher.encrypt(CANARY_ID, CANARY_PLAINTEXT);
            jdbcTemplate.update(
                """
                INSERT INTO github_encryption_canary (id, ciphertext, key_version)
                VALUES (1, ?, ?)
                ON CONFLICT (id) DO NOTHING
                """,
                encrypted.ciphertext(),
                encrypted.keyVersion()
            );
            return;
        }

        CanaryRow canary = rows.getFirst();
        try {
            String decrypted = secretCipher.decrypt(CANARY_ID, canary.ciphertext(), canary.keyVersion());
            if (!CANARY_PLAINTEXT.equals(decrypted)) {
                throw new IllegalStateException("GitHub encryption canary plaintext mismatch.");
            }
        } catch (IllegalStateException ex) {
            handleMismatch(ex);
        }
    }

    private void handleMismatch(IllegalStateException cause) {
        if (properties.getGithub().isKeyMismatchStrict()) {
            throw new IllegalStateException(
                "APP_GITHUB_SECRET_ENCRYPTION_KEY does not match the encrypted canary in the database "
                    + "(APP_GITHUB_KEY_MISMATCH_STRICT=true).",
                cause
            );
        }
        int marked = 0;
        try {
            marked = connectionService.markAllSecretsUnreadable();
        } catch (RuntimeException markingFailure) {
            log.error(
                "Could not mark GitHub connections as secret_unreadable after the key mismatch; "
                    + "the application continues to start, but webhooks will keep failing until the "
                    + "original key is restored or each connection secret is rotated.",
                markingFailure
            );
        }
        log.error(
            "APP_GITHUB_SECRET_ENCRYPTION_KEY cannot decrypt the stored GitHub canary. "
                + "Degrade mode is active, so the application keeps running. {} GitHub connection(s) "
                + "are marked secret_unreadable and their webhooks now return 401. Restore the original "
                + "key or rotate each connection secret, then restart. Set "
                + "APP_GITHUB_KEY_MISMATCH_STRICT=true to fail startup instead.",
            marked
        );
    }

    record CanaryRow(String ciphertext, short keyVersion) {}
}
