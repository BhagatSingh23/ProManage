package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.common.outbox.OutboxPublisher;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamStatus;
import com.promanage.team.TeamRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Decides which teams a delivery belongs to, then stores the per-team work in one Postgres
 * transaction (team status rows plus one outbox event per team).
 */
@Service
public class GithubRoutingService {

    private static final Logger log = LoggerFactory.getLogger(GithubRoutingService.class);

    public record Plan(
        GithubRepositoryEntity repository,
        NormalizedGithubEvent event,
        List<UUID> activeTeams,
        List<UUID> archivedTeams
    ) {}

    private final GithubMappingRepository mappingRepository;
    private final GithubRepositoryJpaRepository repositoryRepository;
    private final TeamRepository teamRepository;
    private final GithubDeliveryRepository deliveryRepository;
    private final GithubEventHandlerRegistry handlerRegistry;
    private final OutboxPublisher outboxPublisher;

    public GithubRoutingService(
        GithubMappingRepository mappingRepository,
        GithubRepositoryJpaRepository repositoryRepository,
        TeamRepository teamRepository,
        GithubDeliveryRepository deliveryRepository,
        GithubEventHandlerRegistry handlerRegistry,
        OutboxPublisher outboxPublisher
    ) {
        this.mappingRepository = mappingRepository;
        this.repositoryRepository = repositoryRepository;
        this.teamRepository = teamRepository;
        this.deliveryRepository = deliveryRepository;
        this.handlerRegistry = handlerRegistry;
        this.outboxPublisher = outboxPublisher;
    }

    /**
     * @return empty when the event type or action is not supported (the delivery becomes
     *     {@code IGNORED}); otherwise the normalized event and the teams it targets
     */
    public Optional<Plan> plan(
        GithubDeliveryRepository.DeliveryRow delivery,
        JsonNode payload,
        Instant receivedAt
    ) {
        if (delivery.githubRepoId() == null) {
            return Optional.empty();
        }
        Optional<NormalizedGithubEvent> normalized =
            handlerRegistry.normalize(delivery.eventType(), payload, receivedAt);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        NormalizedGithubEvent event = normalized.get();
        GithubRepositoryEntity repository = repositoryRepository
            .findByConnectionIdAndGithubRepoId(delivery.connectionId(), delivery.githubRepoId())
            .filter(r -> r.getProjectId().equals(delivery.projectId()))
            .orElse(null);
        if (repository == null) {
            return Optional.of(new Plan(null, event, List.of(), List.of()));
        }

        List<UUID> activeTeams = new ArrayList<>();
        List<UUID> archivedTeams = new ArrayList<>();
        for (GithubMappingRepository.MappingRow mapping : mappingRepository.findAllByRepository(repository.getId())) {
            Optional<TeamEntity> team = teamRepository.findById(mapping.teamId());
            if (team.isEmpty() || !team.get().getProjectId().equals(delivery.projectId())) {
                continue;
            }
            if (team.get().getStatus() == TeamStatus.ARCHIVED) {
                archivedTeams.add(mapping.teamId());
                continue;
            }
            if (matches(mapping, event)) {
                activeTeams.add(mapping.teamId());
            }
        }
        return Optional.of(new Plan(repository, event, List.copyOf(activeTeams), List.copyOf(archivedTeams)));
    }

    @Transactional
    public void applyRouting(GithubDeliveryRepository.DeliveryRow delivery, Plan plan, Instant now) {
        for (UUID teamId : plan.archivedTeams()) {
            deliveryRepository.insertTeamStatusIfAbsent(
                delivery.projectId(),
                delivery.id(),
                teamId,
                "SKIPPED_TEAM_ARCHIVED"
            );
        }
        for (UUID teamId : plan.activeTeams()) {
            boolean inserted = deliveryRepository.insertTeamStatusIfAbsent(
                delivery.projectId(),
                delivery.id(),
                teamId,
                "PENDING"
            );
            if (!inserted) {
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("deliveryRowId", delivery.id().toString());
            payload.put("teamId", teamId.toString());
            outboxPublisher.enqueue(
                delivery.projectId(),
                "GITHUB_TEAM_DELIVERY",
                delivery.id() + ":" + teamId,
                delivery.connectionId().toString(),
                OutboxEventType.GITHUB_TEAM_DELIVERY,
                payload
            );
        }
        deliveryRepository.markStatus(delivery.id(), "ROUTED", now);
        log.info(
            "Routed GitHub delivery deliveryId={} eventType={} activeTeams={} archivedTeams={}",
            delivery.deliveryId(),
            delivery.eventType(),
            plan.activeTeams().size(),
            plan.archivedTeams().size()
        );
    }

    /**
     * Event type filter AND branch filter AND label filter. An empty list means no restriction.
     * Label filters apply only to pull requests: a PR without labels never matches a label
     * filter, and push/workflow events never match one either.
     */
    static boolean matches(GithubMappingRepository.MappingRow mapping, NormalizedGithubEvent event) {
        if (!mapping.eventTypes().isEmpty() && !mapping.eventTypes().contains(event.eventName())) {
            return false;
        }
        if (!mapping.branchPatterns().isEmpty()) {
            if (event.branch() == null || !GithubGlobMatcher.matchesAny(mapping.branchPatterns(), event.branch())) {
                return false;
            }
        }
        if (!mapping.labels().isEmpty()) {
            if (event.labels().isEmpty()) {
                return false;
            }
            boolean labelMatched = false;
            for (String configured : mapping.labels()) {
                for (String actual : event.labels()) {
                    if (configured.toLowerCase(Locale.ROOT).equals(actual.toLowerCase(Locale.ROOT))) {
                        labelMatched = true;
                        break;
                    }
                }
                if (labelMatched) {
                    break;
                }
            }
            if (!labelMatched) {
                return false;
            }
        }
        return true;
    }
}
