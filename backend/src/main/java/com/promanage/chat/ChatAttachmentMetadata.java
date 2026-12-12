package com.promanage.chat;

public class ChatAttachmentMetadata {

    private String attachmentId;
    private String objectKey;
    private String fileName;
    private String contentType;
    private long sizeBytes;

    public ChatAttachmentMetadata() {}

    public ChatAttachmentMetadata(
        String attachmentId,
        String objectKey,
        String fileName,
        String contentType,
        long sizeBytes
    ) {
        this.attachmentId = attachmentId;
        this.objectKey = objectKey;
        this.fileName = fileName;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
    }

    public String getAttachmentId() {
        return attachmentId;
    }

    public void setAttachmentId(String attachmentId) {
        this.attachmentId = attachmentId;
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

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }
}
