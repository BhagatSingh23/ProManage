package com.promanage.chat;

import java.time.Instant;
import java.util.Map;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "messages")
public class ChatMessageDocument {

    @Id
    private String id;
    private String messageId;
    private String clientMessageId;
    private String roomId;
    private long seq;
    private String senderType;
    private String senderUserId;
    private String senderSnapshotName;
    private String systemEventType;
    private String body;
    private String replyToMessageId;
    private Map<String, Object> github;
    private Instant createdAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public String getClientMessageId() {
        return clientMessageId;
    }

    public void setClientMessageId(String clientMessageId) {
        this.clientMessageId = clientMessageId;
    }

    public String getRoomId() {
        return roomId;
    }

    public void setRoomId(String roomId) {
        this.roomId = roomId;
    }

    public long getSeq() {
        return seq;
    }

    public void setSeq(long seq) {
        this.seq = seq;
    }

    public String getSenderType() {
        return senderType;
    }

    public void setSenderType(String senderType) {
        this.senderType = senderType;
    }

    public String getSenderUserId() {
        return senderUserId;
    }

    public void setSenderUserId(String senderUserId) {
        this.senderUserId = senderUserId;
    }

    public String getSenderSnapshotName() {
        return senderSnapshotName;
    }

    public void setSenderSnapshotName(String senderSnapshotName) {
        this.senderSnapshotName = senderSnapshotName;
    }

    public String getSystemEventType() {
        return systemEventType;
    }

    public void setSystemEventType(String systemEventType) {
        this.systemEventType = systemEventType;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public String getReplyToMessageId() {
        return replyToMessageId;
    }

    public void setReplyToMessageId(String replyToMessageId) {
        this.replyToMessageId = replyToMessageId;
    }

    public Map<String, Object> getGithub() {
        return github;
    }

    public void setGithub(Map<String, Object> github) {
        this.github = github;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
