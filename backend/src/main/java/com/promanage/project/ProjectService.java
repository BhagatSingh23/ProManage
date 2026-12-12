package com.promanage.project;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.project.ProjectDtos.CreateProjectRequest;
import com.promanage.project.ProjectDtos.ProjectPmSummary;
import com.promanage.project.ProjectDtos.ProjectResponse;
import com.promanage.project.ProjectDtos.TransferPmRequest;
import com.promanage.project.ProjectDtos.UpdateProjectRequest;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamMembershipEntity;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRepository;
import com.promanage.team.TeamRole;
import com.promanage.team.TeamStatus;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.EmployeeStatus;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserEntity;
import com.promanage.user.UserRepository;
import com.promanage.user.UserStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class ProjectService {

    private static final List<String> DEFAULT_TEAM_NAMES = List.of(
        "Frontend",
        "Backend",
        "Database",
        "DevOps",
        "QA"
    );

    private final ProjectRepository projectRepository;
    private final ProjectMembershipRepository membershipRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final Clock clock;

    public ProjectService(
        ProjectRepository projectRepository,
        ProjectMembershipRepository membershipRepository,
        EmployeeRepository employeeRepository,
        UserRepository userRepository,
        TeamRepository teamRepository,
        TeamMembershipRepository teamMembershipRepository,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        Clock clock
    ) {
        this.projectRepository = projectRepository;
        this.membershipRepository = membershipRepository;
        this.employeeRepository = employeeRepository;
        this.userRepository = userRepository;
        this.teamRepository = teamRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.clock = clock;
    }

    @Transactional
    public ProjectResponse createProject(
        AuthenticatedUser actor,
        CreateProjectRequest req,
        String clientIp
    ) {
        if (projectRepository.count() > 0) {
            throw ApiException.conflict(
                "project-already-exists",
                "Project Already Exists",
                "A project has already been created for this deployment."
            );
        }

        String slug = req.slug().trim();
        if (projectRepository.existsBySlugIgnoreCase(slug)) {
            throw ApiException.conflict(
                "project-slug-conflict",
                "Conflict",
                "Project slug already exists."
            );
        }

        UserEntity pmUser = userRepository.findById(actor.userId())
            .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Unauthorized", "Caller not found."));

        Instant now = Instant.now(clock);
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = new ProjectEntity();
        project.setId(projectId);
        project.setName(req.name().trim());
        project.setSlug(slug);
        project.setDescription(StringUtils.hasText(req.description()) ? req.description().trim() : null);
        project.setSettings(Map.of());
        project.setCreatedByUserId(pmUser.getId());
        project.setCreatedAt(now);
        project.setUpdatedAt(now);
        projectRepository.saveAndFlush(project);

        String pmFullName = StringUtils.hasText(pmUser.getFullName())
            ? pmUser.getFullName()
            : "Project Manager";

        EmployeeEntity pmEmployee = new EmployeeEntity();
        pmEmployee.setId(UUID.randomUUID());
        pmEmployee.setProjectId(projectId);
        pmEmployee.setUserId(pmUser.getId());
        pmEmployee.setEmail(pmUser.getEmail());
        pmEmployee.setFullName(pmFullName);
        pmEmployee.setJobTitle("Project Manager");
        pmEmployee.setStatus(EmployeeStatus.ACTIVE);
        pmEmployee.setCreatedAt(now);
        pmEmployee.setUpdatedAt(now);
        employeeRepository.saveAndFlush(pmEmployee);

        ProjectMembershipEntity membership = new ProjectMembershipEntity();
        membership.setId(UUID.randomUUID());
        membership.setProjectId(projectId);
        membership.setUserId(pmUser.getId());
        membership.setRole(GlobalRole.PM);
        membership.setStatus(MembershipStatus.ACTIVE);
        membership.setCreatedAt(now);
        membership.setUpdatedAt(now);
        membershipRepository.save(membership);

        auditService.record(
            projectId,
            pmUser.getId(),
            pmUser.getEmail(),
            "PROJECT_CREATED",
            "PROJECT",
            projectId.toString(),
            clientIp,
            Map.of("slug", slug, "pmEmployeeId", pmEmployee.getId().toString())
        );

        outboxPublisher.enqueue(
            projectId,
            "PROJECT",
            projectId.toString(),
            projectId.toString(),
            OutboxEventType.PROJECT_CREATED,
            Map.of("projectId", projectId.toString(), "pmUserId", pmUser.getId().toString())
        );

        createDefaultTeams(projectId, pmUser, pmEmployee, now, clientIp);

        return new ProjectResponse(
            projectId,
            project.getName(),
            project.getSlug(),
            project.getDescription(),
            new ProjectPmSummary(pmUser.getId(), pmUser.getEmail(), pmFullName),
            project.getSettings(),
            project.getCreatedAt()
        );
    }

    @Transactional
    public ProjectResponse transferPm(
        AuthenticatedUser actor,
        TransferPmRequest req,
        String clientIp
    ) {
        ProjectEntity existingProject = projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));
        ProjectEntity project = projectRepository.findByIdForUpdate(existingProject.getId())
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));

        UserEntity oldPmUser = userRepository.findById(actor.userId())
            .orElseThrow(() -> ApiException.unauthorized("unauthorized", "Unauthorized", "Caller not found."));
        if (oldPmUser.getGlobalRole() != GlobalRole.PM) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Only the current Project Manager can transfer PM.");
        }
        EmployeeEntity oldPmEmployee = employeeRepository.findByUserId(oldPmUser.getId())
            .orElseThrow(() -> ApiException.conflict("pm-employee-missing", "Conflict", "PM employee record missing."));

        EmployeeEntity targetEmployee = employeeRepository.findById(req.targetEmployeeId())
            .filter(e -> e.getProjectId().equals(project.getId()))
            .orElseThrow(() -> ApiException.notFound(
                "employee-not-found",
                "Not Found",
                "Target employee not found in this project."
            ));

        if (targetEmployee.getId().equals(oldPmEmployee.getId())) {
            throw ApiException.conflict(
                "already-project-manager",
                "Conflict",
                "Target employee is already the Project Manager."
            );
        }
        if (targetEmployee.getStatus() == EmployeeStatus.LEFT || targetEmployee.getStatus() == EmployeeStatus.SUSPENDED) {
            throw ApiException.conflict(
                "target-employee-inactive",
                "Conflict",
                "Target employee must be active."
            );
        }
        if (targetEmployee.getUserId() == null) {
            throw ApiException.conflict(
                "target-user-not-active",
                "Conflict",
                "Target employee must have an active user account."
            );
        }
        UserEntity newPmUser = userRepository.findById(targetEmployee.getUserId())
            .orElseThrow(() -> ApiException.conflict(
                "target-user-not-active",
                "Conflict",
                "Target user account not found."
            ));
        if (newPmUser.getStatus() != UserStatus.ACTIVE) {
            throw ApiException.conflict(
                "target-user-not-active",
                "Conflict",
                "Target employee must have an ACTIVE user account."
            );
        }
        if (teamMembershipRepository.isActiveLeadOfAnyActiveTeam(targetEmployee.getId())) {
            throw ApiException.conflict(
                "target-is-team-lead",
                "Conflict",
                "Target employee is currently a team lead. Reassign team leadership before transferring PM."
            );
        }

        Instant now = Instant.now(clock);

        // 1. Demote old PM globally & remove old PM's PM team memberships first
        oldPmUser.setGlobalRole(GlobalRole.EMPLOYEE);
        oldPmUser.setUpdatedAt(now);
        userRepository.saveAndFlush(oldPmUser);

        membershipRepository.findByProjectIdAndUserId(project.getId(), oldPmUser.getId())
            .ifPresent(m -> {
                m.setRole(GlobalRole.EMPLOYEE);
                m.setUpdatedAt(now);
                membershipRepository.saveAndFlush(m);
            });

        List<TeamMembershipEntity> oldPmTeamRows = teamMembershipRepository
            .findAllByEmployeeIdAndRoleAndStatus(
                oldPmEmployee.getId(),
                TeamRole.PM,
                TeamMembershipStatus.ACTIVE
            );
        for (TeamMembershipEntity row : oldPmTeamRows) {
            row.setStatus(TeamMembershipStatus.REMOVED);
            row.setRemovedAt(now);
            row.setUpdatedAt(now);
            teamMembershipRepository.save(row);
        }
        teamMembershipRepository.flush();

        // 2. Promote new PM globally & add/promote to PM on every team in the project
        newPmUser.setGlobalRole(GlobalRole.PM);
        newPmUser.setUpdatedAt(now);
        userRepository.saveAndFlush(newPmUser);

        ProjectMembershipEntity newPmMembership = membershipRepository
            .findByProjectIdAndUserId(project.getId(), newPmUser.getId())
            .orElseGet(() -> {
                ProjectMembershipEntity created = new ProjectMembershipEntity();
                created.setId(UUID.randomUUID());
                created.setProjectId(project.getId());
                created.setUserId(newPmUser.getId());
                created.setCreatedAt(now);
                return created;
            });
        newPmMembership.setRole(GlobalRole.PM);
        newPmMembership.setStatus(MembershipStatus.ACTIVE);
        newPmMembership.setUpdatedAt(now);
        membershipRepository.saveAndFlush(newPmMembership);

        List<TeamEntity> allTeams = teamRepository.findAllByProjectIdOrderByNameAsc(project.getId());
        for (TeamEntity team : allTeams) {
            TeamMembershipEntity existing = teamMembershipRepository
                .findByTeamIdAndEmployeeIdAndStatus(
                    team.getId(),
                    targetEmployee.getId(),
                    TeamMembershipStatus.ACTIVE
                )
                .orElse(null);
            if (existing != null) {
                existing.setRole(TeamRole.PM);
                existing.setUpdatedAt(now);
                teamMembershipRepository.save(existing);
            } else {
                TeamMembershipEntity pmRow = new TeamMembershipEntity();
                pmRow.setId(UUID.randomUUID());
                pmRow.setProjectId(project.getId());
                pmRow.setTeamId(team.getId());
                pmRow.setEmployeeId(targetEmployee.getId());
                pmRow.setRole(TeamRole.PM);
                pmRow.setStatus(TeamMembershipStatus.ACTIVE);
                pmRow.setJoinedAt(now);
                pmRow.setCreatedAt(now);
                pmRow.setUpdatedAt(now);
                teamMembershipRepository.save(pmRow);
            }
        }
        teamMembershipRepository.flush();

        auditService.record(
            project.getId(),
            oldPmUser.getId(),
            oldPmUser.getEmail(),
            "PM_TRANSFERRED",
            "PROJECT",
            project.getId().toString(),
            clientIp,
            Map.of(
                "oldPmUserId", oldPmUser.getId().toString(),
                "newPmUserId", newPmUser.getId().toString(),
                "newPmEmployeeId", targetEmployee.getId().toString()
            )
        );

        outboxPublisher.enqueue(
            project.getId(),
            "PROJECT",
            project.getId().toString(),
            project.getId().toString(),
            OutboxEventType.PM_TRANSFERRED,
            Map.of(
                "projectId", project.getId().toString(),
                "oldPmUserId", oldPmUser.getId().toString(),
                "newPmUserId", newPmUser.getId().toString()
            )
        );

        return toResponse(project);
    }

    @Transactional(readOnly = true)
    public ProjectResponse getCurrentProject(AuthenticatedUser actor) {
        ProjectEntity project = projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));
        assertCanViewProject(actor, project.getId());
        return toResponse(project);
    }

    @Transactional
    public ProjectResponse updateCurrentProject(
        AuthenticatedUser actor,
        UpdateProjectRequest req,
        String clientIp
    ) {
        ProjectEntity existingProject = projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));
        ProjectEntity project = projectRepository.findByIdForUpdate(existingProject.getId())
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));

        // Server-side gate: PM role is also enforced by @PreAuthorize, but the
        // project membership is checked here so the scope cannot drift.
        if (actor.globalRole() != GlobalRole.PM) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Only the Project Manager can change project settings.");
        }
        boolean actorIsActivePm = membershipRepository
            .findByProjectIdAndRoleAndStatus(project.getId(), GlobalRole.PM, MembershipStatus.ACTIVE)
            .map(m -> m.getUserId().equals(actor.userId()))
            .orElse(false);
        if (!actorIsActivePm) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Only the Project Manager can change project settings.");
        }

        boolean changesName = req.name() != null;
        boolean changesDescription = req.description() != null || Boolean.TRUE.equals(req.clearDescription());
        if (!changesName && !changesDescription) {
            throw ApiException.badRequest(
                "no-project-changes",
                "No Changes",
                "Provide a name or a description to update."
            );
        }

        Map<String, Object> auditMeta = new java.util.LinkedHashMap<>();
        if (changesName) {
            String name = req.name().trim();
            if (name.isEmpty()) {
                throw ApiException.badRequest(
                    "invalid-project-name",
                    "Invalid Project Name",
                    "Project name must not be blank."
                );
            }
            if (!name.equals(project.getName())) {
                auditMeta.put("previousName", project.getName());
                auditMeta.put("name", name);
                project.setName(name);
            }
        }
        if (changesDescription) {
            String description = Boolean.TRUE.equals(req.clearDescription())
                ? null
                : (StringUtils.hasText(req.description()) ? req.description().trim() : null);
            if (!Objects.equals(description, project.getDescription())) {
                auditMeta.put("descriptionChanged", true);
                project.setDescription(description);
            }
        }

        if (auditMeta.isEmpty()) {
            return toResponse(project);
        }

        project.setUpdatedAt(Instant.now(clock));
        projectRepository.saveAndFlush(project);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "PROJECT_UPDATED",
            "PROJECT",
            project.getId().toString(),
            clientIp,
            auditMeta
        );

        return toResponse(project);
    }

    @Transactional(readOnly = true)
    public ProjectResponse getProject(AuthenticatedUser actor, UUID projectId) {
        ProjectEntity project = projectRepository.findById(projectId)
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "Project not found."
            ));
        assertCanViewProject(actor, projectId);
        return toResponse(project);
    }

    private void createDefaultTeams(
        UUID projectId,
        UserEntity pmUser,
        EmployeeEntity pmEmployee,
        Instant now,
        String clientIp
    ) {
        for (String teamName : DEFAULT_TEAM_NAMES) {
            UUID teamId = UUID.randomUUID();
            String teamSlug = teamName.toLowerCase(Locale.ROOT);

            TeamEntity team = new TeamEntity();
            team.setId(teamId);
            team.setProjectId(projectId);
            team.setName(teamName);
            team.setSlug(teamSlug);
            team.setStatus(TeamStatus.ACTIVE);
            team.setCreatedByUserId(pmUser.getId());
            team.setCreatedAt(now);
            team.setUpdatedAt(now);
            teamRepository.saveAndFlush(team);

            TeamMembershipEntity pmMembership = new TeamMembershipEntity();
            pmMembership.setId(UUID.randomUUID());
            pmMembership.setProjectId(projectId);
            pmMembership.setTeamId(teamId);
            pmMembership.setEmployeeId(pmEmployee.getId());
            pmMembership.setRole(TeamRole.PM);
            pmMembership.setStatus(TeamMembershipStatus.ACTIVE);
            pmMembership.setJoinedAt(now);
            pmMembership.setCreatedAt(now);
            pmMembership.setUpdatedAt(now);
            teamMembershipRepository.save(pmMembership);

            auditService.record(
                projectId,
                pmUser.getId(),
                pmUser.getEmail(),
                "TEAM_CREATED",
                "TEAM",
                teamId.toString(),
                clientIp,
                Map.of("name", teamName, "slug", teamSlug, "defaultTeam", true)
            );

            outboxPublisher.enqueue(
                projectId,
                "TEAM",
                teamId.toString(),
                teamId.toString(),
                OutboxEventType.TEAM_CREATED,
                Map.of("teamId", teamId.toString(), "projectId", projectId.toString())
            );
        }
    }

    private void assertCanViewProject(AuthenticatedUser actor, UUID projectId) {
        if (actor.globalRole() == GlobalRole.PM) {
            return;
        }
        ProjectMembershipEntity membership = membershipRepository.findByProjectIdAndUserId(projectId, actor.userId())
            .orElse(null);
        if (membership == null || membership.getStatus() != MembershipStatus.ACTIVE) {
            throw ApiException.forbidden(
                "forbidden",
                "Forbidden",
                "You do not have access to this project."
            );
        }
    }

    private ProjectResponse toResponse(ProjectEntity project) {
        ProjectPmSummary pmSummary = membershipRepository
            .findByProjectIdAndRoleAndStatus(project.getId(), GlobalRole.PM, MembershipStatus.ACTIVE)
            .flatMap(m -> userRepository.findById(m.getUserId()))
            .map(u -> new ProjectPmSummary(u.getId(), u.getEmail(), u.getFullName()))
            .orElse(null);

        return new ProjectResponse(
            project.getId(),
            project.getName(),
            project.getSlug(),
            project.getDescription(),
            pmSummary,
            project.getSettings(),
            project.getCreatedAt()
        );
    }
}
