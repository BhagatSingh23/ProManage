package com.promanage.user;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.auth.RefreshTokenRepository;
import com.promanage.chat.UserSuspendedApplicationEvent;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.common.web.PageResponse;
import com.promanage.project.MembershipStatus;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectMembershipEntity;
import com.promanage.project.ProjectMembershipRepository;
import com.promanage.project.ProjectRepository;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamMembershipEntity;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRepository;
import com.promanage.user.EmployeeDtos.CreateEmployeeRequest;
import com.promanage.user.EmployeeDtos.EmployeeDetailResponse;
import com.promanage.user.EmployeeDtos.EmployeeSummary;
import com.promanage.user.EmployeeDtos.EmployeeTeamAssignment;
import com.promanage.user.EmployeeDtos.LeaveEmployeeRequest;
import com.promanage.user.EmployeeDtos.UpdateEmployeeRequest;
import com.promanage.user.UserAdminDtos.InviteEmployeeRequest;
import com.promanage.user.UserAdminDtos.InviteEmployeeResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class EmployeeService {

    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final ProjectRepository projectRepository;
    private final ProjectMembershipRepository projectMembershipRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final TeamRepository teamRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public EmployeeService(
        EmployeeRepository employeeRepository,
        UserRepository userRepository,
        ProjectRepository projectRepository,
        ProjectMembershipRepository projectMembershipRepository,
        TeamMembershipRepository teamMembershipRepository,
        TeamRepository teamRepository,
        RefreshTokenRepository refreshTokenRepository,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        ApplicationEventPublisher eventPublisher,
        Clock clock
    ) {
        this.employeeRepository = employeeRepository;
        this.userRepository = userRepository;
        this.projectRepository = projectRepository;
        this.projectMembershipRepository = projectMembershipRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.teamRepository = teamRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<EmployeeSummary> listEmployees(
        EmployeeStatus status,
        String query,
        int page,
        int size
    ) {
        ProjectEntity project = projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));
        int boundedPage = Math.max(0, page);
        int boundedSize = Math.min(100, Math.max(1, size));
        String normalizedQuery = query == null ? "" : query.trim();
        Page<EmployeeEntity> result = employeeRepository.searchByProject(
            project.getId(),
            status,
            normalizedQuery,
            PageRequest.of(boundedPage, boundedSize)
        );
        return PageResponse.from(result.map(this::toSummary));
    }

    @Transactional(readOnly = true)
    public EmployeeDetailResponse getMyEmployee(AuthenticatedUser actor) {
        EmployeeEntity employee = employeeRepository.findByUserId(actor.userId())
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee profile not found."));
        return buildEmployeeDetail(employee);
    }

    @Transactional(readOnly = true)
    public EmployeeDetailResponse getEmployee(AuthenticatedUser actor, UUID employeeId) {
        EmployeeEntity employee = employeeRepository.findById(employeeId)
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee not found."));

        boolean isSelf = employee.getUserId() != null && employee.getUserId().equals(actor.userId());
        if (actor.globalRole() != GlobalRole.PM && !isSelf) {
            throw ApiException.forbidden(
                "forbidden",
                "Forbidden",
                "You can only view your own employee profile."
            );
        }

        return buildEmployeeDetail(employee);
    }

    private EmployeeDetailResponse buildEmployeeDetail(EmployeeEntity employee) {
        List<TeamMembershipEntity> activeMemberships = teamMembershipRepository
            .findAllByEmployeeIdAndStatus(employee.getId(), TeamMembershipStatus.ACTIVE);
        Map<UUID, TeamEntity> teamsById = teamRepository.findAllById(
            activeMemberships.stream().map(TeamMembershipEntity::getTeamId).toList()
        ).stream().collect(Collectors.toMap(TeamEntity::getId, Function.identity()));

        List<EmployeeTeamAssignment> assignments = activeMemberships.stream()
            .map(m -> {
                TeamEntity team = teamsById.get(m.getTeamId());
                return new EmployeeTeamAssignment(
                    m.getTeamId(),
                    team != null ? team.getName() : "",
                    team != null ? team.getSlug() : "",
                    m.getRole()
                );
            })
            .toList();

        return new EmployeeDetailResponse(
            employee.getId(),
            employee.getProjectId(),
            employee.getUserId(),
            employee.getEmail(),
            employee.getFullName(),
            employee.getJobTitle(),
            employee.getDepartment(),
            employee.getGithubUsername(),
            employee.getStatus(),
            employee.getCreatedAt(),
            assignments
        );
    }

    @Transactional
    public EmployeeSummary createUnlinkedEmployee(
        AuthenticatedUser actor,
        CreateEmployeeRequest req,
        String clientIp
    ) {
        ProjectEntity project = requireProject();
        String email = req.email().trim().toLowerCase(Locale.ROOT);
        String githubUsername = normalizeOptional(req.githubUsername());

        if (userRepository.findByEmailIgnoreCase(email).isPresent()
            || employeeRepository.existsByProjectIdAndEmailIgnoreCase(project.getId(), email)) {
            throw ApiException.conflict(
                "employee-already-exists",
                "Conflict",
                "An employee or user with that email already exists."
            );
        }
        if (githubUsername != null
            && employeeRepository.existsByProjectIdAndGithubUsernameIgnoreCase(project.getId(), githubUsername)) {
            throw ApiException.conflict(
                "github-username-conflict",
                "Conflict",
                "An employee with that GitHub username already exists."
            );
        }

        Instant now = Instant.now(clock);
        UUID employeeId = UUID.randomUUID();
        EmployeeEntity employee = new EmployeeEntity();
        employee.setId(employeeId);
        employee.setProjectId(project.getId());
        employee.setUserId(null);
        employee.setEmail(email);
        employee.setFullName(req.fullName().trim());
        employee.setJobTitle(normalizeOptional(req.jobTitle()));
        employee.setDepartment(normalizeOptional(req.department()));
        employee.setGithubUsername(githubUsername);
        employee.setStatus(EmployeeStatus.UNINVITED);
        employee.setCreatedAt(now);
        employee.setUpdatedAt(now);
        employeeRepository.saveAndFlush(employee);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "EMPLOYEE_CREATED",
            "EMPLOYEE",
            employeeId.toString(),
            clientIp,
            Map.of("email", email, "status", EmployeeStatus.UNINVITED.name())
        );

        outboxPublisher.enqueue(
            project.getId(),
            "EMPLOYEE",
            employeeId.toString(),
            employeeId.toString(),
            OutboxEventType.EMPLOYEE_CREATED,
            Map.of("employeeId", employeeId.toString())
        );

        return toSummary(employee);
    }

    @Transactional
    public InviteEmployeeResponse inviteExistingEmployee(
        AuthenticatedUser actor,
        UUID employeeId,
        String clientIp
    ) {
        EmployeeEntity employee = employeeRepository.findById(employeeId)
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee not found."));

        if (employee.getStatus() != EmployeeStatus.UNINVITED || employee.getUserId() != null) {
            throw ApiException.conflict(
                "employee-already-invited",
                "Conflict",
                "Employee has already been invited or activated."
            );
        }
        if (userRepository.findByEmailIgnoreCase(employee.getEmail()).isPresent()) {
            throw ApiException.conflict(
                "user-already-exists",
                "Conflict",
                "A user with that email already exists."
            );
        }

        Instant now = Instant.now(clock);
        UUID userId = UUID.randomUUID();

        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setEmail(employee.getEmail());
        user.setFullName(employee.getFullName());
        user.setGlobalRole(GlobalRole.EMPLOYEE);
        user.setStatus(UserStatus.PENDING_ACTIVATION);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        userRepository.saveAndFlush(user);

        employee.setUserId(userId);
        employee.setStatus(EmployeeStatus.INVITED);
        employee.setUpdatedAt(now);
        employeeRepository.saveAndFlush(employee);

        ProjectMembershipEntity membership = new ProjectMembershipEntity();
        membership.setId(UUID.randomUUID());
        membership.setProjectId(employee.getProjectId());
        membership.setUserId(userId);
        membership.setRole(GlobalRole.EMPLOYEE);
        membership.setStatus(MembershipStatus.ACTIVE);
        membership.setCreatedAt(now);
        membership.setUpdatedAt(now);
        projectMembershipRepository.save(membership);

        auditService.record(
            employee.getProjectId(),
            actor.userId(),
            actor.email(),
            "EMPLOYEE_INVITED",
            "USER",
            userId.toString(),
            clientIp,
            Map.of("employeeId", employeeId.toString(), "globalRole", GlobalRole.EMPLOYEE.name())
        );

        outboxPublisher.enqueue(
            employee.getProjectId(),
            "USER",
            userId.toString(),
            userId.toString(),
            OutboxEventType.USER_ACTIVATION_EMAIL,
            Map.of("userId", userId.toString())
        );

        return new InviteEmployeeResponse(
            userId,
            employeeId,
            employee.getProjectId(),
            employee.getEmail(),
            GlobalRole.EMPLOYEE,
            UserStatus.PENDING_ACTIVATION
        );
    }

    @Transactional
    public InviteEmployeeResponse createAndInviteEmployee(
        AuthenticatedUser actor,
        InviteEmployeeRequest req,
        String clientIp
    ) {
        EmployeeSummary created = createUnlinkedEmployee(
            actor,
            new CreateEmployeeRequest(
                req.email(),
                req.fullName(),
                req.jobTitle(),
                req.department(),
                req.githubUsername()
            ),
            clientIp
        );
        return inviteExistingEmployee(actor, created.id(), clientIp);
    }

    @Transactional
    public EmployeeSummary updateEmployee(
        AuthenticatedUser actor,
        UUID employeeId,
        UpdateEmployeeRequest req,
        String clientIp
    ) {
        EmployeeEntity employee = employeeRepository.findById(employeeId)
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee not found."));

        if (employee.getStatus() == EmployeeStatus.LEFT) {
            throw ApiException.conflict(
                "employee-already-left",
                "Conflict",
                "Cannot update an employee who has left."
            );
        }

        Instant now = Instant.now(clock);
        if (StringUtils.hasText(req.fullName())) {
            String fullName = req.fullName().trim();
            employee.setFullName(fullName);
            if (employee.getUserId() != null) {
                userRepository.findById(employee.getUserId()).ifPresent(u -> {
                    u.setFullName(fullName);
                    u.setUpdatedAt(now);
                    userRepository.save(u);
                });
            }
        }
        if (req.jobTitle() != null) {
            employee.setJobTitle(normalizeOptional(req.jobTitle()));
        }
        if (req.department() != null) {
            employee.setDepartment(normalizeOptional(req.department()));
        }
        if (req.githubUsername() != null) {
            String gh = normalizeOptional(req.githubUsername());
            if (gh != null
                && !gh.equalsIgnoreCase(employee.getGithubUsername())
                && employeeRepository.existsByProjectIdAndGithubUsernameIgnoreCase(employee.getProjectId(), gh)) {
                throw ApiException.conflict(
                    "github-username-conflict",
                    "Conflict",
                    "An employee with that GitHub username already exists."
                );
            }
            employee.setGithubUsername(gh);
        }
        employee.setUpdatedAt(now);
        employeeRepository.saveAndFlush(employee);

        auditService.record(
            employee.getProjectId(),
            actor.userId(),
            actor.email(),
            "EMPLOYEE_UPDATED",
            "EMPLOYEE",
            employeeId.toString(),
            clientIp,
            Map.of()
        );

        outboxPublisher.enqueue(
            employee.getProjectId(),
            "EMPLOYEE",
            employeeId.toString(),
            employeeId.toString(),
            OutboxEventType.EMPLOYEE_UPDATED,
            Map.of("employeeId", employeeId.toString())
        );

        return toSummary(employee);
    }

    @Transactional
    public EmployeeSummary markEmployeeLeft(
        AuthenticatedUser actor,
        UUID employeeId,
        LeaveEmployeeRequest req,
        String clientIp
    ) {
        EmployeeEntity employee = employeeRepository.findById(employeeId)
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee not found."));

        if (employee.getStatus() == EmployeeStatus.LEFT) {
            throw ApiException.conflict(
                "employee-already-left",
                "Conflict",
                "Employee has already left."
            );
        }

        if (employee.getUserId() != null) {
            UserEntity linkedUser = userRepository.findById(employee.getUserId()).orElse(null);
            if (linkedUser != null && linkedUser.getGlobalRole() == GlobalRole.PM) {
                throw ApiException.conflict(
                    "pm-transfer-required",
                    "Conflict",
                    "Transfer the Project Manager role before marking the PM as left."
                );
            }
        }

        if (teamMembershipRepository.isActiveLeadOfAnyActiveTeam(employeeId)) {
            throw ApiException.conflict(
                "lead-reassignment-required",
                "Conflict",
                "Employee currently leads one or more active teams. Reassign leadership first."
            );
        }

        Instant now = Instant.now(clock);
        employee.setStatus(EmployeeStatus.LEFT);
        employee.setUpdatedAt(now);
        employeeRepository.saveAndFlush(employee);

        List<TeamMembershipEntity> activeTeamMemberships = teamMembershipRepository
            .findAllByEmployeeIdAndStatus(employeeId, TeamMembershipStatus.ACTIVE);
        for (TeamMembershipEntity tm : activeTeamMemberships) {
            tm.setStatus(TeamMembershipStatus.REMOVED);
            tm.setRemovedAt(now);
            tm.setUpdatedAt(now);
            teamMembershipRepository.save(tm);

            auditService.record(
                employee.getProjectId(),
                actor.userId(),
                actor.email(),
                "TEAM_MEMBER_REMOVED",
                "TEAM",
                tm.getTeamId().toString(),
                clientIp,
                Map.of("employeeId", employeeId.toString(), "reason", "EMPLOYEE_LEFT")
            );
            outboxPublisher.enqueue(
                employee.getProjectId(),
                "TEAM",
                tm.getTeamId().toString(),
                tm.getTeamId().toString(),
                OutboxEventType.TEAM_MEMBER_REMOVED,
                Map.of("teamId", tm.getTeamId().toString(), "employeeId", employeeId.toString())
            );
        }

        if (employee.getUserId() != null) {
            UUID userId = employee.getUserId();
            projectMembershipRepository
                .findByProjectIdAndUserId(employee.getProjectId(), userId)
                .ifPresent(pm -> {
                    if (pm.getStatus() != MembershipStatus.REMOVED) {
                        pm.setStatus(MembershipStatus.REMOVED);
                        pm.setUpdatedAt(now);
                        projectMembershipRepository.save(pm);
                    }
                });

            userRepository.findById(userId).ifPresent(user -> {
                user.setStatus(UserStatus.SUSPENDED);
                if (user.getSuspendedAt() == null) {
                    user.setSuspendedAt(now);
                }
                user.setActivationTokenHash(null);
                user.setActivationTokenExpiresAt(null);
                user.setPasswordResetTokenHash(null);
                user.setPasswordResetTokenExpiresAt(null);
                user.setUpdatedAt(now);
                userRepository.save(user);
            });

            refreshTokenRepository.revokeAllByUserId(userId, now, "EMPLOYEE_LEFT");
            eventPublisher.publishEvent(new UserSuspendedApplicationEvent(userId, "Employee left the organization."));
        }

        String reason = req != null && req.reason() != null ? req.reason().trim() : "";
        auditService.record(
            employee.getProjectId(),
            actor.userId(),
            actor.email(),
            "EMPLOYEE_LEFT",
            "EMPLOYEE",
            employeeId.toString(),
            clientIp,
            Map.of("reason", reason)
        );
        outboxPublisher.enqueue(
            employee.getProjectId(),
            "EMPLOYEE",
            employeeId.toString(),
            employeeId.toString(),
            OutboxEventType.EMPLOYEE_LEFT,
            Map.of("employeeId", employeeId.toString())
        );

        return toSummary(employee);
    }

    private ProjectEntity requireProject() {
        return projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.conflict(
                "project-not-initialized",
                "Project Required",
                "A project must be created before managing employees."
            ));
    }

    private String normalizeOptional(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private EmployeeSummary toSummary(EmployeeEntity e) {
        return new EmployeeSummary(
            e.getId(),
            e.getProjectId(),
            e.getUserId(),
            e.getEmail(),
            e.getFullName(),
            e.getJobTitle(),
            e.getDepartment(),
            e.getGithubUsername(),
            e.getStatus(),
            e.getCreatedAt()
        );
    }
}
