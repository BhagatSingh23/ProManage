package com.promanage.github;

import java.util.UUID;

final class GithubActivityEventFactory {

    private GithubActivityEventFactory() {}

    static GithubActivityEventDocument create(
        GithubDeliveryRepository.DeliveryRow delivery,
        GithubRepositoryEntity repository,
        UUID teamId,
        NormalizedGithubEvent event,
        String status,
        UUID actorEmployeeId,
        String actorNameSnapshot
    ) {
        GithubActivityEventDocument doc = new GithubActivityEventDocument();
        doc.setEventId(eventId(delivery.deliveryId(), teamId));
        doc.setProjectId(delivery.projectId().toString());
        doc.setConnectionId(delivery.connectionId().toString());
        doc.setDeliveryId(delivery.deliveryId());
        doc.setRepositoryId(repository == null ? null : repository.getId().toString());
        doc.setGithubRepoId(delivery.githubRepoId());
        doc.setRepoFullName(delivery.repoFullName());
        doc.setTeamId(teamId == null ? null : teamId.toString());
        doc.setEventName(event.eventName());
        doc.setActorLogin(event.actorLogin());
        doc.setActorEmployeeId(actorEmployeeId == null ? null : actorEmployeeId.toString());
        doc.setActorNameSnapshot(actorNameSnapshot);
        doc.setBranch(event.branch());
        doc.setTag(event.tag());
        doc.setBranchCreate(event.branchCreate());
        doc.setBranchDelete(event.branchDelete());
        doc.setForcePush(event.forcePush());
        doc.setPrNumber(event.prNumber());
        doc.setPrTitle(event.prTitle());
        doc.setUrl(event.url());
        doc.setCommitCount(event.commitCount());
        doc.setConclusion(event.conclusion());
        doc.setWorkflowName(event.workflowName());
        doc.setSummaryText(event.summary());
        doc.setStatus(status);
        doc.setOccurredAt(event.occurredAt());
        doc.setReceivedAt(delivery.receivedAt());
        return doc;
    }

    /** Deterministic feed document id: one per delivery and team (or one for unassigned). */
    static String eventId(String deliveryId, UUID teamId) {
        return teamId == null ? "github:" + deliveryId : "github:" + deliveryId + ":" + teamId;
    }
}
