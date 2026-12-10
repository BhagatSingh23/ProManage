package com.promanage.github;

import com.promanage.common.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.stereotype.Component;

/**
 * Reads the webhook body with a hard byte cap. The read is bounded even when the client sends
 * chunked data without a Content-Length header.
 */
@Component
public class GithubWebhookBodyReader {

    public byte[] read(HttpServletRequest request, long maxBytes) {
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            throw tooLarge(maxBytes);
        }
        try (InputStream in = request.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw tooLarge(maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read webhook body", ex);
        }
    }

    private static ApiException tooLarge(long maxBytes) {
        return ApiException.payloadTooLarge("Webhook payload exceeds the " + maxBytes + " byte limit.");
    }
}
