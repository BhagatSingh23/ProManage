package com.promanage.user;

import com.promanage.team.TeamRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class EmployeeDtos {

    private EmployeeDtos() {}

    public record CreateEmployeeRequest(
        @NotBlank @Email String email,
        @NotBlank @Size(max = 150) String fullName,
        @Size(max = 150) String jobTitle,
        @Size(max = 150) String department,
        @Size(max = 100) String githubUsername
    ) {}

    public record UpdateEmployeeRequest(
        @Size(min = 1, max = 150) String fullName,
        @Size(max = 150) String jobTitle,
        @Size(max = 150) String department,
        @Size(max = 100) String githubUsername
    ) {}

    public record LeaveEmployeeRequest(
        @Size(max = 250) String reason
    ) {}

    public record EmployeeSummary(
        UUID id,
        UUID projectId,
        UUID userId,
        String email,
        String fullName,
        String jobTitle,
        String department,
        String githubUsername,
        EmployeeStatus status,
        Instant createdAt
    ) {}

    public record EmployeeTeamAssignment(
        UUID teamId,
        String teamName,
        String teamSlug,
        TeamRole role
    ) {}

    public record EmployeeDetailResponse(
        UUID id,
        UUID projectId,
        UUID userId,
        String email,
        String fullName,
        String jobTitle,
        String department,
        String githubUsername,
        EmployeeStatus status,
        Instant createdAt,
        List<EmployeeTeamAssignment> teams
    ) {}
}
