package com.promanage.project;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class ProjectDtos {

    private ProjectDtos() {}

    public record CreateProjectRequest(
        @NotBlank @Size(max = 150) String name,
        @NotBlank
        @Size(min = 2, max = 100)
        @Pattern(
            regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
            message = "must be lowercase alphanumeric with hyphens"
        )
        String slug,
        @Size(max = 2000) String description
    ) {}

    public record UpdateProjectRequest(
        @Size(min = 1, max = 150, message = "Project name must be 1 to 150 characters.")
        String name,
        @Size(max = 2000, message = "Project description must be at most 2000 characters.")
        String description,
        Boolean clearDescription
    ) {}

    public record TransferPmRequest(
        @NotNull UUID targetEmployeeId
    ) {}

    public record ProjectPmSummary(
        UUID userId,
        String email,
        String fullName
    ) {}

    public record ProjectResponse(
        UUID id,
        String name,
        String slug,
        String description,
        ProjectPmSummary pm,
        Map<String, Object> settings,
        Instant createdAt
    ) {}
}
