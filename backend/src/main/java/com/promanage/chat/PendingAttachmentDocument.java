package com.promanage.chat;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "pending_attachments")
public class PendingAttachmentDocument {

    @Id
    private String id;
    private String attachmentId;
    private String roomId;
    private String uploaderUserId;
    private String objectKey;
    private String fileName;
    private String declaredContentType;
    private long declaredSizeBytes;
    private Instant createdAt;
    private Instant expiresAt;
    private Instant consumedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(String attachmentId) {
        this.attachmentId = attachmentId;
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public String getUploaderUserId() {
        return uploaderUserId;
    }

    public void setUploaderUserId(String uploaderUserId) {
        this.uploaderUserId = uploaderUserId;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public String getDeclaredContentType() {
        return declaredContentType;
    }

    public void setDeclaredContentType(String declaredContentType) {
        this.declaredContentType = declaredContentType;
    }

    public long getDeclaredSizeBytes() {
        return declaredSizeBytes;
    }

    public void setDeclaredSizeBytes(long declaredSizeBytes) {
        this.declaredSizeBytes = declaredSizeBytes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getConsumedAt() {
        return consumedAt;
    }

    public void setConsumedAt(Instant consumedAt) {
        this.consumedAt = consumedAt;
    }
}
