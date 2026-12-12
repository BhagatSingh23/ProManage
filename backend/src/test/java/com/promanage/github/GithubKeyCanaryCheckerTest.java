package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.promanage.config.AppProperties;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class GithubKeyCanaryCheckerTest {

    private static final UUID CANARY_ID =
        UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void degradeModeMarksConnectionsUnreadableAndKeepsTheApplicationStartable() {
        AppProperties props = properties(key("replacement"));
        GithubConnectionService service = mock(GithubConnectionService.class);
        when(service.markAllSecretsUnreadable()).thenReturn(3);
        GithubKeyCanaryChecker checker = checker(props, service, storedCanary(key("original")));

        assertThatCode(() -> checker.run(null)).doesNotThrowAnyException();
        verify(service).markAllSecretsUnreadable();
    }

    @Test
    void strictModeRejectsTheMismatchAndDoesNotTouchConnections() {
        AppProperties props = properties(key("replacement"));
        props.getGithub().setKeyMismatchStrict(true);
        GithubConnectionService service = mock(GithubConnectionService.class);
        GithubKeyCanaryChecker checker = checker(props, service, storedCanary(key("original")));

        assertThatThrownBy(() -> checker.run(null))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("APP_GITHUB_SECRET_ENCRYPTION_KEY");
        verify(service, never()).markAllSecretsUnreadable();
    }

    @Test
    void aMatchingKeyChangesNothing() {
        AppProperties props = properties(key("original"));
        GithubConnectionService service = mock(GithubConnectionService.class);
        GithubKeyCanaryChecker checker = checker(props, service, storedCanary(key("original")));

        assertThatCode(() -> checker.run(null)).doesNotThrowAnyException();
        verify(service, never()).markAllSecretsUnreadable();
    }

    @Test
    void degradeModeStillWorksWhenConnectionsCannotBeMarked() {
        AppProperties props = properties(key("replacement"));
        GithubConnectionService service = mock(GithubConnectionService.class);
        when(service.markAllSecretsUnreadable()).thenThrow(new IllegalStateException("db down"));
        GithubKeyCanaryChecker checker = checker(props, service, storedCanary(key("original")));

        assertThatCode(() -> checker.run(null)).doesNotThrowAnyException();
        verify(service).markAllSecretsUnreadable();
    }

    private static GithubKeyCanaryChecker checker(
        AppProperties props,
        GithubConnectionService service,
        String[] stored
    ) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<GithubKeyCanaryChecker.CanaryRow>>any()))
            .thenReturn(List.of(new GithubKeyCanaryChecker.CanaryRow(stored[0], Short.parseShort(stored[1]))));
        GithubSecretCipher cipher = new GithubSecretCipher(props);
        return new GithubKeyCanaryChecker(jdbc, cipher, service, props);
    }

    private static String[] storedCanary(String key) {
        GithubSecretCipher cipher = new GithubSecretCipher(properties(key));
        GithubSecretCipher.EncryptedSecret encrypted = cipher.encrypt(CANARY_ID, GithubKeyCanaryChecker.CANARY_PLAINTEXT);
        return new String[] { encrypted.ciphertext(), Short.toString(encrypted.keyVersion()) };
    }

    private static String key(String seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed.charAt(i % seed.length()) + i);
        }
        return Base64.getEncoder().encodeToString(raw);
    }

    private static AppProperties properties(String encryptionKey) {
        AppProperties props = new AppProperties();
        props.getGithub().setSecretEncryptionKey(encryptionKey);
        return props;
    }
}
