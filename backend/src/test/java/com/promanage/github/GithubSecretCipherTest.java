package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.promanage.config.AppProperties;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GithubSecretCipherTest {

    private static final String VALID_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

    private static AppProperties properties(String key) {
        AppProperties properties = new AppProperties();
        properties.getGithub().setSecretEncryptionKey(key);
        properties.getGithub().setSecretKeyVersion(1);
        return properties;
    }

    @Test
    void roundTripStoresKeyVersionAndUsesAFreshNonce() {
        GithubSecretCipher cipher = new GithubSecretCipher(properties(VALID_KEY));
        UUID connectionId = UUID.randomUUID();

        GithubSecretCipher.EncryptedSecret first = cipher.encrypt(connectionId, "super-secret");
        GithubSecretCipher.EncryptedSecret second = cipher.encrypt(connectionId, "super-secret");

        assertThat(first.keyVersion()).isEqualTo((short) 1);
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
        assertThat(cipher.decrypt(connectionId, first.ciphertext(), first.keyVersion()))
            .isEqualTo("super-secret");
    }

    @Test
    void ciphertextIsBoundToTheConnectionId() {
        GithubSecretCipher cipher = new GithubSecretCipher(properties(VALID_KEY));
        UUID owner = UUID.randomUUID();
        var encrypted = cipher.encrypt(owner, "bound-secret");

        assertThatThrownBy(() -> cipher.decrypt(UUID.randomUUID(), encrypted.ciphertext(), encrypted.keyVersion()))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tamperedCiphertextAndUnknownKeyVersionAreRejected() {
        GithubSecretCipher cipher = new GithubSecretCipher(properties(VALID_KEY));
        UUID connectionId = UUID.randomUUID();
        var encrypted = cipher.encrypt(connectionId, "tamper-me");

        byte[] raw = Base64.getDecoder().decode(encrypted.ciphertext());
        raw[raw.length - 1] = (byte) (raw[raw.length - 1] ^ 0x01);
        String tampered = Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt(connectionId, tampered, encrypted.keyVersion()))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt(connectionId, encrypted.ciphertext(), (short) 99))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongEncryptionKeyFailsCleanly() {
        GithubSecretCipher original = new GithubSecretCipher(properties(VALID_KEY));
        GithubSecretCipher wrong = new GithubSecretCipher(properties("MDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDA="));
        UUID connectionId = UUID.randomUUID();
        var encrypted = original.encrypt(connectionId, "webhook-secret");

        assertThatThrownBy(() -> wrong.decrypt(connectionId, encrypted.ciphertext(), encrypted.keyVersion()))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void missingOrWrongSizedKeyFailsConstruction() {
        assertThatThrownBy(() -> new GithubSecretCipher(properties(null)))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new GithubSecretCipher(properties("not-base64!!")))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new GithubSecretCipher(properties(Base64.getEncoder().encodeToString(new byte[16]))))
            .isInstanceOf(IllegalStateException.class);
    }
}
