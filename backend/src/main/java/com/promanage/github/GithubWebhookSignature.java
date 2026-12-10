package com.promanage.github;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** HMAC-SHA256 verification of the raw GitHub webhook body. */
@Component
public class GithubWebhookSignature {

    private static final String PREFIX = "sha256=";
    private static final Pattern HEX_64 = Pattern.compile("[0-9a-f]{64}");

    public boolean isValid(String secret, byte[] body, String signatureHeader) {
        if (signatureHeader == null || !signatureHeader.startsWith(PREFIX)) {
            return false;
        }
        String hex = signatureHeader.substring(PREFIX.length());
        if (!HEX_64.matcher(hex).matches()) {
            return false;
        }
        byte[] expected = hmacSha256(secret, body);
        byte[] actual = HexFormat.of().parseHex(hex);
        return MessageDigest.isEqual(expected, actual);
    }

    public static byte[] hmacSha256(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(body);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute webhook HMAC", ex);
        }
    }

    public static String signatureHeader(String secret, byte[] body) {
        return PREFIX + HexFormat.of().formatHex(hmacSha256(secret, body));
    }
}
