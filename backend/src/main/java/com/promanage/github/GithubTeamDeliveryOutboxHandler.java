package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.chat.ChatRoomEntity;
import com.promanage.chat.ChatRoomRepository;
import com.promanage.chat.ChatRoomStatus;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.notification.NotificationService;
import com.promanage.notification.PushNotificationPayload;
import com.promanage.notification.PushSender;
import com.promanage.team.TeamEntity;
import com.promanage.team.TeamMembershipEntity;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRepository;
import com.promanage.team.TeamStatus;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Delivers one routing decision to one team: the feed document and one idempotent chat message.
 * Failures are recorded per team and retried by the dispatcher; one team's failure never
 * affects another team's delivery.
 */
@Component
public class GithubTeamDeliveryOutboxHandler implements OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(GithubTeamDeliveryOutboxHandler.class);
    private static final Set<String> FINISHED_TEAM_STATUSES =
        Set.of("DELIVERED", "DEAD", "SKIPPED_TEAM_ARCHIVED");

    private final GithubDeliveryRepository deliveryRepository;
    private final GithubRepositoryJpaRepository repositoryRepository;
    private final TeamRepository teamRepository;
    private final ChatRoomRepository chatRoomRepository;
    private final GithubEventHandlerRegistry handlerRegistry;
    private final GithubTeamDeliveryChatService chatService;
    private final GithubActivityService activityService;
    private final GithubTeamDeliveryFailureRecorder failureRecorder;
    private final TeamMembershipRepository membershipRepository;
    private final EmployeeRepository employeeRepository;
    private final NotificationService notificationService;
    private final PushSender pushSender;
    private final ObjectMapper objectMapper;

    public GithubTeamDeliveryOutboxHandler(
        GithubDeliveryRepository deliveryRepository,
        GithubRepositoryJpaRepository repositoryRepository,
        TeamRepository teamRepository,
        ChatRoomRepository chatRoomRepository,
        GithubEventHandlerRegistry handlerRegistry,
        GithubTeamDeliveryChatService chatService,
        GithubActivityService activityService,
        GithubTeamDeliveryFailureRecorder failureRecorder,
        TeamMembershipRepository membershipRepository,
        EmployeeRepository employeeRepository,
        NotificationService notificationService,
        PushSender pushSender,
        ObjectMapper objectMapper
    ) {
        this.deliveryRepository = deliveryRepository;
        this.repositoryRepository = repositoryRepository;
        this.teamRepository = teamRepository;
        this.chatRoomRepository = chatRoomRepository;
        this.handlerRegistry = handlerRegistry;
        this.chatService = chatService;
        this.activityService = activityService;
        this.failureRecorder = failureRecorder;
        this.membershipRepository = membershipRepository;
        this.employeeRepository = employeeRepository;
        this.notificationService = notificationService;
        this.pushSender = pushSender;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String eventType) {
        return OutboxEventType.GITHUB_TEAM_DELIVERY.equals(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        JsonNode payload = parse(event.payloadJson());
        UUID deliveryRowId = UUID.fromString(payload.path("deliveryRowId").asText());
        UUID teamId = UUID.fromString(payload.path("teamId").asText());

        GithubDeliveryRepository.DeliveryRow delivery = deliveryRepository.findById(deliveryRowId)
            .orElseThrow(() -> new IllegalStateException("GitHub delivery row not found: " + deliveryRowId));
        GithubDeliveryRepository.TeamStatusRow teamStatus = deliveryRepository
            .findTeamStatus(deliveryRowId, teamId)
            .orElseThrow(() -> new IllegalStateException(
                "GitHub team delivery status not found: " + deliveryRowId + "/" + teamId));
        if (FINISHED_TEAM_STATUSES.contains(teamStatus.status())) {
            return;
        }

        try {
            deliver(event.id(), delivery, teamId);
        } catch (RuntimeException ex) {
            int attempts = failureRecorder.record(
                deliveryRowId,
                teamId,
                ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()
            );
            log.warn(
                "GitHub team delivery failed deliveryId={} teamId={} attempt={}",
                delivery.deliveryId(),
                teamId,
                attempts,
                ex
            );
            throw ex;
        }
    }

    private void deliver(UUID outboxEventId, GithubDeliveryRepository.DeliveryRow delivery, UUID teamId) {
        TeamEntity team = teamRepository.findById(teamId)
            .orElseThrow(() -> new IllegalStateException("Team not found: " + teamId));
        if (team.getStatus() == TeamStatus.ARCHIVED) {
            skipArchived(delivery, teamId, "Team was archived before the event was delivered.");
            return;
        }

        ChatRoomEntity room = chatRoomRepository.findByTeamId(teamId)
            .orElseThrow(() -> new IllegalStateException("Team chat room not found for team " + teamId));
        if (room.getStatus() != ChatRoomStatus.ACTIVE) {
            skipArchived(delivery, teamId, "Team chat room is read-only.");
            return;
        }

        if (delivery.rawPayload() == null) {
            throw new IllegalStateException("Payload was purged before the team delivery ran.");
        }
        JsonNode payload;
        try {
            payload = objectMapper.readTree(delivery.rawPayload());
        } catch (Exception ex) {
            throw new IllegalStateException("Stored payload is not valid JSON.", ex);
        }
        Optional<NormalizedGithubEvent> normalized =
            handlerRegistry.normalize(delivery.eventType(), payload, delivery.receivedAt());
        if (normalized.isEmpty()) {
            deliveryRepository.markTeamDead(deliveryId(delivery), teamId, "Unsupported event for team delivery.");
            return;
        }
        GithubRepositoryEntity repository = repositoryRepository
            .findByConnectionIdAndGithubRepoId(delivery.connectionId(), delivery.githubRepoId())
            .orElse(null);

        UUID messageId = chatService.deliver(delivery, repository, teamId, room, normalized.get());
        deliveryRepository.markTeamDelivered(deliveryId(delivery), teamId, messageId);
        notifyTeamMembers(outboxEventId, delivery, team, normalized.get());
        log.info(
            "Delivered GitHub event to team deliveryId={} teamId={} messageId={}",
            delivery.deliveryId(),
            teamId,
            messageId
        );
    }

    private void notifyTeamMembers(
        UUID outboxEventId,
        GithubDeliveryRepository.DeliveryRow delivery,
        TeamEntity team,
        NormalizedGithubEvent event
    ) {
        String title = "GitHub " + event.eventName() + " in " + delivery.repoFullName();
        if (title.length() > 200) {
            title = title.substring(0, 200);
        }
        String body = event.summary();
        String linkRoute = "/github";
        for (TeamMembershipEntity membership :
                membershipRepository.findByTeamIdAndStatusOrderByCreatedAtAsc(team.getId(), TeamMembershipStatus.ACTIVE)) {
            UUID userId = employeeRepository.findById(membership.getEmployeeId())
                .map(EmployeeEntity::getUserId)
                .orElse(null);
            if (userId != null) {
                boolean created = notificationService.createIdempotent(
                    outboxEventId,
                    userId,
                    delivery.projectId(),
                    "GITHUB_ACTIVITY",
                    title,
                    body,
                    linkRoute
                );
                if (created) {
                    pushSender.send(new PushNotificationPayload(
                        userId,
                        delivery.projectId(),
                        "GITHUB_ACTIVITY",
                        title,
                        body,
                        linkRoute
                    ));
                }
            }
        }
    }

    private void skipArchived(
        GithubDeliveryRepository.DeliveryRow delivery,
        UUID teamId,
        String reason
    ) {
        if (delivery.rawPayload() == null) {
            deliveryRepository.markTeamSkipped(deliveryId(delivery), teamId, reason);
            return;
        }
        JsonNode payload;
        try {
            payload = objectMapper.readTree(delivery.rawPayload());
        } catch (Exception ex) {
            throw new IllegalStateException("Stored payload is not valid JSON.", ex);
        }
        handlerRegistry.normalize(delivery.eventType(), payload, delivery.receivedAt())
            .ifPresent(event -> activityService.store(GithubActivityEventFactory.create(
                delivery,
                null,
                teamId,
                event,
                "SKIPPED_TEAM_ARCHIVED",
                null,
                event.actorLogin()
            )));
        deliveryRepository.markTeamSkipped(deliveryId(delivery), teamId, reason);
    }

    private static UUID deliveryId(GithubDeliveryRepository.DeliveryRow delivery) {
        return delivery.id();
    }

    private JsonNode parse(String payloadJson) {
        try {
            JsonNode payload = objectMapper.readTree(payloadJson == null ? "{}" : payloadJson);
            if (!StringUtils.hasText(payload.path("deliveryRowId").asText(null))
                || !StringUtils.hasText(payload.path("teamId").asText(null))) {
                throw new IllegalStateException("GITHUB_TEAM_DELIVERY payload needs deliveryRowId and teamId");
            }
            return payload;
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid GITHUB_TEAM_DELIVERY payload", ex);
        }
    }
}
