package com.promanage.team;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.error.ApiException;
import com.promanage.common.web.PageResponse;
import com.promanage.project.MembershipStatus;
import com.promanage.project.ProjectDtos.ProjectPmSummary;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectMembershipRepository;
import com.promanage.project.ProjectRepository;
import com.promanage.team.TeamDtos.ProjectHierarchyResponse;
import com.promanage.team.TeamDtos.TeamDetailResponse;
import com.promanage.team.TeamDtos.TeamMemberResponse;
import com.promanage.team.TeamDtos.TeamSummary;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserRepository;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TeamQueryService {

    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectRepository projectRepository;
    private final ProjectMembershipRepository projectMembershipRepository;
    private final UserRepository userRepository;

    public TeamQueryService(
        TeamRepository teamRepository,
        TeamMembershipRepository teamMembershipRepository,
        EmployeeRepository employeeRepository,
        ProjectRepository projectRepository,
        ProjectMembershipRepository projectMembershipRepository,
        UserRepository userRepository
    ) {
        this.teamRepository = teamRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.employeeRepository = employeeRepository;
        this.projectRepository = projectRepository;
        this.projectMembershipRepository = projectMembershipRepository;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public PageResponse<TeamSummary> listTeams(
        AuthenticatedUser actor,
        boolean includeArchived,
        int page,
        int size
    ) {
        ProjectEntity project = requireProject();
        boolean isPm = actor.globalRole() == GlobalRole.PM;
        UUID callerEmployeeId = resolveCallerEmployeeId(actor);
        if (!isPm && callerEmployeeId == null) {
            return new PageResponse<>(List.of(), 0, size, 0, 0);
        }

        int boundedPage = Math.max(0, page);
        int boundedSize = Math.min(100, Math.max(1, size));
        Page<TeamEntity> teamsPage = teamRepository.findVisibleTeams(
            project.getId(),
            isPm,
            callerEmployeeId != null ? callerEmployeeId : UUID.randomUUID(),
            includeArchived,
            PageRequest.of(boundedPage, boundedSize)
        );

        List<UUID> teamIds = teamsPage.getContent().stream().map(TeamEntity::getId).toList();
        Map<UUID, List<TeamMembershipEntity>> membershipsByTeam = loadMembershipsByTeam(teamIds);
        Map<UUID, EmployeeEntity> employeesById = loadEmployeesForMemberships(membershipsByTeam);

        return PageResponse.from(
            teamsPage.map(team -> toSummary(
                team,
                membershipsByTeam.getOrDefault(team.getId(), List.of()),
                employeesById,
                actor.userId()
            ))
        );
    }

    @Transactional(readOnly = true)
    public TeamDetailResponse getTeam(AuthenticatedUser actor, UUID teamId) {
        TeamEntity team = teamRepository.findById(teamId)
            .orElseThrow(() -> ApiException.notFound("team-not-found", "Not Found", "Team not found."));

        if (actor.globalRole() != GlobalRole.PM) {
            UUID callerEmployeeId = resolveCallerEmployeeId(actor);
            boolean isMember = callerEmployeeId != null
                && teamMembershipRepository
                    .findByTeamIdAndEmployeeIdAndStatus(teamId, callerEmployeeId, TeamMembershipStatus.ACTIVE)
                    .isPresent();
            if (!isMember) {
                throw ApiException.notFound("team-not-found", "Not Found", "Team not found.");
            }
        }

        return buildTeamDetail(team);
    }

    @Transactional(readOnly = true)
    public TeamDetailResponse buildTeamDetail(TeamEntity team) {
        List<TeamMembershipEntity> memberships = teamMembershipRepository
            .findByTeamIdAndStatusOrderByCreatedAtAsc(team.getId(), TeamMembershipStatus.ACTIVE);
        Map<UUID, EmployeeEntity> employeesById = employeeRepository
            .findAllByIdIn(memberships.stream().map(TeamMembershipEntity::getEmployeeId).toList())
            .stream()
            .collect(Collectors.toMap(EmployeeEntity::getId, Function.identity()));
        return toDetail(team, memberships, employeesById);
    }

    @Transactional(readOnly = true)
    public ProjectHierarchyResponse getHierarchy(AuthenticatedUser actor) {
        ProjectEntity project = requireProject();
        boolean isPm = actor.globalRole() == GlobalRole.PM;
        UUID callerEmployeeId = resolveCallerEmployeeId(actor);

        List<TeamEntity> visibleTeams;
        if (!isPm && callerEmployeeId == null) {
            visibleTeams = List.of();
        } else {
            visibleTeams = teamRepository.findVisibleTeams(
                project.getId(),
                isPm,
                callerEmployeeId != null ? callerEmployeeId : UUID.randomUUID(),
                false,
                PageRequest.of(0, 200)
            ).getContent();
        }

        List<UUID> teamIds = visibleTeams.stream().map(TeamEntity::getId).toList();
        Map<UUID, List<TeamMembershipEntity>> membershipsByTeam = loadMembershipsByTeam(teamIds);
        Map<UUID, EmployeeEntity> employeesById = loadEmployeesForMemberships(membershipsByTeam);

        List<TeamDetailResponse> teamDetails = visibleTeams.stream()
            .map(team -> toDetail(
                team,
                membershipsByTeam.getOrDefault(team.getId(), List.of()),
                employeesById
            ))
            .toList();

        ProjectPmSummary pmSummary = projectMembershipRepository
            .findByProjectIdAndRoleAndStatus(project.getId(), GlobalRole.PM, MembershipStatus.ACTIVE)
            .flatMap(m -> userRepository.findById(m.getUserId()))
            .map(u -> new ProjectPmSummary(u.getId(), u.getEmail(), u.getFullName()))
            .orElse(null);

        return new ProjectHierarchyResponse(
            project.getId(),
            project.getName(),
            project.getSlug(),
            pmSummary,
            teamDetails
        );
    }

    private Map<UUID, List<TeamMembershipEntity>> loadMembershipsByTeam(List<UUID> teamIds) {
        if (teamIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return teamMembershipRepository
            .findByTeamIdInAndStatusOrderByCreatedAtAsc(teamIds, TeamMembershipStatus.ACTIVE)
            .stream()
            .collect(Collectors.groupingBy(TeamMembershipEntity::getTeamId));
    }

    private Map<UUID, EmployeeEntity> loadEmployeesForMemberships(
        Map<UUID, List<TeamMembershipEntity>> membershipsByTeam
    ) {
        List<UUID> employeeIds = membershipsByTeam.values().stream()
            .flatMap(List::stream)
            .map(TeamMembershipEntity::getEmployeeId)
            .distinct()
            .toList();
        if (employeeIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return employeeRepository.findAllByIdIn(employeeIds).stream()
            .collect(Collectors.toMap(EmployeeEntity::getId, Function.identity()));
    }

    private TeamSummary toSummary(
        TeamEntity team,
        List<TeamMembershipEntity> memberships,
        Map<UUID, EmployeeEntity> employeesById,
        UUID actorUserId
    ) {
        List<TeamMemberResponse> memberResponses = mapMembers(memberships, employeesById);
        TeamMemberResponse lead = memberResponses.stream()
            .filter(m -> m.role() == TeamRole.LEAD)
            .findFirst()
            .orElse(null);
        TeamRole myRole = memberResponses.stream()
            .filter(m -> actorUserId.equals(m.userId()))
            .map(TeamMemberResponse::role)
            .findFirst()
            .orElse(null);
        return new TeamSummary(
            team.getId(),
            team.getProjectId(),
            team.getName(),
            team.getSlug(),
            team.getDescription(),
            team.getStatus(),
            lead,
            myRole,
            memberResponses.size(),
            team.getCreatedAt(),
            team.getArchivedAt()
        );
    }

    private TeamDetailResponse toDetail(
        TeamEntity team,
        List<TeamMembershipEntity> memberships,
        Map<UUID, EmployeeEntity> employeesById
    ) {
        List<TeamMemberResponse> memberResponses = mapMembers(memberships, employeesById);
        TeamMemberResponse lead = memberResponses.stream()
            .filter(m -> m.role() == TeamRole.LEAD)
            .findFirst()
            .orElse(null);
        return new TeamDetailResponse(
            team.getId(),
            team.getProjectId(),
            team.getName(),
            team.getSlug(),
            team.getDescription(),
            team.getStatus(),
            lead,
            memberResponses,
            team.getCreatedAt(),
            team.getArchivedAt()
        );
    }

    private List<TeamMemberResponse> mapMembers(
        List<TeamMembershipEntity> memberships,
        Map<UUID, EmployeeEntity> employeesById
    ) {
        return memberships.stream()
            .map(m -> {
                EmployeeEntity emp = employeesById.get(m.getEmployeeId());
                if (emp == null) {
                    return null;
                }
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
            })
            .filter(m -> m != null)
            .toList();
    }

    private ProjectEntity requireProject() {
        return projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.notFound(
                "project-not-found",
                "Project Not Found",
                "No project has been created yet."
            ));
    }

    private UUID resolveCallerEmployeeId(AuthenticatedUser actor) {
        return employeeRepository.findByUserId(actor.userId())
            .map(EmployeeEntity::getId)
            .orElse(null);
    }
}
