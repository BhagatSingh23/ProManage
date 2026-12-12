package com.promanage.auth;

import com.promanage.auth.AuthDtos.ActivateRequest;
import com.promanage.auth.AuthDtos.ActivationResponse;
import com.promanage.auth.AuthDtos.AuthResponse;
import com.promanage.auth.AuthDtos.ChangePasswordRequest;
import com.promanage.auth.AuthDtos.LoginRequest;
import com.promanage.auth.AuthDtos.LogoutRequest;
import com.promanage.auth.AuthDtos.MessageResponse;
import com.promanage.auth.AuthDtos.PasswordResetConfirmRequest;
import com.promanage.auth.AuthDtos.PasswordResetRequest;
import com.promanage.auth.AuthDtos.RefreshRequest;
import com.promanage.auth.AuthDtos.UserSummary;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.config.AppProperties;
import com.promanage.project.MembershipStatus;
import com.promanage.project.ProjectMembershipEntity;
import com.promanage.project.ProjectMembershipRepository;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.EmployeeStatus;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import com.promanage.user.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectMembershipRepository membershipRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TokenCodec tokenCodec;
    private final LoginRateLimiter loginRateLimiter;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final AppProperties properties;
    private final Clock clock;
    private final String dummyPasswordHash;

    public AuthService(
        UserRepository userRepository,
        EmployeeRepository employeeRepository,
        ProjectMembershipRepository membershipRepository,
        RefreshTokenRepository refreshTokenRepository,
        PasswordEncoder passwordEncoder,
        JwtService jwtService,
        TokenCodec tokenCodec,
        LoginRateLimiter loginRateLimiter,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        AppProperties properties,
        Clock clock
    ) {
        this.userRepository = userRepository;
        this.employeeRepository = employeeRepository;
        this.membershipRepository = membershipRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.tokenCodec = tokenCodec;
        this.loginRateLimiter = loginRateLimiter;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.properties = properties;
        this.clock = clock;
        this.dummyPasswordHash = passwordEncoder.encode("dummy-constant-time-check-password");
    }

    @Transactional
    public AuthResponse login(LoginRequest req, String clientIp, String userAgent) {
        String normalizedEmail = req.email().trim().toLowerCase(Locale.ROOT);
        loginRateLimiter.checkAndConsume(clientIp, normalizedEmail);

        UserEntity user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        if (user == null || user.getStatus() != UserStatus.ACTIVE || user.getPasswordHash() == null) {
            passwordEncoder.matches(req.password(), dummyPasswordHash);
            throw uniformInvalidCredentials();
        }
        if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw uniformInvalidCredentials();
        }

        Instant now = Instant.now(clock);
        user.setLastLoginAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);

        UUID familyId = UUID.randomUUID();
        String rawRefreshToken = issueAndStoreRefreshToken(user.getId(), familyId, now, clientIp, userAgent);
        String accessToken = jwtService.issueAccessToken(user.getId(), user.getEmail(), user.getGlobalRole());
        UserSummary summary = toUserSummary(user);

        auditService.record(
            summary.projectId(),
            user.getId(),
            user.getEmail(),
            "USER_LOGIN_SUCCEEDED",
            "USER",
            user.getId().toString(),
            clientIp,
            Map.of("familyId", familyId.toString())
        );

        return new AuthResponse(
            accessToken,
            rawRefreshToken,
            "Bearer",
            properties.getSecurity().getJwt().getAccessTokenTtl().toSeconds(),
            summary
        );
    }

    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse refresh(RefreshRequest req, String clientIp, String userAgent) {
        String tokenHash = tokenCodec.sha256Hex(req.refreshToken().trim());
        RefreshTokenEntity existing = refreshTokenRepository.findByTokenHashForUpdate(tokenHash)
            .orElseThrow(() -> ApiException.unauthorized(
                "invalid-refresh-token",
                "Unauthorized",
                "Refresh token is invalid."
            ));

        Instant now = Instant.now(clock);
        if (existing.getRevokedAt() != null) {
            throw ApiException.unauthorized(
                "refresh-token-revoked",
                "Unauthorized",
                "Refresh token has been revoked."
            );
        }

        if (existing.getUsedAt() != null) {
            Instant graceDeadline = existing.getUsedAt().plus(
                properties.getSecurity().getJwt().getRefreshGraceWindow()
            );
            if (!now.isAfter(graceDeadline)) {
                // Within 10s grace window: reject without revoking the token family
                throw ApiException.unauthorized(
                    "refresh-token-already-rotated",
                    "Unauthorized",
                    "Refresh token was already rotated."
                );
            }
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now, "REUSE_DETECTED");
            auditService.record(
                null,
                existing.getUserId(),
                null,
                "REFRESH_TOKEN_REUSE_DETECTED",
                "REFRESH_TOKEN_FAMILY",
                existing.getFamilyId().toString(),
                clientIp,
                Map.of("tokenId", existing.getId().toString())
            );
            throw ApiException.unauthorized(
                "refresh-token-reuse-detected",
                "Unauthorized",
                "Refresh token reuse detected; session revoked."
            );
        }

        if (!existing.getExpiresAt().isAfter(now)) {
            throw ApiException.unauthorized(
                "refresh-token-expired",
                "Unauthorized",
                "Refresh token has expired."
            );
        }

        UserEntity user = userRepository.findById(existing.getUserId()).orElse(null);
        if (user == null || user.getStatus() != UserStatus.ACTIVE) {
            refreshTokenRepository.revokeFamily(existing.getFamilyId(), now, "USER_NOT_ACTIVE");
            throw ApiException.unauthorized(
                "account-inactive",
                "Unauthorized",
                "Account is not active."
            );
        }

        UUID replacementId = UUID.randomUUID();
        String rawNewToken = tokenCodec.generateOpaqueToken();
        RefreshTokenEntity replacement = buildRefreshToken(
            replacementId,
            user.getId(),
            existing.getFamilyId(),
            tokenCodec.sha256Hex(rawNewToken),
            now,
            clientIp,
            userAgent
        );
        refreshTokenRepository.save(replacement);

        existing.setUsedAt(now);
        existing.setReplacedByTokenId(replacementId);
        refreshTokenRepository.save(existing);

        String accessToken = jwtService.issueAccessToken(user.getId(), user.getEmail(), user.getGlobalRole());
        return new AuthResponse(
            accessToken,
            rawNewToken,
            "Bearer",
            properties.getSecurity().getJwt().getAccessTokenTtl().toSeconds(),
            toUserSummary(user)
        );
    }

    @Transactional
    public void logout(AuthenticatedUser principal, LogoutRequest req, String clientIp) {
        String tokenHash = tokenCodec.sha256Hex(req.refreshToken().trim());
        Instant now = Instant.now(clock);
        refreshTokenRepository.findByTokenHash(tokenHash).ifPresent(token -> {
            if (token.getUserId().equals(principal.userId())) {
                refreshTokenRepository.revokeFamily(token.getFamilyId(), now, "USER_LOGOUT");
                auditService.record(
                    null,
                    principal.userId(),
                    principal.email(),
                    "USER_LOGOUT",
                    "REFRESH_TOKEN_FAMILY",
                    token.getFamilyId().toString(),
                    clientIp,
                    Map.of()
                );
            }
        });
    }

    @Transactional
    public ActivationResponse activate(ActivateRequest req, String clientIp) {
        String tokenHash = tokenCodec.sha256Hex(req.token().trim());
        Instant now = Instant.now(clock);

        UserEntity user = userRepository.findByActivationTokenHash(tokenHash).orElse(null);
        if (user == null
            || user.getStatus() != UserStatus.PENDING_ACTIVATION
            || user.getActivationTokenExpiresAt() == null
            || !user.getActivationTokenExpiresAt().isAfter(now)) {
            throw ApiException.badRequest(
                "invalid-activation-token",
                "Invalid Token",
                "Activation token is invalid or has expired."
            );
        }

        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setStatus(UserStatus.ACTIVE);
        user.setActivationTokenHash(null);
        user.setActivationTokenExpiresAt(null);
        if (StringUtils.hasText(req.fullName())) {
            user.setFullName(req.fullName().trim());
        }
        user.setUpdatedAt(now);
        userRepository.save(user);

        EmployeeEntity employee = employeeRepository.findByUserId(user.getId()).orElse(null);
        UUID projectId = null;
        if (employee != null) {
            projectId = employee.getProjectId();
            employee.setStatus(EmployeeStatus.ACTIVE);
            if (StringUtils.hasText(req.fullName())) {
                employee.setFullName(req.fullName().trim());
            }
            employee.setUpdatedAt(now);
            employeeRepository.save(employee);
        }

        auditService.record(
            projectId,
            user.getId(),
            user.getEmail(),
            "USER_ACTIVATED",
            "USER",
            user.getId().toString(),
            clientIp,
            Map.of("globalRole", user.getGlobalRole().name())
        );

        outboxPublisher.enqueue(
            projectId,
            "USER",
            user.getId().toString(),
            user.getId().toString(),
            OutboxEventType.USER_ACTIVATED,
            Map.of("userId", user.getId().toString())
        );

        return new ActivationResponse("Account activated successfully.", toUserSummary(user));
    }

    @Transactional
    public MessageResponse requestPasswordReset(PasswordResetRequest req, String clientIp) {
        String normalizedEmail = req.email().trim().toLowerCase(Locale.ROOT);
        userRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(user -> {
            if (user.getStatus() == UserStatus.ACTIVE) {
                outboxPublisher.enqueue(
                    null,
                    "USER",
                    user.getId().toString(),
                    user.getId().toString(),
                    OutboxEventType.PASSWORD_RESET_EMAIL,
                    Map.of("userId", user.getId().toString())
                );
                auditService.record(
                    null,
                    user.getId(),
                    user.getEmail(),
                    "PASSWORD_RESET_REQUESTED",
                    "USER",
                    user.getId().toString(),
                    clientIp,
                    Map.of()
                );
            }
        });
        return new MessageResponse("If an active account matches that email, password reset instructions have been sent.");
    }

    @Transactional
    public MessageResponse confirmPasswordReset(PasswordResetConfirmRequest req, String clientIp) {
        String tokenHash = tokenCodec.sha256Hex(req.token().trim());
        Instant now = Instant.now(clock);

        UserEntity user = userRepository.findByPasswordResetTokenHash(tokenHash).orElse(null);
        if (user == null
            || user.getStatus() != UserStatus.ACTIVE
            || user.getPasswordResetTokenExpiresAt() == null
            || !user.getPasswordResetTokenExpiresAt().isAfter(now)) {
            throw ApiException.badRequest(
                "invalid-reset-token",
                "Invalid Token",
                "Password reset token is invalid or has expired."
            );
        }

        user.setPasswordHash(passwordEncoder.encode(req.newPassword()));
        user.setPasswordResetTokenHash(null);
        user.setPasswordResetTokenExpiresAt(null);
        user.setUpdatedAt(now);
        userRepository.save(user);

        int revoked = refreshTokenRepository.revokeAllByUserId(user.getId(), now, "PASSWORD_RESET");

        auditService.record(
            null,
            user.getId(),
            user.getEmail(),
            "PASSWORD_RESET_COMPLETED",
            "USER",
            user.getId().toString(),
            clientIp,
            Map.of("revokedSessions", revoked)
        );

        return new MessageResponse("Password has been reset successfully.");
    }

    @Transactional
    public void logoutAll(AuthenticatedUser principal, String clientIp) {
        Instant now = Instant.now(clock);
        int revoked = refreshTokenRepository.revokeAllByUserId(principal.userId(), now, "USER_LOGOUT_ALL");
        auditService.record(
            null,
            principal.userId(),
            principal.email(),
            "USER_LOGOUT_ALL",
            "USER",
            principal.userId().toString(),
            clientIp,
            Map.of("revokedSessions", revoked)
        );
    }

    @Transactional
    public MessageResponse changePassword(
        AuthenticatedUser principal,
        ChangePasswordRequest req,
        String clientIp
    ) {
        UserEntity user = userRepository.findById(principal.userId())
            .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Unauthorized", "User not found."));
        if (user.getPasswordHash() == null
            || !passwordEncoder.matches(req.currentPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest(
                "invalid-current-password",
                "Invalid Password",
                "Current password is incorrect."
            );
        }
        Instant now = Instant.now(clock);
        user.setPasswordHash(passwordEncoder.encode(req.newPassword()));
        user.setUpdatedAt(now);
        userRepository.save(user);

        int revoked = refreshTokenRepository.revokeAllByUserId(user.getId(), now, "PASSWORD_CHANGED");
        auditService.record(
            null,
            user.getId(),
            user.getEmail(),
            "PASSWORD_CHANGED",
            "USER",
            user.getId().toString(),
            clientIp,
            Map.of("revokedSessions", revoked)
        );
        return new MessageResponse("Password changed. Please sign in again.");
    }

    @Transactional(readOnly = true)
    public UserSummary me(AuthenticatedUser principal) {
        UserEntity user = userRepository.findById(principal.userId())
            .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Unauthorized", "User not found."));
        return toUserSummary(user);
    }

    private String issueAndStoreRefreshToken(
        UUID userId,
        UUID familyId,
        Instant now,
        String clientIp,
        String userAgent
    ) {
        UUID id = UUID.randomUUID();
        String rawToken = tokenCodec.generateOpaqueToken();
        RefreshTokenEntity entity = buildRefreshToken(
            id,
            userId,
            familyId,
            tokenCodec.sha256Hex(rawToken),
            now,
            clientIp,
            userAgent
        );
        refreshTokenRepository.save(entity);
        return rawToken;
    }

    private RefreshTokenEntity buildRefreshToken(
        UUID id,
        UUID userId,
        UUID familyId,
        String tokenHash,
        Instant now,
        String clientIp,
        String userAgent
    ) {
        RefreshTokenEntity entity = new RefreshTokenEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setFamilyId(familyId);
        entity.setTokenHash(tokenHash);
        entity.setIssuedAt(now);
        entity.setExpiresAt(now.plus(properties.getSecurity().getJwt().getRefreshTokenTtl()));
        entity.setCreatedByIp(clientIp);
        entity.setUserAgent(truncateUserAgent(userAgent));
        return entity;
    }

    private UserSummary toUserSummary(UserEntity user) {
        ProjectMembershipEntity membership = membershipRepository
            .findFirstByUserIdAndStatusOrderByCreatedAtAsc(user.getId(), MembershipStatus.ACTIVE)
            .orElse(null);
        UUID projectId = membership != null ? membership.getProjectId() : null;
        GlobalRole projectRole = membership != null ? membership.getRole() : null;
        return new UserSummary(
            user.getId(),
            user.getEmail(),
            user.getFullName(),
            user.getGlobalRole(),
            user.getStatus(),
            projectId,
            projectRole
        );
    }

    private ApiException uniformInvalidCredentials() {
        return ApiException.unauthorized(
            "invalid-credentials",
            "Authentication Failed",
            "Invalid email or password."
        );
    }

    private String truncateUserAgent(String userAgent) {
        if (userAgent == null) {
            return null;
        }
        return userAgent.length() > 512 ? userAgent.substring(0, 512) : userAgent;
    }
}
