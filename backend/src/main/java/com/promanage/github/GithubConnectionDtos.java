package com.promanage.github;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class GithubConnectionDtos {

    private GithubConnectionDtos() {}

    public record CreateConnectionRequest(
        @NotBlank(message = "Connection name is required.")
        @Size(max = 150, message = "Connection name must be at most 150 characters.")
        String name,
        Boolean notifyUnassignedRepoEvents
    ) {}

    public record UpdateConnectionRequest(
        @Size(min = 1, max = 150, message = "Connection name must be between 1 and 150 characters.")
        String name,
        GithubConnectionStatus status,
        Boolean notifyUnassignedRepoEvents
    ) {}

    public record ConnectionResponse(
        UUID id,
        UUID projectId,
        String name,
        GithubConnectionStatus status,
        boolean notifyUnassignedRepoEvents,
        boolean secretUnreadable,
        String webhookPath,
        Instant secretCreatedAt,
        Instant createdAt,
        Instant updatedAt
    ) {}

    public record CreateConnectionResponse(ConnectionResponse connection, String secret) {}

    public record RotateSecretResponse(String secret, Instant secretCreatedAt) {}

    public record CreateRepositoryRequest(
        @NotNull(message = "githubRepoId is required.")
        @Positive(message = "githubRepoId must be a positive number.")
        Long githubRepoId,
        @NotBlank(message = "Repository full name is required.")
        @Size(max = 200, message = "Repository full name must be at most 200 characters.")
        String fullName
    ) {}

    public record RepositoryResponse(
        UUID id,
        UUID connectionId,
        Long githubRepoId,
        String fullName,
        Instant createdAt,
        Instant updatedAt
    ) {}
}
