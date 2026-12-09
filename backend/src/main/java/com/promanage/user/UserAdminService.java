package com.promanage.user;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.auth.RefreshTokenRepository;
import com.promanage.chat.UserSuspendedApplicationEvent;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.project.MembershipStatus;
import com.promanage.project.ProjectMembershipRepository;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.user.UserAdminDtos.InviteEmployeeRequest;
import com.promanage.user.UserAdminDtos.InviteEmployeeResponse;
import com.promanage.user.UserAdminDtos.SuspendUserRequest;
import com.promanage.user.UserAdminDtos.UserStatusResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserAdminService {

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeService employeeService;
    private final ProjectMembershipRepository membershipRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public UserAdminService(
        UserRepository userRepository,
        EmployeeRepository employeeRepository,
        EmployeeService employeeService,
        ProjectMembershipRepository membershipRepository,
        TeamMembershipRepository teamMembershipRepository,
        RefreshTokenRepository refreshTokenRepository,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        ApplicationEventPublisher eventPublisher,
        Clock clock
    ) {
        this.userRepository = userRepository;
        this.employeeRepository = employeeRepository;
        this.employeeService = employeeService;
        this.membershipRepository = membershipRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional
    public InviteEmployeeResponse inviteEmployee(
        AuthenticatedUser actor,
        InviteEmployeeRequest req,
        String clientIp
    ) {
        return employeeService.createAndInviteEmployee(actor, req, clientIp);
    }

    @Transactional
    public UserStatusResponse suspendUser(
        AuthenticatedUser actor,
        UUID targetUserId,
        SuspendUserRequest req,
        String clientIp
    ) {
        if (actor.userId().equals(targetUserId)) {
            throw ApiException.conflict(
                "cannot-suspend-self",
                "Conflict",
                "You cannot suspend your own account."
            );
        }

        UserEntity user = userRepository.findById(targetUserId)
            .orElseThrow(() -> ApiException.notFound("user-not-found", "Not Found", "User not found."));

        if (user.getStatus() == UserStatus.SUSPENDED) {
            throw ApiException.conflict("user-already-suspended", "Conflict", "User is already suspended.");
        }

        EmployeeEntity employee = employeeRepository.findByUserId(targetUserId).orElse(null);
        if (employee != null && teamMembershipRepository.isActiveLeadOfAnyActiveTeam(employee.getId())) {
            throw ApiException.conflict(
                "lead-reassignment-required",
                "Conflict",
                "Cannot suspend a user who is currently an active team lead. Reassign leadership first."
            );
        }

        Instant now = Instant.now(clock);
        user.setStatus(UserStatus.SUSPENDED);
        user.setSuspendedAt(now);
        user.setActivationTokenHash(null);
        user.setActivationTokenExpiresAt(null);
        user.setPasswordResetTokenHash(null);
        user.setPasswordResetTokenExpiresAt(null);
        user.setUpdatedAt(now);
        userRepository.save(user);

        UUID projectId = null;
        if (employee != null) {
            projectId = employee.getProjectId();
            employee.setStatus(EmployeeStatus.SUSPENDED);
            employee.setUpdatedAt(now);
            employeeRepository.save(employee);
        }

        membershipRepository.findFirstByUserIdAndStatusOrderByCreatedAtAsc(targetUserId, MembershipStatus.ACTIVE)
            .ifPresent(membership -> {
                membership.setStatus(MembershipStatus.SUSPENDED);
                membership.setUpdatedAt(now);
                membershipRepository.save(membership);
            });

        int revokedTokens = refreshTokenRepository.revokeAllByUserId(targetUserId, now, "USER_SUSPENDED");

        String reason = req != null && req.reason() != null ? req.reason().trim() : "";
        auditService.record(
            projectId,
            actor.userId(),
            actor.email(),
            "USER_SUSPENDED",
            "USER",
            targetUserId.toString(),
            clientIp,
            Map.of("reason", reason, "revokedSessions", revokedTokens)
        );

        outboxPublisher.enqueue(
            projectId,
            "USER",
            targetUserId.toString(),
            targetUserId.toString(),
            OutboxEventType.USER_SUSPENDED,
            Map.of("userId", targetUserId.toString())
        );
        eventPublisher.publishEvent(new UserSuspendedApplicationEvent(targetUserId, "User suspended."));

        return new UserStatusResponse(targetUserId, UserStatus.SUSPENDED, now);
    }

    @Transactional
    public UserStatusResponse reactivateUser(
        AuthenticatedUser actor,
        UUID targetUserId,
        String clientIp
    ) {
        UserEntity user = userRepository.findById(targetUserId)
            .orElseThrow(() -> ApiException.notFound("user-not-found", "Not Found", "User not found."));

        if (user.getStatus() != UserStatus.SUSPENDED) {
            throw ApiException.conflict("user-not-suspended", "Conflict", "User is not currently suspended.");
        }

        Instant now = Instant.now(clock);
        EmployeeEntity employee = employeeRepository.findByUserId(targetUserId).orElse(null);
        if (employee != null && employee.getStatus() == EmployeeStatus.LEFT) {
            throw ApiException.conflict(
                "employee-already-left",
                "Conflict",
                "Cannot reactivate a user whose employee record has left."
            );
        }

        UserStatus restoredStatus = user.getPasswordHash() != null
            ? UserStatus.ACTIVE
            : UserStatus.PENDING_ACTIVATION;
        user.setStatus(restoredStatus);
        user.setSuspendedAt(null);
        user.setUpdatedAt(now);
        userRepository.save(user);

        UUID projectId = null;
        if (employee != null) {
            projectId = employee.getProjectId();
            employee.setStatus(restoredStatus == UserStatus.ACTIVE ? EmployeeStatus.ACTIVE : EmployeeStatus.INVITED);
            employee.setUpdatedAt(now);
            employeeRepository.save(employee);
        }

        membershipRepository.findFirstByUserIdAndStatusOrderByCreatedAtAsc(targetUserId, MembershipStatus.SUSPENDED)
            .ifPresent(membership -> {
                membership.setStatus(MembershipStatus.ACTIVE);
                membership.setUpdatedAt(now);
                membershipRepository.save(membership);
            });

        auditService.record(
            projectId,
            actor.userId(),
            actor.email(),
            "USER_REACTIVATED",
            "USER",
            targetUserId.toString(),
            clientIp,
            Map.of("restoredStatus", restoredStatus.name())
        );

        outboxPublisher.enqueue(
            projectId,
            "USER",
            targetUserId.toString(),
            targetUserId.toString(),
            OutboxEventType.USER_REACTIVATED,
            Map.of("userId", targetUserId.toString())
        );

        return new UserStatusResponse(targetUserId, restoredStatus, null);
    }
}
