package com.promanage.user;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class UserAdminDtos {

    private UserAdminDtos() {}

    public record InviteEmployeeRequest(
        @NotBlank @Email String email,
        @NotBlank @Size(max = 150) String fullName,
        @Size(max = 150) String jobTitle,
        @Size(max = 150) String department,
        @Size(max = 100) String githubUsername
    ) {}

    public record InviteEmployeeResponse(
        UUID userId,
        UUID employeeId,
        UUID projectId,
        String email,
        GlobalRole globalRole,
        UserStatus status
    ) {}

    public record SuspendUserRequest(
        @Size(max = 250) String reason
    ) {}

    public record UserStatusResponse(
        UUID userId,
        UserStatus status,
        Instant suspendedAt
    ) {}
}
