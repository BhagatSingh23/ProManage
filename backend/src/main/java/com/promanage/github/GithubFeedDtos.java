package com.promanage.github;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class GithubFeedDtos {

    private GithubFeedDtos() {}

    public record FeedItemResponse(
        String eventId,
        String deliveryId,
        UUID repositoryId,
        Long githubRepoId,
        String repoFullName,
        UUID teamId,
        String teamName,
        String eventName,
        String actorLogin,
        UUID actorEmployeeId,
        String actorName,
        String branch,
        String tag,
        boolean branchCreate,
        boolean branchDelete,
        boolean forcePush,
        Integer prNumber,
        String prTitle,
        String url,
        Integer commitCount,
        String conclusion,
        String workflowName,
        String summary,
        String status,
        Instant occurredAt,
        Instant receivedAt
    ) {}

    public record FeedPageResponse(
        List<FeedItemResponse> items,
        String nextCursor,
        boolean hasMore
    ) {}
}
