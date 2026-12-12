package com.promanage.chat;

import com.promanage.common.error.ApiException;
import java.time.Duration;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Fallback {@link AttachmentStorage} when {@code app.storage.minio.enabled=false}.
 */
@Service
@ConditionalOnProperty(name = "app.storage.minio.enabled", havingValue = "false", matchIfMissing = true)
public class DisabledAttachmentStorage implements AttachmentStorage {

    @Override
    public String generatePresignedUploadUrl(String objectKey, String contentType, Duration ttl) {
        throw unavailable();
    }

    @Override
    public Optional<StoredObjectMetadata> statObject(String objectKey) {
        throw unavailable();
    }

    @Override
    public String generatePresignedDownloadUrl(
        String objectKey,
        String fileName,
        String contentType,
        Duration ttl
    ) {
        throw unavailable();
    }

    @Override
    public void deleteObject(String objectKey) {
        // No-op when disabled
    }

    private static ApiException unavailable() {
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "storage-unavailable",
            "Service Unavailable",
            "Attachment storage is not enabled."
        );
    }
}
