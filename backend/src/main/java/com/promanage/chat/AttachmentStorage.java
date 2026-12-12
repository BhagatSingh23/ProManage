package com.promanage.chat;

import java.time.Duration;
import java.util.Optional;

/**
 * Storage abstraction for chat attachments, keeping object-store SDK details out of chat services.
 */
public interface AttachmentStorage {

    record StoredObjectMetadata(
        String objectKey,
        long sizeBytes,
        String contentType,
        String eTag
    ) {}

    String generatePresignedUploadUrl(String objectKey, String contentType, Duration ttl);

    Optional<StoredObjectMetadata> statObject(String objectKey);

    String generatePresignedDownloadUrl(String objectKey, String fileName, String contentType, Duration ttl);

    void deleteObject(String objectKey);
}
