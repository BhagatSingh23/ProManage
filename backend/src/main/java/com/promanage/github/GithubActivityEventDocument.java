package com.promanage.github;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Normalized GitHub event shown in the activity feed. One document per (delivery, team), plus
 * one document with a null {@code teamId} for unmapped repositories.
 */
@Document(collection = "github_activity_events")
public class GithubActivityEventDocument {

    @Id
    private String id;
    private String eventId;
    private String projectId;
    private String connectionId;
    private String deliveryId;
    private String repositoryId;
    private Long githubRepoId;
    private String repoFullName;
    private String teamId;
    private String eventName;
    private String actorLogin;
    private String actorEmployeeId;
    private String actorNameSnapshot;
    private String branch;
    private String tag;
    private boolean branchCreate;
    private boolean branchDelete;
    private boolean forcePush;
    private Integer prNumber;
    private String prTitle;
    private String url;
    private Integer commitCount;
    private String conclusion;
    private String workflowName;
    private String summaryText;
    private String status;
    private Instant occurredAt;
    private Instant receivedAt;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getProjectId() {
        return projectId;
    }

    public void setProjectId(String projectId) {
        this.projectId = projectId;
    }

    public String getConnectionId() {
        return connectionId;
    }

    public void setConnectionId(String connectionId) {
        this.connectionId = connectionId;
    }

    public String getDeliveryId() {
        return deliveryId;
    }

    public void setDeliveryId(String deliveryId) {
        this.deliveryId = deliveryId;
    }

    public String getRepositoryId() {
        return repositoryId;
    }

    public void setRepositoryId(String repositoryId) {
        this.repositoryId = repositoryId;
    }

    public Long getGithubRepoId() {
        return githubRepoId;
    }

    public void setGithubRepoId(Long githubRepoId) {
        this.githubRepoId = githubRepoId;
    }

    public String getRepoFullName() {
        return repoFullName;
    }

    public void setRepoFullName(String repoFullName) {
        this.repoFullName = repoFullName;
    }

    public String getTeamId() {
        return teamId;
    }

    public void setTeamId(String teamId) {
        this.teamId = teamId;
    }

    public String getEventName() {
        return eventName;
    }

    public void setEventName(String eventName) {
        this.eventName = eventName;
    }

    public String getActorLogin() {
        return actorLogin;
    }

    public void setActorLogin(String actorLogin) {
        this.actorLogin = actorLogin;
    }

    public String getActorEmployeeId() {
        return actorEmployeeId;
    }

    public void setActorEmployeeId(String actorEmployeeId) {
        this.actorEmployeeId = actorEmployeeId;
    }

    public String getActorNameSnapshot() {
        return actorNameSnapshot;
    }

    public void setActorNameSnapshot(String actorNameSnapshot) {
        this.actorNameSnapshot = actorNameSnapshot;
    }

    public String getBranch() {
        return branch;
    }

    public void setBranch(String branch) {
        this.branch = branch;
    }

    public String getTag() {
        return tag;
    }

    public void setTag(String tag) {
        this.tag = tag;
    }

    public boolean isBranchCreate() {
        return branchCreate;
    }

    public void setBranchCreate(boolean branchCreate) {
        this.branchCreate = branchCreate;
    }

    public boolean isBranchDelete() {
        return branchDelete;
    }

    public void setBranchDelete(boolean branchDelete) {
        this.branchDelete = branchDelete;
    }

    public boolean isForcePush() {
        return forcePush;
    }

    public void setForcePush(boolean forcePush) {
        this.forcePush = forcePush;
    }

    public Integer getPrNumber() {
        return prNumber;
    }

    public void setPrNumber(Integer prNumber) {
        this.prNumber = prNumber;
    }

    public String getPrTitle() {
        return prTitle;
    }

    public void setPrTitle(String prTitle) {
        this.prTitle = prTitle;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Integer getCommitCount() {
        return commitCount;
    }

    public void setCommitCount(Integer commitCount) {
        this.commitCount = commitCount;
    }

    public String getConclusion() {
        return conclusion;
    }

    public void setConclusion(String conclusion) {
        this.conclusion = conclusion;
    }

    public String getWorkflowName() {
        return workflowName;
    }

    public void setWorkflowName(String workflowName) {
        this.workflowName = workflowName;
    }

    public String getSummaryText() {
        return summaryText;
    }

    public void setSummaryText(String summaryText) {
        this.summaryText = summaryText;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public void setReceivedAt(Instant receivedAt) {
        this.receivedAt = receivedAt;
    }
}
