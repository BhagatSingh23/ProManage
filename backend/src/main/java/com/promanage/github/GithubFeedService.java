package com.promanage.github;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.error.ApiException;
import com.promanage.github.GithubFeedDtos.FeedItemResponse;
import com.promanage.github.GithubFeedDtos.FeedPageResponse;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRepository;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.GlobalRole;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Activity feed. PMs see every event in the project, including unmapped {@code UNASSIGNED}
 * ones. Members see only their own teams; another team's id is reported as 404 so team
 * existence is not revealed.
 */
@Service
public class GithubFeedService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 100;

    private final GithubActivityRepository activityRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository membershipRepository;
    private final EmployeeRepository employeeRepository;
    private final ProjectRepository projectRepository;

    public GithubFeedService(
        GithubActivityRepository activityRepository,
        TeamRepository teamRepository,
        TeamMembershipRepository membershipRepository,
        EmployeeRepository employeeRepository,
        ProjectRepository projectRepository
    ) {
        this.activityRepository = activityRepository;
        this.teamRepository = teamRepository;
        this.membershipRepository = membershipRepository;
        this.employeeRepository = employeeRepository;
        this.projectRepository = projectRepository;
    }

    @Transactional(readOnly = true)
    public FeedPageResponse feed(
        AuthenticatedUser actor,
        UUID teamId,
        UUID repositoryId,
        String eventType,
        String actorLogin,
        String cursor,
        Integer requestedLimit,
        String scope
    ) {
        int limit = normalizeLimit(requestedLimit);
        boolean isPm = actor.globalRole() == GlobalRole.PM;
        boolean unassignedOnly = "unassigned".equals(scope);
        if (scope != null && !unassignedOnly) {
            throw ApiException.badRequest("invalid-feed-scope", "Bad Request", "scope must be 'unassigned'.");
        }
        if (unassignedOnly) {
            if (!isPm) {
                throw ApiException.forbidden(
                    "github-feed-forbidden",
                    "Forbidden",
                    "Only the project manager can list unassigned repository events."
                );
            }
            if (teamId != null) {
                throw ApiException.badRequest(
                    "invalid-feed-filter",
                    "Bad Request",
                    "scope=unassigned cannot be combined with teamId."
                );
            }
        }
        if (eventType != null && !GithubEventNames.SELECTABLE_SET.contains(eventType)) {
            throw ApiException.badRequest(
                "invalid-event-type",
                "Bad Request",
                "Unsupported event type: " + eventType + "."
            );
        }

        UUID projectId = projectRepository.findFirstByOrderByCreatedAtAsc()
            .map(ProjectEntity::getId)
            .orElseThrow(() -> ApiException.conflict(
                "project-required",
                "Conflict",
                "Create the project before reading the GitHub feed."
            ));

        Collection<UUID> teamIds = null;
        if (!unassignedOnly) {
            Optional<EmployeeEntity> employee = employeeRepository.findByUserId(actor.userId());
            if (teamId != null) {
                TeamEntity team = teamRepository.findById(teamId)
                    .filter(t -> t.getProjectId().equals(projectId))
                    .orElseThrow(GithubFeedService::teamNotFound);
                if (!isPm) {
                    boolean member = employee
                        .flatMap(emp -> membershipRepository.findByTeamIdAndEmployeeIdAndStatus(
                            team.getId(),
                            emp.getId(),
                            TeamMembershipStatus.ACTIVE
                        ))
                        .isPresent();
                    if (!member) {
                        throw teamNotFound();
                    }
                }
                teamIds = List.of(team.getId());
            } else if (!isPm) {
                if (employee.isEmpty()) {
                    return new FeedPageResponse(List.of(), null, false);
                }
                teamIds = membershipRepository
                    .findAllByEmployeeIdAndStatus(employee.get().getId(), TeamMembershipStatus.ACTIVE)
                    .stream()
                    .map(m -> m.getTeamId())
                    .distinct()
                    .toList();
                if (teamIds.isEmpty()) {
                    return new FeedPageResponse(List.of(), null, false);
                }
            }
        }

        GithubActivityRepository.FeedCursor before = decodeCursor(cursor);
        List<GithubActivityEventDocument> documents = activityRepository.feed(
            projectId,
            teamIds,
            unassignedOnly,
            repositoryId,
            eventType,
            StringUtils.hasText(actorLogin) ? actorLogin.trim() : null,
            before,
            limit
        );
        boolean hasMore = documents.size() > limit;
        List<GithubActivityEventDocument> page = hasMore ? documents.subList(0, limit) : documents;

        Map<UUID, String> teamNames = loadTeamNames(page);
        Map<UUID, String> actorNames = loadActorNames(page);

        List<FeedItemResponse> items = new ArrayList<>(page.size());
        for (GithubActivityEventDocument doc : page) {
            UUID docTeamId = doc.getTeamId() == null ? null : UUID.fromString(doc.getTeamId());
            UUID employeeId = doc.getActorEmployeeId() == null ? null : UUID.fromString(doc.getActorEmployeeId());
            String actorName = employeeId == null ? null : actorNames.get(employeeId);
            if (actorName == null) {
                actorName = doc.getActorNameSnapshot() != null ? doc.getActorNameSnapshot() : doc.getActorLogin();
            }
            items.add(new FeedItemResponse(
                doc.getEventId(),
                doc.getDeliveryId(),
                doc.getRepositoryId() == null ? null : UUID.fromString(doc.getRepositoryId()),
                doc.getGithubRepoId(),
                doc.getRepoFullName(),
                docTeamId,
                docTeamId == null ? null : teamNames.get(docTeamId),
                doc.getEventName(),
                doc.getActorLogin(),
                employeeId,
                actorName,
                doc.getBranch(),
                doc.getTag(),
                doc.isBranchCreate(),
                doc.isBranchDelete(),
                doc.isForcePush(),
                doc.getPrNumber(),
                doc.getPrTitle(),
                doc.getUrl(),
                doc.getCommitCount(),
                doc.getConclusion(),
                doc.getWorkflowName(),
                doc.getSummaryText(),
                doc.getStatus(),
                doc.getOccurredAt(),
                doc.getReceivedAt()
            ));
        }

        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            GithubActivityEventDocument last = page.get(page.size() - 1);
            nextCursor = encodeCursor(new GithubActivityRepository.FeedCursor(
                last.getOccurredAt(),
                last.getEventId()
            ));
        }
        return new FeedPageResponse(items, nextCursor, hasMore);
    }

    private Map<UUID, String> loadTeamNames(List<GithubActivityEventDocument> page) {
        List<UUID> ids = page.stream()
            .map(GithubActivityEventDocument::getTeamId)
            .filter(java.util.Objects::nonNull)
            .map(UUID::fromString)
            .distinct()
            .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return teamRepository.findAllById(ids).stream()
            .collect(Collectors.toMap(TeamEntity::getId, TeamEntity::getName));
    }

    private Map<UUID, String> loadActorNames(List<GithubActivityEventDocument> page) {
        List<UUID> ids = page.stream()
            .map(GithubActivityEventDocument::getActorEmployeeId)
            .filter(java.util.Objects::nonNull)
            .map(UUID::fromString)
            .distinct()
            .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return employeeRepository.findAllByIdIn(ids).stream()
            .collect(Collectors.toMap(
                EmployeeEntity::getId,
                e -> e.getFullName() == null ? "" : e.getFullName(),
                (a, b) -> a
            ));
    }

    private static int normalizeLimit(Integer requested) {
        if (requested == null) {
            return DEFAULT_LIMIT;
        }
        if (requested < 1 || requested > MAX_LIMIT) {
            throw ApiException.badRequest(
                "invalid-page-size",
                "Bad Request",
                "limit must be between 1 and " + MAX_LIMIT + "."
            );
        }
        return requested;
    }

    private static ApiException teamNotFound() {
        return ApiException.notFound("team-not-found", "Not Found", "Team not found.");
    }

    static String encodeCursor(GithubActivityRepository.FeedCursor cursor) {
        String raw = cursor.occurredAt().toEpochMilli() + "|" + cursor.eventId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static GithubActivityRepository.FeedCursor decodeCursor(String cursor) {
        if (!StringUtils.hasText(cursor)) {
            return null;
        }
        try {
            String raw = new String(
                Base64.getUrlDecoder().decode(cursor.trim()),
                StandardCharsets.UTF_8
            );
            int separator = raw.indexOf('|');
            if (separator <= 0 || separator == raw.length() - 1) {
                throw new IllegalArgumentException("malformed cursor");
            }
            return new GithubActivityRepository.FeedCursor(
                Instant.ofEpochMilli(Long.parseLong(raw.substring(0, separator))),
                raw.substring(separator + 1)
            );
        } catch (RuntimeException ex) {
            throw ApiException.badRequest(
                "invalid-cursor",
                "Bad Request",
                "The feed cursor is not valid."
            );
        }
    }
}
