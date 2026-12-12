package com.promanage.auth;

import com.promanage.user.GlobalRole;
import com.promanage.user.UserStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {}

    public record LoginRequest(
        @NotBlank @Email String email,
        @NotBlank String password
    ) {}

    public record RefreshRequest(
        @NotBlank String refreshToken
    ) {}

    public record LogoutRequest(
        @NotBlank String refreshToken
    ) {}

    public record ActivateRequest(
        @NotBlank String token,
        @NotBlank @Size(min = 8, max = 128) String password,
        @Size(max = 150) String fullName
    ) {}

    public record PasswordResetRequest(
        @NotBlank @Email String email
    ) {}

    public record PasswordResetConfirmRequest(
        @NotBlank String token,
        @NotBlank @Size(min = 8, max = 128) String newPassword
    ) {}

    public record ChangePasswordRequest(
        @NotBlank String currentPassword,
        @NotBlank @Size(min = 8, max = 128) String newPassword
    ) {}

    public record UserSummary(
        UUID id,
        String email,
        String fullName,
        GlobalRole globalRole,
        UserStatus status,
        UUID projectId,
        GlobalRole projectRole
    ) {}

    public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresInSeconds,
        UserSummary user
    ) {}

    public record MessageResponse(
        String message
    ) {}

    public record ActivationResponse(
        String message,
        UserSummary user
    ) {}
}
