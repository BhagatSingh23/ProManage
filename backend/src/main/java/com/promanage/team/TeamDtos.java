package com.promanage.team;

import com.promanage.project.ProjectDtos.ProjectPmSummary;
import com.promanage.user.EmployeeStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TeamDtos {

    private TeamDtos() {}

    public record CreateTeamRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank
        @Size(min = 2, max = 100)
        @Pattern(
            regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
            message = "must be lowercase alphanumeric with hyphens"
        )
        String slug,
        @Size(max = 2000) String description,
        UUID leadEmployeeId
    ) {}

    public record UpdateTeamRequest(
        @Size(min = 1, max = 100) String name,
        @Size(max = 2000) String description
    ) {}

    public record AddTeamMemberRequest(
        @NotNull UUID employeeId,
        @NotNull TeamRole role
    ) {}

    public record UpdateMemberRoleRequest(
        @NotNull TeamRole role
    ) {}

    public enum PreviousLeadRole {
        SENIOR,
        ENGINEER,
        REMOVE
    }

    public record AssignLeadRequest(
        @NotNull UUID employeeId,
        PreviousLeadRole previousLeadRole
    ) {}

    public record TransferMemberRequest(
        @NotNull UUID fromTeamId,
        @NotNull UUID toTeamId,
        @NotNull UUID employeeId,
        TeamRole toRole,
        UUID replacementLeadEmployeeId
    ) {}

    public record TeamMemberResponse(
        UUID employeeId,
        UUID userId,
        String email,
        String fullName,
        String jobTitle,
        String department,
        String githubUsername,
        EmployeeStatus employeeStatus,
        TeamRole role,
        Instant joinedAt
    ) {}

    public record TeamSummary(
        UUID id,
        UUID projectId,
        String name,
        String slug,
        String description,
        TeamStatus status,
        TeamMemberResponse lead,
        TeamRole myRole,
        int memberCount,
        Instant createdAt,
        Instant archivedAt
    ) {}

    public record TeamDetailResponse(
        UUID id,
        UUID projectId,
        String name,
        String slug,
        String description,
        TeamStatus status,
        TeamMemberResponse lead,
        List<TeamMemberResponse> members,
        Instant createdAt,
        Instant archivedAt
    ) {}

    public record ProjectHierarchyResponse(
        UUID projectId,
        String projectName,
        String projectSlug,
        ProjectPmSummary pm,
        List<TeamDetailResponse> teams
    ) {}
}
