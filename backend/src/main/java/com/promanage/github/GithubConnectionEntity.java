package com.promanage.github;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "github_connections")
public class GithubConnectionEntity {

    @Id
    private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private GithubConnectionStatus status;

    @Column(name = "secret_ciphertext", nullable = false)
    private String secretCiphertext;

    @Column(name = "secret_key_version", nullable = false)
    private short secretKeyVersion;

    @Column(name = "secret_created_at", nullable = false)
    private Instant secretCreatedAt;

    @Column(name = "notify_unassigned_repo_events", nullable = false)
    private boolean notifyUnassignedRepoEvents;

    @Column(name = "secret_unreadable", nullable = false)
    private boolean secretUnreadable;

    @Column(name = "created_by_user_id", nullable = false)
    private UUID createdByUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getProjectId() {
        return projectId;
    }

    public void setProjectId(UUID projectId) {
        this.projectId = projectId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public GithubConnectionStatus getStatus() {
        return status;
    }

    public void setStatus(GithubConnectionStatus status) {
        this.status = status;
    }

    public String getSecretCiphertext() {
        return secretCiphertext;
    }

    public void setSecretCiphertext(String secretCiphertext) {
        this.secretCiphertext = secretCiphertext;
    }

    public short getSecretKeyVersion() {
        return secretKeyVersion;
    }

    public void setSecretKeyVersion(short secretKeyVersion) {
        this.secretKeyVersion = secretKeyVersion;
    }

    public Instant getSecretCreatedAt() {
        return secretCreatedAt;
    }

    public void setSecretCreatedAt(Instant secretCreatedAt) {
        this.secretCreatedAt = secretCreatedAt;
    }

    public boolean isNotifyUnassignedRepoEvents() {
        return notifyUnassignedRepoEvents;
    }

    public void setNotifyUnassignedRepoEvents(boolean notifyUnassignedRepoEvents) {
        this.notifyUnassignedRepoEvents = notifyUnassignedRepoEvents;
    }

    public UUID getCreatedByUserId() {
        return createdByUserId;
    }

    public void setCreatedByUserId(UUID createdByUserId) {
        this.createdByUserId = createdByUserId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public boolean isSecretUnreadable() {
        return secretUnreadable;
    }

    public void setSecretUnreadable(boolean secretUnreadable) {
        this.secretUnreadable = secretUnreadable;
    }
}
