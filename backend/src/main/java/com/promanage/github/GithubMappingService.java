package com.promanage.github;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.audit.AuditService;
import com.promanage.common.error.ApiException;
import com.promanage.github.GithubMappingDtos.MappingResponse;
import com.promanage.github.GithubMappingDtos.UpsertMappingRequest;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class GithubMappingService {

    private static final int MAX_LIST_SIZE = 20;
    private static final int MAX_PATTERN_LENGTH = 100;
    private static final int MAX_LABEL_LENGTH = 100;
    /** Globs only: letters, digits and . _ - / plus the wildcards * ?. No regex syntax. */
    private static final Pattern BRANCH_PATTERN = Pattern.compile("^[A-Za-z0-9._?*/-]+$");

    private final GithubMappingRepository mappingRepository;
    private final GithubRepositoryJpaRepository repositoryRepository;
    private final TeamRepository teamRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final Clock clock;

    public GithubMappingService(
        GithubMappingRepository mappingRepository,
        GithubRepositoryJpaRepository repositoryRepository,
        TeamRepository teamRepository,
        ProjectRepository projectRepository,
        AuditService auditService,
        Clock clock
    ) {
        this.mappingRepository = mappingRepository;
        this.repositoryRepository = repositoryRepository;
        this.teamRepository = teamRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<MappingResponse> listMappings(AuthenticatedUser actor, UUID repositoryId) {
        ProjectEntity project = requireProject();
        requireRepository(project.getId(), repositoryId);
        return mappingRepository.findAllByRepository(repositoryId).stream()
            .map(this::toResponse)
            .toList();
    }

    @Transactional
    public MappingResponse upsertMapping(
        AuthenticatedUser actor,
        UUID repositoryId,
        UUID teamId,
        UpsertMappingRequest req,
        String clientIp
    ) {
        ProjectEntity project = requireProject();
        GithubRepositoryEntity repository = requireRepository(project.getId(), repositoryId);
        TeamEntity team = teamRepository.findById(teamId)
            .filter(t -> t.getProjectId().equals(project.getId()))
            .orElseThrow(() -> ApiException.notFound(
                "team-not-found",
                "Not Found",
                "Team not found."
            ));

        List<String> eventTypes = validateEventTypes(req.eventTypes());
        List<String> branchPatterns = validateBranchPatterns(req.branchPatterns());
        List<String> labels = validateLabels(req.labels());

        Instant now = Instant.now(clock);
        boolean created = mappingRepository.insertIfAbsent(
            UUID.randomUUID(),
            project.getId(),
            repository.getId(),
            teamId,
            eventTypes,
            branchPatterns,
            labels,
            actor.userId(),
            now
        );
        if (!created) {
            mappingRepository.update(repository.getId(), teamId, eventTypes, branchPatterns, labels, now);
        }

        GithubMappingRepository.MappingRow row = mappingRepository
            .findByRepositoryAndTeam(repository.getId(), teamId)
            .orElseThrow(() -> new IllegalStateException("Mapping disappeared after upsert"));

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("repositoryId", repository.getId().toString());
        details.put("teamId", teamId.toString());
        details.put("eventTypes", eventTypes);
        details.put("branchPatterns", branchPatterns);
        details.put("labels", labels);
        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            created ? "GITHUB_MAPPING_CREATED" : "GITHUB_MAPPING_UPDATED",
            "GITHUB_REPOSITORY",
            repository.getId().toString(),
            clientIp,
            details
        );
        return toResponse(row, team.getName());
    }

    @Transactional
    public void deleteMapping(AuthenticatedUser actor, UUID repositoryId, UUID teamId, String clientIp) {
        ProjectEntity project = requireProject();
        GithubRepositoryEntity repository = requireRepository(project.getId(), repositoryId);
        int deleted = mappingRepository.delete(repository.getId(), teamId);
        if (deleted == 0) {
            throw ApiException.notFound(
                "github-mapping-not-found",
                "Not Found",
                "GitHub repository mapping not found."
            );
        }
        auditService.record(
            project.getId(),
            actor.userId(),
            actor.email(),
            "GITHUB_MAPPING_DELETED",
            "GITHUB_REPOSITORY",
            repository.getId().toString(),
            clientIp,
            Map.of("teamId", teamId.toString())
        );
    }

    private ProjectEntity requireProject() {
        return projectRepository.findFirstByOrderByCreatedAtAsc()
            .orElseThrow(() -> ApiException.conflict(
                "project-required",
                "Conflict",
                "Create the project before configuring GitHub."
            ));
    }

    private GithubRepositoryEntity requireRepository(UUID projectId, UUID repositoryId) {
        return repositoryRepository.findByIdAndProjectId(repositoryId, projectId)
            .orElseThrow(() -> ApiException.notFound(
                "github-repository-not-found",
                "Not Found",
                "GitHub repository not found."
            ));
    }

    private static List<String> validateEventTypes(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > MAX_LIST_SIZE) {
            throw invalid("At most " + MAX_LIST_SIZE + " event types are allowed.");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String value : raw) {
            String eventType = value == null ? null : value.trim();
            if (!StringUtils.hasText(eventType) || !GithubEventNames.SELECTABLE_SET.contains(eventType)) {
                throw invalid("Unsupported event type: " + value + ".");
            }
            unique.add(eventType);
        }
        return List.copyOf(unique);
    }

    private static List<String> validateBranchPatterns(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > MAX_LIST_SIZE) {
            throw invalid("At most " + MAX_LIST_SIZE + " branch patterns are allowed.");
        }
        List<String> result = new ArrayList<>();
        for (String value : raw) {
            String pattern = value == null ? null : value.trim();
            if (!StringUtils.hasText(pattern)
                || pattern.length() > MAX_PATTERN_LENGTH
                || !BRANCH_PATTERN.matcher(pattern).matches()
                || pattern.startsWith("/")
                || pattern.endsWith("/")
                || pattern.contains("//")) {
                throw invalid("Invalid branch pattern: " + value + ".");
            }
            result.add(pattern);
        }
        return List.copyOf(result);
    }

    private static List<String> validateLabels(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > MAX_LIST_SIZE) {
            throw invalid("At most " + MAX_LIST_SIZE + " labels are allowed.");
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (String value : raw) {
            String label = value == null ? null : value.trim();
            if (!StringUtils.hasText(label) || label.length() > MAX_LABEL_LENGTH) {
                throw invalid("Invalid label: " + value + ".");
            }
            for (int i = 0; i < label.length(); i++) {
                if (label.charAt(i) < 0x20 || label.charAt(i) == 0x7f) {
                    throw invalid("Invalid label: control characters are not allowed.");
                }
            }
            unique.putIfAbsent(label.toLowerCase(Locale.ROOT), label);
        }
        return List.copyOf(unique.values());
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest("invalid-github-mapping", "Bad Request", message);
    }

    private MappingResponse toResponse(GithubMappingRepository.MappingRow row) {
        String teamName = teamRepository.findById(row.teamId()).map(TeamEntity::getName).orElse(null);
        return toResponse(row, teamName);
    }

    private MappingResponse toResponse(GithubMappingRepository.MappingRow row, String teamName) {
        return new MappingResponse(
            row.id(),
            row.projectId(),
            row.repositoryId(),
            row.teamId(),
            teamName,
            row.eventTypes(),
            row.branchPatterns(),
            row.labels(),
            row.createdAt(),
            row.updatedAt()
        );
    }
}
