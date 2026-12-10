package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.notification.NotificationService;
import com.promanage.project.MembershipStatus;
import com.promanage.project.ProjectMembershipRepository;
import com.promanage.user.GlobalRole;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Turns one stored delivery into routing work. Unknown event types and unsupported actions
 * become {@code IGNORED}; unmapped repositories become {@code UNASSIGNED} (feed only, no chat);
 * mapped repositories get one team-status row and one outbox event per selected team.
 */
@Component
public class GithubRoutingOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(GithubRoutingOutboxHandler.class);

    private final GithubDeliveryRepository deliveryRepository;
    private final GithubRoutingService routingService;
    private final GithubActivityService activityService;
    private final GithubConnectionRepository connectionRepository;
    private final ProjectMembershipRepository projectMembershipRepository;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public GithubRoutingOutboxHandler(
        GithubDeliveryRepository deliveryRepository,
        GithubRoutingService routingService,
        GithubActivityService activityService,
        GithubConnectionRepository connectionRepository,
        ProjectMembershipRepository projectMembershipRepository,
        NotificationService notificationService,
        ObjectMapper objectMapper,
        Clock clock
    ) {
        this.deliveryRepository = deliveryRepository;
        this.routingService = routingService;
        this.activityService = activityService;
        this.connectionRepository = connectionRepository;
        this.projectMembershipRepository = projectMembershipRepository;
        this.notificationService = notificationService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    public boolean supports(String eventType) {
        return OutboxEventType.GITHUB_DELIVERY_RECEIVED.equals(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        UUID deliveryRowId = readDeliveryRowId(event.payloadJson());
        GithubDeliveryRepository.DeliveryRow delivery = deliveryRepository.findById(deliveryRowId)
            .orElseThrow(() -> new IllegalStateException("GitHub delivery row not found: " + deliveryRowId));
        if (!"RECEIVED".equals(delivery.status())) {
            return;
        }
        Instant now = Instant.now(clock);

        if ("ping".equals(delivery.eventType())) {
            deliveryRepository.markStatus(delivery.id(), "IGNORED", now);
            log.info(
                "GitHub webhook ping verified connectionId={} deliveryId={}",
                delivery.connectionId(),
                delivery.deliveryId()
            );
            return;
        }
        if (delivery.rawPayload() == null) {
            deliveryRepository.recordError(delivery.id(), "Payload was purged before routing.");
            deliveryRepository.markStatus(delivery.id(), "DEAD", now);
            log.error("GitHub delivery has no payload deliveryId={}", delivery.deliveryId());
            return;
        }

        JsonNode payload;
        try {
            payload = objectMapper.readTree(delivery.rawPayload());
        } catch (Exception ex) {
            deliveryRepository.recordError(delivery.id(), "Stored payload is not valid JSON.");
            deliveryRepository.markStatus(delivery.id(), "DEAD", now);
            log.error("GitHub delivery payload is unreadable deliveryId={}", delivery.deliveryId(), ex);
            return;
        }

        Optional<GithubRoutingService.Plan> plan =
            routingService.plan(delivery, payload, delivery.receivedAt());
        if (plan.isEmpty()) {
            deliveryRepository.markStatus(delivery.id(), "IGNORED", now);
            log.debug(
                "Ignored GitHub event eventType={} deliveryId={}",
                delivery.eventType(),
                delivery.deliveryId()
            );
            return;
        }

        GithubRoutingService.Plan routing = plan.get();
        if (routing.activeTeams().isEmpty() && routing.archivedTeams().isEmpty()) {
            storeUnassigned(event.id(), delivery, routing);
            deliveryRepository.markStatus(delivery.id(), "UNASSIGNED", now);
            log.info(
                "GitHub delivery has no matching team deliveryId={} repo={}",
                delivery.deliveryId(),
                delivery.repoFullName()
            );
            return;
        }

        for (UUID teamId : routing.archivedTeams()) {
            storeArchivedSkip(delivery, routing, teamId);
        }
        routingService.applyRouting(delivery, routing, now);
    }

    private void storeUnassigned(
        UUID outboxEventId,
        GithubDeliveryRepository.DeliveryRow delivery,
        GithubRoutingService.Plan plan
    ) {
        GithubActivityService.Actor actor = activityService
            .resolveActor(delivery.projectId(), plan.event().actorLogin())
            .orElse(null);
        activityService.store(GithubActivityEventFactory.create(
            delivery,
            plan.repository(),
            null,
            plan.event(),
            "UNASSIGNED",
            actor == null ? null : actor.employeeId(),
            actor == null ? plan.event().actorLogin() : actor.displayName()
        ));
        boolean shouldNotifyPm = connectionRepository.findById(delivery.connectionId())
            .map(GithubConnectionEntity::isNotifyUnassignedRepoEvents)
            .orElse(false);
        if (shouldNotifyPm) {
            projectMembershipRepository
                .findByProjectIdAndRoleAndStatus(delivery.projectId(), GlobalRole.PM, MembershipStatus.ACTIVE)
                .ifPresent(pm -> notificationService.createIdempotent(
                    outboxEventId,
                    pm.getUserId(),
                    delivery.projectId(),
                    "GITHUB_UNASSIGNED_EVENT",
                    "Unassigned GitHub event: " + delivery.repoFullName(),
                    "Received " + delivery.eventType() + " on unmapped repository " + delivery.repoFullName() + ".",
                    "/github"
                ));
        }
    }

    private void storeArchivedSkip(
        GithubDeliveryRepository.DeliveryRow delivery,
        GithubRoutingService.Plan plan,
        UUID teamId
    ) {
        GithubActivityService.Actor actor = activityService
            .resolveActor(delivery.projectId(), plan.event().actorLogin())
            .orElse(null);
        activityService.store(GithubActivityEventFactory.create(
            delivery,
            plan.repository(),
            teamId,
            plan.event(),
            "SKIPPED_TEAM_ARCHIVED",
            actor == null ? null : actor.employeeId(),
            actor == null ? plan.event().actorLogin() : actor.displayName()
        ));
    }

    private UUID readDeliveryRowId(String payloadJson) {
        try {
            JsonNode payload = objectMapper.readTree(payloadJson == null ? "{}" : payloadJson);
            String raw = payload.path("deliveryRowId").asText(null);
            if (!StringUtils.hasText(raw)) {
                throw new IllegalStateException("GITHUB_DELIVERY_RECEIVED payload has no deliveryRowId");
            }
            return UUID.fromString(raw);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid GITHUB_DELIVERY_RECEIVED payload", ex);
        }
    }
}
