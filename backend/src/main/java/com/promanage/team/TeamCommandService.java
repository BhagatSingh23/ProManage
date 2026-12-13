package com.promanage.team;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import com.promanage.task.TaskRepository;
import com.promanage.team.TeamDtos.AddTeamMemberRequest;
import com.promanage.team.TeamDtos.AssignLeadRequest;
import com.promanage.team.TeamDtos.CreateTeamRequest;
import com.promanage.team.TeamDtos.PreviousLeadRole;
import com.promanage.team.TeamDtos.TeamDetailResponse;
import com.promanage.team.TeamDtos.TeamMemberResponse;
import com.promanage.team.TeamDtos.TransferMemberRequest;
import com.promanage.team.TeamDtos.UpdateMemberRoleRequest;
import com.promanage.team.TeamDtos.UpdateTeamRequest;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.EmployeeStatus;
import com.promanage.user.GlobalRole;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class TeamCommandService {

    private final TeamRepository teamRepository;
    private final TeamMembershipRepository membershipRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectRepository projectRepository;
    private final TaskRepository taskRepository;
    private final TeamQueryService teamQueryService;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final Clock clock;

    public TeamCommandService(
        TeamRepository teamRepository,
        TeamMembershipRepository membershipRepository,
        EmployeeRepository employeeRepository,
        ProjectRepository projectRepository,
        TaskRepository taskRepository,
        TeamQueryService teamQueryService,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        Clock clock
    ) {
        this.teamRepository = teamRepository;
        this.membershipRepository = membershipRepository;
        this.employeeRepository = employeeRepository;
        this.projectRepository = projectRepository;
        this.taskRepository = taskRepository;
        this.teamQueryService = teamQueryService;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.clock = clock;
    }

    @Transactional
    public TeamDetailResponse createTeam(
        AuthenticatedUser actor,
        CreateTeamRequest req,
        String clientIp
    ) {
        ProjectEntity existingProject = projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.conflict(
                "project-not-initialized",
                "Project Required",
                "A project must be created before creating teams."
            ));
        ProjectEntity project = projectRepository.findByIdForUpdate(existingProject.getId())
            .orElseThrow(() -> ApiException.conflict(
                "project-not-initialized",
                "Project Required",
                "A project must be created before creating teams."
            ));

        EmployeeEntity pmEmployee = employeeRepository.findByUserId(actor.userId())
            .orElseThrow(() -> ApiException.conflict("pm-employee-missing", "Conflict", "PM employee record missing."));

        Instant now = Instant.now(clock);
        UUID teamId = UUID.randomUUID();
        TeamEntity team = new TeamEntity();
        team.setId(teamId);
        team.setProjectId(project.getId());
        team.setName(req.name().trim());
        team.setSlug(req.slug().trim());
        team.setDescription(StringUtils.hasText(req.description()) ? req.description().trim() : null);
        team.setStatus(TeamStatus.ACTIVE);
        team.setCreatedByUserId(actor.userId());
        team.setCreatedAt(now);
        team.setUpdatedAt(now);
        teamRepository.saveAndFlush(team);

        TeamMembershipEntity pmRow = buildMembership(project.getId(), teamId, pmEmployee.getId(), TeamRole.PM, now);
        membershipRepository.saveAndFlush(pmRow);

        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "TEAM_CREATED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("name", team.getName(), "slug", team.getSlug())
        );

        outboxPublisher.enqueue(
            project.getId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_CREATED,
            Map.of("teamId", teamId.toString(), "projectId", project.getId().toString())
        );

        if (req.leadEmployeeId() != null) {
            assignLeadInternal(actor, team, req.leadEmployeeId(), PreviousLeadRole.SENIOR, clientIp, now);
        }

        return teamQueryService.buildTeamDetail(team);
    }

    @Transactional
    public TeamDetailResponse updateTeam(
        AuthenticatedUser actor,
        UUID teamId,
        UpdateTeamRequest req,
        String clientIp
    ) {
        TeamEntity team = lockActiveTeam(teamId);
        Instant now = Instant.now(clock);
        if (StringUtils.hasText(req.name())) {
            team.setName(req.name().trim());
        }
        if (req.description() != null) {
            team.setDescription(StringUtils.hasText(req.description()) ? req.description().trim() : null);
        }
        team.setUpdatedAt(now);
        teamRepository.saveAndFlush(team);

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_RENAMED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("name", team.getName())
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_RENAMED,
            Map.of("teamId", teamId.toString(), "name", team.getName())
        );

        return teamQueryService.buildTeamDetail(team);
    }

    @Transactional
    public void deleteTeam(AuthenticatedUser actor, UUID teamId, String clientIp) {
        TeamEntity team = teamRepository.findByIdForUpdate(teamId)
            .orElseThrow(() -> ApiException.notFound("team-not-found", "Not Found", "Team not found."));

        int deletedTasks = taskRepository.deleteByTeamId(teamId);

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_DELETED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("name", team.getName(), "slug", team.getSlug(), "deletedTasks", deletedTasks)
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_DELETED,
            Map.of("teamId", teamId.toString(), "name", team.getName())
        );

        teamRepository.delete(team);
        teamRepository.flush();
    }

    @Transactional
    public TeamDetailResponse archiveTeam(AuthenticatedUser actor, UUID teamId, String clientIp) {
        TeamEntity team = lockActiveTeam(teamId);
        Instant now = Instant.now(clock);
        team.setStatus(TeamStatus.ARCHIVED);
        team.setArchivedAt(now);
        team.setUpdatedAt(now);
        teamRepository.saveAndFlush(team);

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_ARCHIVED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("slug", team.getSlug())
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_ARCHIVED,
            Map.of("teamId", teamId.toString())
        );

        return teamQueryService.buildTeamDetail(team);
    }

    @Transactional
    public TeamMemberResponse addMember(
        AuthenticatedUser actor,
        UUID teamId,
        AddTeamMemberRequest req,
        String clientIp
    ) {
        TeamEntity team = lockActiveTeamForMemberManager(actor, teamId);

        if (req.role() != TeamRole.SENIOR && req.role() != TeamRole.ENGINEER) {
            if (actor.globalRole() != GlobalRole.PM) {
                throw ApiException.forbidden("forbidden", "Forbidden", "Leads cannot assign PM or LEAD roles.");
            }
            throw ApiException.badRequest("invalid-member-role", "Bad Request", "Use PUT /lead to assign a team lead.");
        }

        EmployeeEntity employee = requireEligibleEmployee(team.getProjectId(), req.employeeId());
        if (membershipRepository.findByTeamIdAndEmployeeIdAndStatus(teamId, employee.getId(), TeamMembershipStatus.ACTIVE).isPresent()) {
            throw ApiException.conflict("already-team-member", "Conflict", "Employee is already a member of this team.");
        }

        Instant now = Instant.now(clock);
        TeamMembershipEntity membership = buildMembership(team.getProjectId(), teamId, employee.getId(), req.role(), now);
        membershipRepository.saveAndFlush(membership);

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_MEMBER_ADDED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("employeeId", employee.getId().toString(), "role", req.role().name())
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_MEMBER_ADDED,
            Map.of("teamId", teamId.toString(), "employeeId", employee.getId().toString(), "role", req.role().name())
        );

        return toMemberResponse(employee, membership);
    }

    @Transactional
    public TeamMemberResponse updateMemberRole(
        AuthenticatedUser actor,
        UUID teamId,
        UUID employeeId,
        UpdateMemberRoleRequest req,
        String clientIp
    ) {
        TeamEntity team = lockActiveTeamForMemberManager(actor, teamId);

        if (req.role() != TeamRole.SENIOR && req.role() != TeamRole.ENGINEER) {
            if (actor.globalRole() != GlobalRole.PM) {
                throw ApiException.forbidden("forbidden", "Forbidden", "Leads cannot assign PM or LEAD roles.");
            }
            throw ApiException.badRequest("invalid-member-role", "Bad Request", "Use PUT /lead to assign a team lead.");
        }

        TeamMembershipEntity membership = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(teamId, employeeId, TeamMembershipStatus.ACTIVE)
            .orElseThrow(() -> ApiException.notFound("member-not-found", "Not Found", "Team member not found."));

        if (membership.getRole() == TeamRole.PM) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Cannot change the Project Manager role on a team.");
        }
        if (membership.getRole() == TeamRole.LEAD) {
            if (actor.globalRole() != GlobalRole.PM) {
                throw ApiException.forbidden("forbidden", "Forbidden", "Leads cannot demote a team lead.");
            }
            throw ApiException.conflict(
                "sole-lead-replacement-required",
                "Conflict",
                "Cannot demote the sole team lead without assigning a replacement via PUT /lead."
            );
        }

        TeamRole oldRole = membership.getRole();
        Instant now = Instant.now(clock);
        membership.setRole(req.role());
        membership.setUpdatedAt(now);
        membershipRepository.saveAndFlush(membership);

        EmployeeEntity employee = employeeRepository.findById(employeeId).orElseThrow();
        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_MEMBER_ROLE_CHANGED",
            "TEAM",
            teamId.toString(),
            clientIp,
            Map.of("employeeId", employeeId.toString(), "oldRole", oldRole.name(), "newRole", req.role().name())
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            teamId.toString(),
            teamId.toString(),
            OutboxEventType.TEAM_MEMBER_ROLE_CHANGED,
            Map.of("teamId", teamId.toString(), "employeeId", employeeId.toString(), "role", req.role().name())
        );

        return toMemberResponse(employee, membership);
    }

    @Transactional
    public void removeMember(
        AuthenticatedUser actor,
        UUID teamId,
        UUID employeeId,
        UUID replacementEmployeeId,
        String clientIp
    ) {
        TeamEntity team = lockActiveTeamForMemberManager(actor, teamId);
        Instant now = Instant.now(clock);
        removeMemberInternal(actor, team, employeeId, replacementEmployeeId, clientIp, now);
    }

    @Transactional
    public TeamDetailResponse assignLead(
        AuthenticatedUser actor,
        UUID teamId,
        AssignLeadRequest req,
        String clientIp
    ) {
        TeamEntity team = lockActiveTeam(teamId);
        PreviousLeadRole previousRole = req.previousLeadRole() == null
            ? PreviousLeadRole.SENIOR
            : req.previousLeadRole();
        assignLeadInternal(actor, team, req.employeeId(), previousRole, clientIp, Instant.now(clock));
        return teamQueryService.buildTeamDetail(team);
    }

    @Transactional
    public TeamDetailResponse transferMember(
        AuthenticatedUser actor,
        TransferMemberRequest req,
        String clientIp
    ) {
        if (actor.globalRole() != GlobalRole.PM) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Only the Project Manager can transfer members between teams.");
        }
        if (req.fromTeamId().equals(req.toTeamId())) {
            throw ApiException.badRequest("same-team-transfer", "Bad Request", "Source and target teams must differ.");
        }
        TeamRole toRole = req.toRole() == null ? TeamRole.ENGINEER : req.toRole();
        if (toRole != TeamRole.SENIOR && toRole != TeamRole.ENGINEER) {
            throw ApiException.badRequest("invalid-member-role", "Bad Request", "Target role must be SENIOR or ENGINEER.");
        }

        // Lock both teams in deterministic UUID order to avoid deadlocks
        UUID firstId = req.fromTeamId().compareTo(req.toTeamId()) < 0 ? req.fromTeamId() : req.toTeamId();
        UUID secondId = req.fromTeamId().compareTo(req.toTeamId()) < 0 ? req.toTeamId() : req.fromTeamId();
        TeamEntity first = lockActiveTeam(firstId);
        TeamEntity second = lockActiveTeam(secondId);
        TeamEntity fromTeam = first.getId().equals(req.fromTeamId()) ? first : second;
        TeamEntity toTeam = first.getId().equals(req.toTeamId()) ? first : second;

        EmployeeEntity employee = requireEligibleEmployee(toTeam.getProjectId(), req.employeeId());
        if (membershipRepository.findByTeamIdAndEmployeeIdAndStatus(toTeam.getId(), employee.getId(), TeamMembershipStatus.ACTIVE).isPresent()) {
            throw ApiException.conflict("already-team-member", "Conflict", "Employee is already a member of the target team.");
        }

        Instant now = Instant.now(clock);
        removeMemberInternal(actor, fromTeam, employee.getId(), req.replacementLeadEmployeeId(), clientIp, now);

        TeamMembershipEntity added = buildMembership(toTeam.getProjectId(), toTeam.getId(), employee.getId(), toRole, now);
        membershipRepository.saveAndFlush(added);

        auditService.record(
            toTeam.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_MEMBER_TRANSFERRED",
            "TEAM",
            toTeam.getId().toString(),
            clientIp,
            Map.of(
                "employeeId", employee.getId().toString(),
                "fromTeamId", fromTeam.getId().toString(),
                "toTeamId", toTeam.getId().toString(),
                "toRole", toRole.name()
            )
        );
        outboxPublisher.enqueue(
            toTeam.getProjectId(),
            "TEAM",
            toTeam.getId().toString(),
            toTeam.getId().toString(),
            OutboxEventType.TEAM_MEMBER_ADDED,
            Map.of("teamId", toTeam.getId().toString(), "employeeId", employee.getId().toString(), "role", toRole.name())
        );
        outboxPublisher.enqueue(
            toTeam.getProjectId(),
            "TEAM",
            toTeam.getId().toString(),
            toTeam.getId().toString(),
            OutboxEventType.TEAM_MEMBER_TRANSFERRED,
            Map.of(
                "employeeId", employee.getId().toString(),
                "fromTeamId", fromTeam.getId().toString(),
                "toTeamId", toTeam.getId().toString()
            )
        );

        return teamQueryService.buildTeamDetail(toTeam);
    }

    private void removeMemberInternal(
        AuthenticatedUser actor,
        TeamEntity team,
        UUID employeeId,
        UUID replacementEmployeeId,
        String clientIp,
        Instant now
    ) {
        TeamMembershipEntity membership = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(team.getId(), employeeId, TeamMembershipStatus.ACTIVE)
            .orElseThrow(() -> ApiException.notFound("member-not-found", "Not Found", "Team member not found."));

        if (membership.getRole() == TeamRole.PM) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Cannot remove the Project Manager from a team.");
        }

        if (membership.getRole() == TeamRole.LEAD) {
            if (actor.globalRole() != GlobalRole.PM) {
                throw ApiException.forbidden("forbidden", "Forbidden", "Only the Project Manager can remove or replace a team lead.");
            }
            if (replacementEmployeeId == null) {
                throw ApiException.conflict(
                    "sole-lead-replacement-required",
                    "Conflict",
                    "Removing the sole team lead requires naming a replacementEmployeeId."
                );
            }
            if (replacementEmployeeId.equals(employeeId)) {
                throw ApiException.badRequest("invalid-replacement", "Bad Request", "Replacement lead must be a different employee.");
            }

            membership.setStatus(TeamMembershipStatus.REMOVED);
            membership.setRemovedAt(now);
            membership.setUpdatedAt(now);
            membershipRepository.saveAndFlush(membership);

            promoteOrAddLead(actor, team, replacementEmployeeId, employeeId, now, clientIp);
        } else {
            membership.setStatus(TeamMembershipStatus.REMOVED);
            membership.setRemovedAt(now);
            membership.setUpdatedAt(now);
            membershipRepository.saveAndFlush(membership);
        }

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_MEMBER_REMOVED",
            "TEAM",
            team.getId().toString(),
            clientIp,
            Map.of("employeeId", employeeId.toString())
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            team.getId().toString(),
            team.getId().toString(),
            OutboxEventType.TEAM_MEMBER_REMOVED,
            Map.of("teamId", team.getId().toString(), "employeeId", employeeId.toString())
        );
    }

    private void assignLeadInternal(
        AuthenticatedUser actor,
        TeamEntity team,
        UUID targetEmployeeId,
        PreviousLeadRole previousLeadRole,
        String clientIp,
        Instant now
    ) {
        EmployeeEntity target = requireEligibleEmployee(team.getProjectId(), targetEmployeeId);

        TeamMembershipEntity existingTarget = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(team.getId(), target.getId(), TeamMembershipStatus.ACTIVE)
            .orElse(null);
        if (existingTarget != null && existingTarget.getRole() == TeamRole.PM) {
            throw ApiException.conflict(
                "pm-cannot-be-team-lead",
                "Conflict",
                "The Project Manager cannot be assigned as a team lead."
            );
        }

        TeamMembershipEntity currentLead = membershipRepository
            .findByTeamIdAndRoleAndStatus(team.getId(), TeamRole.LEAD, TeamMembershipStatus.ACTIVE)
            .orElse(null);

        if (currentLead != null && currentLead.getEmployeeId().equals(target.getId())) {
            return;
        }

        UUID oldLeadId = null;
        if (currentLead != null) {
            oldLeadId = currentLead.getEmployeeId();
            // Demote or remove the old lead first so uq_team_active_lead stays valid
            if (previousLeadRole == PreviousLeadRole.REMOVE) {
                currentLead.setStatus(TeamMembershipStatus.REMOVED);
                currentLead.setRemovedAt(now);
                currentLead.setUpdatedAt(now);
                membershipRepository.saveAndFlush(currentLead);

                auditService.record(
                    team.getProjectId(),
                    actor.userId(),
                    actor.email(),
                    "TEAM_MEMBER_REMOVED",
                    "TEAM",
                    team.getId().toString(),
                    clientIp,
                    Map.of("employeeId", oldLeadId.toString(), "reason", "LEAD_REPLACED")
                );
                outboxPublisher.enqueue(
                    team.getProjectId(),
                    "TEAM",
                    team.getId().toString(),
                    team.getId().toString(),
                    OutboxEventType.TEAM_MEMBER_REMOVED,
                    Map.of("teamId", team.getId().toString(), "employeeId", oldLeadId.toString())
                );
            } else {
                TeamRole demotedRole = previousLeadRole == PreviousLeadRole.ENGINEER
                    ? TeamRole.ENGINEER
                    : TeamRole.SENIOR;
                currentLead.setRole(demotedRole);
                currentLead.setUpdatedAt(now);
                membershipRepository.saveAndFlush(currentLead);
            }
        }

        promoteOrAddLead(actor, team, target.getId(), oldLeadId, now, clientIp);
    }

    private void promoteOrAddLead(
        AuthenticatedUser actor,
        TeamEntity team,
        UUID targetEmployeeId,
        UUID oldLeadEmployeeId,
        Instant now,
        String clientIp
    ) {
        EmployeeEntity target = requireEligibleEmployee(team.getProjectId(), targetEmployeeId);
        TeamMembershipEntity existing = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(team.getId(), target.getId(), TeamMembershipStatus.ACTIVE)
            .orElse(null);

        if (existing != null) {
            if (existing.getRole() == TeamRole.PM) {
                throw ApiException.conflict(
                    "pm-cannot-be-team-lead",
                    "Conflict",
                    "The Project Manager cannot be assigned as a team lead."
                );
            }
            existing.setRole(TeamRole.LEAD);
            existing.setUpdatedAt(now);
            membershipRepository.saveAndFlush(existing);
        } else {
            TeamMembershipEntity newLead = buildMembership(team.getProjectId(), team.getId(), target.getId(), TeamRole.LEAD, now);
            membershipRepository.saveAndFlush(newLead);
        }

        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TEAM_LEAD_ASSIGNED",
            "TEAM",
            team.getId().toString(),
            clientIp,
            Map.of(
                "newLeadEmployeeId", target.getId().toString(),
                "oldLeadEmployeeId", oldLeadEmployeeId == null ? "" : oldLeadEmployeeId.toString()
            )
        );

        outboxPublisher.enqueue(
            team.getProjectId(),
            "TEAM",
            team.getId().toString(),
            team.getId().toString(),
            OutboxEventType.TEAM_LEAD_CHANGED,
            Map.of(
                "teamId", team.getId().toString(),
                "newLeadEmployeeId", target.getId().toString(),
                "oldLeadEmployeeId", oldLeadEmployeeId == null ? "" : oldLeadEmployeeId.toString()
            )
        );
    }

    private TeamEntity lockActiveTeamForMemberManager(AuthenticatedUser actor, UUID teamId) {
        TeamEntity team = teamRepository.findByIdForUpdate(teamId)
            .orElseThrow(() -> ApiException.notFound("team-not-found", "Not Found", "Team not found."));
        assertCanManageMembers(actor, teamId);
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            throw ApiException.conflict("team-archived", "Conflict", "Archived teams cannot be modified.");
        }
        return team;
    }

    private TeamEntity lockActiveTeam(UUID teamId) {
        TeamEntity team = teamRepository.findByIdForUpdate(teamId)
            .orElseThrow(() -> ApiException.notFound("team-not-found", "Not Found", "Team not found."));
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            throw ApiException.conflict("team-archived", "Conflict", "Archived teams cannot be modified.");
        }
        return team;
    }

    private void assertCanManageMembers(AuthenticatedUser actor, UUID teamId) {
        if (actor.globalRole() == GlobalRole.PM) {
            return;
        }
        UUID callerEmployeeId = employeeRepository.findByUserId(actor.userId())
            .map(EmployeeEntity::getId)
            .orElse(null);
        TeamMembershipEntity membership = callerEmployeeId == null
            ? null
            : membershipRepository.findByTeamIdAndEmployeeIdAndStatus(teamId, callerEmployeeId, TeamMembershipStatus.ACTIVE).orElse(null);
        if (membership == null) {
            throw ApiException.notFound("team-not-found", "Not Found", "Team not found.");
        }
        if (membership.getRole() != TeamRole.LEAD) {
            throw ApiException.forbidden("forbidden", "Forbidden", "Only the PM or this team's LEAD can manage team membership.");
        }
    }

    private EmployeeEntity requireEligibleEmployee(UUID projectId, UUID employeeId) {
        EmployeeEntity emp = employeeRepository.findById(employeeId)
            .filter(e -> e.getProjectId().equals(projectId))
            .orElseThrow(() -> ApiException.notFound("employee-not-found", "Not Found", "Employee not found in this project."));
        if (emp.getStatus() == EmployeeStatus.LEFT || emp.getStatus() == EmployeeStatus.SUSPENDED) {
            throw ApiException.conflict("employee-inactive", "Conflict", "Employee is suspended or has left.");
        }
        return emp;
    }

    private TeamMembershipEntity buildMembership(
        UUID projectId,
        UUID teamId,
        UUID employeeId,
        TeamRole role,
        Instant now
    ) {
        TeamMembershipEntity entity = new TeamMembershipEntity();
        entity.setId(UUID.randomUUID());
        entity.setProjectId(projectId);
        entity.setTeamId(teamId);
        entity.setEmployeeId(employeeId);
        entity.setRole(role);
        entity.setStatus(TeamMembershipStatus.ACTIVE);
        entity.setJoinedAt(now);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return entity;
    }

    private TeamMemberResponse toMemberResponse(EmployeeEntity emp, TeamMembershipEntity m) {
        return new TeamMemberResponse(
            emp.getId(),
            emp.getUserId(),
            emp.getEmail(),
            emp.getFullName(),
            emp.getJobTitle(),
            emp.getDepartment(),
            emp.getGithubUsername(),
            emp.getStatus(),
            m.getRole(),
            m.getJoinedAt()
        );
    }
}
