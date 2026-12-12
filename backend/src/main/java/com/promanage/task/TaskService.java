package com.promanage.task;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.common.web.PageResponse;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamMembershipEntity;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRepository;
import com.promanage.team.TeamRole;
import com.promanage.team.TeamStatus;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.GlobalRole;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class TaskService {

    private final TaskRepository taskRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository membershipRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final OutboxPublisher outboxPublisher;
    private final Clock clock;

    public TaskService(
        TaskRepository taskRepository,
        TeamRepository teamRepository,
        TeamMembershipRepository membershipRepository,
        EmployeeRepository employeeRepository,
        ProjectRepository projectRepository,
        AuditService auditService,
        OutboxPublisher outboxPublisher,
        Clock clock
    ) {
        this.taskRepository = taskRepository;
        this.teamRepository = teamRepository;
        this.membershipRepository = membershipRepository;
        this.employeeRepository = employeeRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.outboxPublisher = outboxPublisher;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<TaskDtos.TaskResponse> listTasks(
        AuthenticatedUser actor,
        UUID teamId,
        TaskStatus status,
        TaskPriority priority,
        UUID assigneeEmployeeId,
        int page,
        int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));

        Set<UUID> accessibleTeamIds;
        if (teamId != null) {
            TeamEntity team = requireAccessibleTeam(actor, teamId);
            accessibleTeamIds = Set.of(team.getId());
        } else {
            accessibleTeamIds = resolveAccessibleTeamIds(actor);
        }

        if (accessibleTeamIds.isEmpty()) {
            return new PageResponse<>(List.of(), safePage, safeSize, 0, 0);
        }

        Page<TaskEntity> result = taskRepository.findFiltered(
            accessibleTeamIds,
            status,
            priority,
            assigneeEmployeeId,
            PageRequest.of(safePage, safeSize)
        );
        List<TaskDtos.TaskResponse> items = hydrateResponses(result.getContent());
        return new PageResponse<>(
            items,
            result.getNumber(),
            result.getSize(),
            result.getTotalElements(),
            result.getTotalPages()
        );
    }

    @Transactional(readOnly = true)
    public TaskDtos.TaskResponse getTask(AuthenticatedUser actor, UUID taskId) {
        TaskEntity task = taskRepository.findById(taskId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Task not found."));
        requireAccessibleTeam(actor, task.getTeamId());
        return hydrateResponses(List.of(task)).getFirst();
    }

    @Transactional
    public TaskDtos.TaskResponse createTask(
        AuthenticatedUser actor,
        UUID teamId,
        TaskDtos.CreateTaskRequest req,
        String ipAddress
    ) {
        TeamEntity team = requireAccessibleTeam(actor, teamId);
        requireCreateOrDeletePermission(actor, teamId);
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            throw new ApiException(HttpStatus.CONFLICT, "about:blank", "Team Archived", "Cannot create tasks in an archived team.");
        }

        EmployeeEntity assignee = validateAssignee(team.getId(), req.assigneeEmployeeId());
        String prUrl = validateGithubUrl(req.githubPrUrl(), "GitHub PR URL");
        String issueUrl = validateGithubUrl(req.githubIssueUrl(), "GitHub Issue URL");
        Integer issueNumber = resolveGithubIssueNumber(issueUrl, req.githubIssueNumber());
        Instant now = clock.instant();

        TaskEntity task = new TaskEntity();
        task.setId(UUID.randomUUID());
        task.setProjectId(team.getProjectId());
        task.setTeamId(team.getId());
        task.setTitle(req.title().trim());
        task.setDescription(StringUtils.hasText(req.description()) ? req.description().trim() : null);
        task.setStatus(TaskStatus.TODO);
        task.setPriority(req.priority() == null ? TaskPriority.MEDIUM : req.priority());
        task.setAssigneeEmployeeId(assignee == null ? null : assignee.getId());
        task.setCreatedByUserId(actor.userId());
        task.setGithubPrUrl(prUrl);
        task.setGithubIssueUrl(issueUrl);
        task.setGithubIssueNumber(issueNumber);
        task.setGithubRepoId(req.githubRepoId());
        task.setDueDate(req.dueDate());
        task.setCreatedAt(now);
        task.setUpdatedAt(now);

        TaskEntity saved = taskRepository.saveAndFlush(task);

        Map<String, Object> auditMeta = new LinkedHashMap<>();
        auditMeta.put("teamId", team.getId().toString());
        auditMeta.put("title", saved.getTitle());
        auditMeta.put("priority", saved.getPriority().name());
        if (saved.getAssigneeEmployeeId() != null) {
            auditMeta.put("assigneeEmployeeId", saved.getAssigneeEmployeeId().toString());
        }
        auditService.record(team.getProjectId(), actor.userId(), actor.email(), "TASK_CREATED", "TASK", saved.getId().toString(), ipAddress, auditMeta);

        outboxPublisher.enqueue(
            saved.getProjectId(),
            "TASK",
            saved.getId().toString(),
            "task:" + saved.getTeamId(),
            OutboxEventType.TASK_CREATED,
            buildOutboxPayload(saved, actor.userId())
        );

        if (saved.getAssigneeEmployeeId() != null) {
            outboxPublisher.enqueue(
                saved.getProjectId(),
                "TASK",
                saved.getId().toString(),
                "task:" + saved.getTeamId(),
                OutboxEventType.TASK_ASSIGNED,
                buildOutboxPayload(saved, actor.userId())
            );
        }

        return hydrateResponses(List.of(saved)).getFirst();
    }

    @Transactional
    public TaskDtos.TaskResponse updateTask(
        AuthenticatedUser actor,
        UUID taskId,
        TaskDtos.UpdateTaskRequest req,
        String ipAddress
    ) {
        TaskEntity task = taskRepository.findById(taskId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Task not found."));
        TeamEntity team = requireAccessibleTeam(actor, task.getTeamId());
        requireUpdatePermission(actor, task, req);
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            throw new ApiException(HttpStatus.CONFLICT, "about:blank", "Team Archived", "Cannot modify tasks in an archived team.");
        }

        if (req.expectedVersion() != null && req.expectedVersion() != task.getVersion()) {
            throw new ApiException(
                HttpStatus.CONFLICT,
                "about:blank",
                "Version Conflict",
                "Task was modified concurrently. Please refresh and retry."
            );
        }

        TaskStatus oldStatus = task.getStatus();
        UUID oldAssignee = task.getAssigneeEmployeeId();

        if (req.title() != null) {
            if (!StringUtils.hasText(req.title())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "about:blank", "Invalid Title", "Task title cannot be blank.");
            }
            task.setTitle(req.title().trim());
        }
        if (req.description() != null) {
            task.setDescription(StringUtils.hasText(req.description()) ? req.description().trim() : null);
        }
        if (req.status() != null) {
            if (!oldStatus.canTransitionTo(req.status())) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "about:blank",
                    "Invalid Status Transition",
                    "Cannot transition task from " + oldStatus + " to " + req.status() + "."
                );
            }
            task.setStatus(req.status());
        }
        if (req.priority() != null) {
            task.setPriority(req.priority());
        }
        if (Boolean.TRUE.equals(req.clearAssignee())) {
            task.setAssigneeEmployeeId(null);
        } else if (req.assigneeEmployeeId() != null) {
            EmployeeEntity assignee = validateAssignee(team.getId(), req.assigneeEmployeeId());
            task.setAssigneeEmployeeId(assignee.getId());
        }
        if (Boolean.TRUE.equals(req.clearGithubPrUrl())) {
            task.setGithubPrUrl(null);
        } else if (req.githubPrUrl() != null) {
            task.setGithubPrUrl(validateGithubUrl(req.githubPrUrl(), "GitHub PR URL"));
        }
        if (Boolean.TRUE.equals(req.clearGithubIssueUrl())) {
            task.setGithubIssueUrl(null);
            task.setGithubIssueNumber(null);
            task.setGithubRepoId(null);
        } else if (req.githubIssueUrl() != null) {
            String issueUrl = validateGithubUrl(req.githubIssueUrl(), "GitHub Issue URL");
            task.setGithubIssueUrl(issueUrl);
            task.setGithubIssueNumber(resolveGithubIssueNumber(issueUrl, req.githubIssueNumber()));
            if (req.githubRepoId() != null) {
                task.setGithubRepoId(req.githubRepoId());
            }
        } else {
            if (req.githubIssueNumber() != null) {
                task.setGithubIssueNumber(req.githubIssueNumber());
            }
            if (req.githubRepoId() != null) {
                task.setGithubRepoId(req.githubRepoId());
            }
        }
        if (Boolean.TRUE.equals(req.clearDueDate())) {
            task.setDueDate(null);
        } else if (req.dueDate() != null) {
            task.setDueDate(req.dueDate());
        }

        task.setUpdatedAt(clock.instant());
        TaskEntity saved = taskRepository.saveAndFlush(task);

        Map<String, Object> auditMeta = new LinkedHashMap<>();
        auditMeta.put("teamId", team.getId().toString());
        auditMeta.put("status", saved.getStatus().name());
        auditService.record(team.getProjectId(), actor.userId(), actor.email(), "TASK_UPDATED", "TASK", saved.getId().toString(), ipAddress, auditMeta);

        if (saved.getStatus() != oldStatus) {
            Map<String, Object> statusPayload = buildOutboxPayload(saved, actor.userId());
            statusPayload.put("previousStatus", oldStatus.name());
            outboxPublisher.enqueue(
                saved.getProjectId(),
                "TASK",
                saved.getId().toString(),
                "task:" + saved.getTeamId(),
                OutboxEventType.TASK_STATUS_CHANGED,
                statusPayload
            );
        }

        if (saved.getAssigneeEmployeeId() != null && !Objects.equals(saved.getAssigneeEmployeeId(), oldAssignee)) {
            outboxPublisher.enqueue(
                saved.getProjectId(),
                "TASK",
                saved.getId().toString(),
                "task:" + saved.getTeamId(),
                OutboxEventType.TASK_ASSIGNED,
                buildOutboxPayload(saved, actor.userId())
            );
        }

        return hydrateResponses(List.of(saved)).getFirst();
    }

    @Transactional
    public void deleteTask(AuthenticatedUser actor, UUID taskId, String ipAddress) {
        TaskEntity task = taskRepository.findById(taskId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Task not found."));
        TeamEntity team = requireAccessibleTeam(actor, task.getTeamId());
        requireCreateOrDeletePermission(actor, task.getTeamId());
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            throw new ApiException(HttpStatus.CONFLICT, "about:blank", "Team Archived", "Cannot delete tasks in an archived team.");
        }

        taskRepository.delete(task);
        auditService.record(
            team.getProjectId(),
            actor.userId(),
            actor.email(),
            "TASK_DELETED",
            "TASK",
            task.getId().toString(),
            ipAddress,
            Map.of("teamId", team.getId().toString(), "title", task.getTitle())
        );
    }

    private TeamEntity requireAccessibleTeam(AuthenticatedUser actor, UUID teamId) {
        TeamEntity team = teamRepository.findById(teamId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Team not found."));
        if (actor.globalRole() == GlobalRole.PM) {
            return team;
        }
        EmployeeEntity emp = employeeRepository.findByUserId(actor.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Team not found."));
        boolean member = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(teamId, emp.getId(), TeamMembershipStatus.ACTIVE)
            .isPresent();
        if (!member) {
            throw new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Team not found.");
        }
        return team;
    }

    private void requireCreateOrDeletePermission(AuthenticatedUser actor, UUID teamId) {
        if (actor.globalRole() == GlobalRole.PM) {
            return;
        }
        TeamMembershipEntity membership = requireActiveMembership(actor, teamId);
        if (membership.getRole() == TeamRole.ENGINEER) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "about:blank",
                "Forbidden",
                "Engineers cannot create or delete tasks."
            );
        }
    }

    private void requireUpdatePermission(
        AuthenticatedUser actor,
        TaskEntity task,
        TaskDtos.UpdateTaskRequest req
    ) {
        if (actor.globalRole() == GlobalRole.PM) {
            return;
        }
        TeamMembershipEntity membership = requireActiveMembership(actor, task.getTeamId());
        if (membership.getRole() != TeamRole.ENGINEER) {
            return;
        }
        if (!Objects.equals(task.getAssigneeEmployeeId(), membership.getEmployeeId())) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "about:blank",
                "Forbidden",
                "Engineers can only update status on tasks assigned to themselves."
            );
        }
        boolean editsOtherFields = req.title() != null
            || req.description() != null
            || req.priority() != null
            || req.assigneeEmployeeId() != null
            || Boolean.TRUE.equals(req.clearAssignee())
            || req.githubPrUrl() != null
            || Boolean.TRUE.equals(req.clearGithubPrUrl())
            || req.githubIssueUrl() != null
            || Boolean.TRUE.equals(req.clearGithubIssueUrl())
            || req.githubIssueNumber() != null
            || req.githubRepoId() != null
            || req.dueDate() != null
            || Boolean.TRUE.equals(req.clearDueDate());
        if (editsOtherFields) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "about:blank",
                "Forbidden",
                "Engineers can only update task status."
            );
        }
    }

    private TeamMembershipEntity requireActiveMembership(AuthenticatedUser actor, UUID teamId) {
        EmployeeEntity emp = employeeRepository.findByUserId(actor.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Team not found."));
        return membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(teamId, emp.getId(), TeamMembershipStatus.ACTIVE)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Team not found."));
    }

    private Set<UUID> resolveAccessibleTeamIds(AuthenticatedUser actor) {
        if (actor.globalRole() == GlobalRole.PM) {
            List<ProjectEntity> projects = projectRepository.findAll();
            if (projects.isEmpty()) {
                return Set.of();
            }
            return teamRepository.findAll()
                .stream()
                .map(TeamEntity::getId)
                .collect(Collectors.toSet());
        }
        EmployeeEntity emp = employeeRepository.findByUserId(actor.userId()).orElse(null);
        if (emp == null) {
            return Set.of();
        }
        return membershipRepository.findAllByEmployeeIdAndStatus(emp.getId(), TeamMembershipStatus.ACTIVE)
            .stream()
            .map(TeamMembershipEntity::getTeamId)
            .collect(Collectors.toSet());
    }

    private EmployeeEntity validateAssignee(UUID teamId, UUID assigneeEmployeeId) {
        if (assigneeEmployeeId == null) {
            return null;
        }
        EmployeeEntity emp = employeeRepository.findById(assigneeEmployeeId)
            .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "about:blank", "Invalid Assignee", "Assignee employee not found."));
        boolean activeMember = membershipRepository
            .findByTeamIdAndEmployeeIdAndStatus(teamId, emp.getId(), TeamMembershipStatus.ACTIVE)
            .isPresent();
        if (!activeMember) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "about:blank",
                "Invalid Assignee",
                "Assignee must be an active member of the team."
            );
        }
        return emp;
    }

    private static String validateGithubUrl(String raw, String fieldLabel) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("https://github.com/")) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "about:blank",
                "Invalid GitHub URL",
                fieldLabel + " must start with https://github.com/."
            );
        }
        return trimmed;
    }

    private static Integer resolveGithubIssueNumber(String issueUrl, Integer explicitNumber) {
        if (explicitNumber != null) {
            if (explicitNumber <= 0) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "about:blank",
                    "Invalid GitHub Issue Number",
                    "GitHub issue number must be positive."
                );
            }
            return explicitNumber;
        }
        if (issueUrl == null) {
            return null;
        }
        int idx = issueUrl.indexOf("/issues/");
        if (idx < 0) {
            return null;
        }
        String tail = issueUrl.substring(idx + "/issues/".length());
        int end = 0;
        while (end < tail.length() && Character.isDigit(tail.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return null;
        }
        try {
            return Integer.parseInt(tail.substring(0, end));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Object> buildOutboxPayload(TaskEntity task, UUID actorUserId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", task.getId().toString());
        payload.put("projectId", task.getProjectId().toString());
        payload.put("teamId", task.getTeamId().toString());
        payload.put("title", task.getTitle());
        payload.put("status", task.getStatus().name());
        payload.put("actorUserId", actorUserId.toString());
        if (task.getAssigneeEmployeeId() != null) {
            payload.put("assigneeEmployeeId", task.getAssigneeEmployeeId().toString());
        }
        return payload;
    }

    private List<TaskDtos.TaskResponse> hydrateResponses(List<TaskEntity> tasks) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        Set<UUID> teamIds = tasks.stream().map(TaskEntity::getTeamId).collect(Collectors.toSet());
        Map<UUID, String> teamNames = teamRepository.findAllById(teamIds).stream()
            .collect(Collectors.toMap(TeamEntity::getId, TeamEntity::getName));

        Set<UUID> empIds = tasks.stream()
            .map(TaskEntity::getAssigneeEmployeeId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<UUID, String> empNames = empIds.isEmpty()
            ? Map.of()
            : employeeRepository.findAllById(empIds).stream()
                .collect(Collectors.toMap(EmployeeEntity::getId, EmployeeEntity::getFullName));

        return tasks.stream()
            .map(t -> new TaskDtos.TaskResponse(
                t.getId(),
                t.getProjectId(),
                t.getTeamId(),
                teamNames.getOrDefault(t.getTeamId(), "Team"),
                t.getTitle(),
                t.getDescription(),
                t.getStatus(),
                t.getPriority(),
                t.getAssigneeEmployeeId(),
                t.getAssigneeEmployeeId() == null ? null : empNames.get(t.getAssigneeEmployeeId()),
                t.getCreatedByUserId(),
                t.getGithubPrUrl(),
                t.getGithubIssueUrl(),
                t.getGithubIssueNumber(),
                t.getGithubRepoId(),
                t.getDueDate(),
                t.getVersion(),
                t.getCreatedAt(),
                t.getUpdatedAt()
            ))
            .toList();
    }
}
