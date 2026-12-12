package com.promanage.chat;

import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import io.minio.BucketExistsArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "app.storage.minio.enabled", havingValue = "true")
public class MinioAttachmentStorage implements AttachmentStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioAttachmentStorage.class);

    private final MinioClient internalClient;
    private final MinioClient presignClient;
    private final String bucket;

    public MinioAttachmentStorage(AppProperties properties) {
        AppProperties.Storage.Minio cfg = properties.getStorage().getMinio();
        this.bucket = cfg.getBucket();
        this.internalClient = MinioClient.builder()
            .endpoint(cfg.getEndpoint())
            .region(cfg.getRegion())
            .credentials(cfg.getAccessKey(), cfg.getSecretKey())
            .build();
        this.presignClient = MinioClient.builder()
            .endpoint(cfg.getPresignEndpoint())
            .region(cfg.getRegion())
            .credentials(cfg.getAccessKey(), cfg.getSecretKey())
            .build();
    }

    @PostConstruct
    public void ensureBucket() {
        try {
            boolean exists = internalClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!exists) {
                internalClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("Created private MinIO bucket {}", bucket);
            }
        } catch (Exception ex) {
            log.warn("Could not verify/create MinIO bucket {} at startup: {}", bucket, ex.getMessage());
        }
    }

    @Override
    public String generatePresignedUploadUrl(String objectKey, String contentType, Duration ttl) {
        try {
            ensureBucket();
            return presignClient.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                    .method(Method.PUT)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry((int) Math.max(60, ttl.toSeconds()), TimeUnit.SECONDS)
                    .extraHeaders(Map.of("Content-Type", contentType))
                    .build()
            );
        } catch (Exception ex) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "storage-unavailable",
                "Service Unavailable",
                "Attachment storage is temporarily unavailable."
            );
        }
    }

    @Override
    public Optional<StoredObjectMetadata> statObject(String objectKey) {
        try {
            StatObjectResponse stat = internalClient.statObject(
                StatObjectArgs.builder().bucket(bucket).object(objectKey).build()
            );
            return Optional.of(new StoredObjectMetadata(
                objectKey,
                stat.size(),
                stat.contentType(),
                stat.etag()
            ));
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equalsIgnoreCase(ex.errorResponse().code())
                || "NoSuchBucket".equalsIgnoreCase(ex.errorResponse().code())) {
                return Optional.empty();
            }
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "storage-unavailable",
                "Service Unavailable",
                "Attachment storage is temporarily unavailable."
            );
        } catch (Exception ex) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "storage-unavailable",
                "Service Unavailable",
                "Attachment storage is temporarily unavailable."
            );
        }
    }

    @Override
    public String generatePresignedDownloadUrl(
        String objectKey,
        String fileName,
        String contentType,
        Duration ttl
    ) {
        try {
            Map<String, String> queryParams = new HashMap<>();
            if (fileName != null && !fileName.isBlank()) {
                queryParams.put("response-content-disposition", "inline; filename=\"" + sanitizeHeaderName(fileName) + "\"");
            }
            if (contentType != null && !contentType.isBlank()) {
                queryParams.put("response-content-type", contentType);
            }
            return presignClient.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry((int) Math.max(60, ttl.toSeconds()), TimeUnit.SECONDS)
                    .extraQueryParams(queryParams)
                    .build()
            );
        } catch (Exception ex) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "storage-unavailable",
                "Service Unavailable",
                "Attachment storage is temporarily unavailable."
            );
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        try {
            internalClient.removeObject(
                RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build()
            );
        } catch (Exception ex) {
            log.warn("Failed to remove MinIO object {}: {}", objectKey, ex.getMessage());
        }
    }

    private static String sanitizeHeaderName(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
