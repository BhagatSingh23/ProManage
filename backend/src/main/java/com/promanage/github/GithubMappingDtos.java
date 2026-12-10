package com.promanage.github;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class GithubMappingDtos {

    private GithubMappingDtos() {}

    /**
     * An empty list means "no restriction". A null list is treated as empty.
     */
    public record UpsertMappingRequest(
        List<String> eventTypes,
        List<String> branchPatterns,
        List<String> labels
    ) {}

    public record MappingResponse(
        UUID id,
        UUID projectId,
        UUID repositoryId,
        UUID teamId,
        String teamName,
        List<String> eventTypes,
        List<String> branchPatterns,
        List<String> labels,
        Instant createdAt,
        Instant updatedAt
    ) {}
}
