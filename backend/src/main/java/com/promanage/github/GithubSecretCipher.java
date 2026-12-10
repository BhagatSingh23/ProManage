package com.promanage.github;

import com.promanage.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * AES-256-GCM encryption for GitHub webhook secrets.
 *
 * <p>Ciphertext layout: base64(nonce[12] || ciphertext || tag[16]). The connection id is the
 * additional authenticated data, so a ciphertext cannot be moved to another connection.
 */
@Component
public class GithubSecretCipher {

    public record EncryptedSecret(String ciphertext, short keyVersion) {}

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;
    private final short currentKeyVersion;

    public GithubSecretCipher(AppProperties properties) {
        this.key = new SecretKeySpec(decodeKey(properties.getGithub().getSecretEncryptionKey()), "AES");
        this.currentKeyVersion = (short) properties.getGithub().getSecretKeyVersion();
    }

    private static byte[] decodeKey(String rawKey) {
        if (!StringUtils.hasText(rawKey)) {
            throw new IllegalStateException(
                "app.github.secret-encryption-key (APP_GITHUB_SECRET_ENCRYPTION_KEY) must be configured"
            );
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(rawKey.trim());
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
        return decoded;
    }

    public EncryptedSecret encrypt(UUID connectionId, String plaintext) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(connectionId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[nonce.length + sealed.length];
            System.arraycopy(nonce, 0, combined, 0, nonce.length);
            System.arraycopy(sealed, 0, combined, nonce.length, sealed.length);
            return new EncryptedSecret(Base64.getEncoder().encodeToString(combined), currentKeyVersion);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt GitHub webhook secret", ex);
        }
    }

    public String decrypt(UUID connectionId, String ciphertext, short keyVersion) {
        if (keyVersion != currentKeyVersion) {
            throw new IllegalStateException("Unsupported GitHub secret key version: " + keyVersion);
        }
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(ciphertext);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Stored GitHub webhook secret is not valid base64", ex);
        }
        if (combined.length <= NONCE_BYTES) {
            throw new IllegalStateException("Stored GitHub webhook secret is truncated");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                new GCMParameterSpec(TAG_BITS, combined, 0, NONCE_BYTES)
            );
            cipher.updateAAD(connectionId.toString().getBytes(StandardCharsets.UTF_8));
            byte[] plaintext = cipher.doFinal(combined, NONCE_BYTES, combined.length - NONCE_BYTES);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to decrypt GitHub webhook secret", ex);
        }
    }
}
