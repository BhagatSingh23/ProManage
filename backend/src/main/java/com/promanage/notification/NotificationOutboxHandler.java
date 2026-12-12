package com.promanage.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.chat.ChatMemberEntity;
import com.promanage.chat.ChatMemberRepository;
import com.promanage.chat.ChatWebSocketSessionRegistry;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import com.promanage.task.TaskRepository;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRole;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class NotificationOutboxHandler implements OutboxEventHandler {

    private static final Set<String> SUPPORTED = Set.of(
        OutboxEventType.TASK_CREATED,
        OutboxEventType.TASK_ASSIGNED,
        OutboxEventType.TASK_STATUS_CHANGED,
        OutboxEventType.USER_ACTIVATION_EMAIL,
        OutboxEventType.TEAM_MEMBER_ADDED,
        OutboxEventType.TEAM_MEMBER_ROLE_CHANGED,
        OutboxEventType.TEAM_MEMBER_REMOVED,
        OutboxEventType.TEAM_MEMBER_TRANSFERRED,
        OutboxEventType.TEAM_LEAD_CHANGED,
        OutboxEventType.CHAT_MESSAGE_SENT
    );

    private final NotificationService notificationService;
    private final PushSender pushSender;
    private final EmployeeRepository employeeRepository;
    private final TeamMembershipRepository membershipRepository;
    private final TaskRepository taskRepository;
    private final ChatMemberRepository chatMemberRepository;
    private final ChatWebSocketSessionRegistry chatSessionRegistry;
    private final ObjectMapper objectMapper;

    public NotificationOutboxHandler(
        NotificationService notificationService,
        PushSender pushSender,
        EmployeeRepository employeeRepository,
        TeamMembershipRepository membershipRepository,
        TaskRepository taskRepository,
        ChatMemberRepository chatMemberRepository,
        ChatWebSocketSessionRegistry chatSessionRegistry,
        ObjectMapper objectMapper
    ) {
        this.notificationService = notificationService;
        this.pushSender = pushSender;
        this.employeeRepository = employeeRepository;
        this.membershipRepository = membershipRepository;
        this.taskRepository = taskRepository;
        this.chatMemberRepository = chatMemberRepository;
        this.chatSessionRegistry = chatSessionRegistry;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean supports(String eventType) {
        return SUPPORTED.contains(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        JsonNode payload;
        try {
            payload = objectMapper.readTree(event.payloadJson());
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid task outbox payload for event " + event.id(), ex);
        }

        UUID taskId = parseUuid(payload.path("taskId").asText(null));
        UUID projectId = event.projectId();
        UUID teamId = parseUuid(payload.path("teamId").asText(null));
        UUID actorUserId = parseUuid(payload.path("actorUserId").asText(null));
        UUID assigneeEmployeeId = parseUuid(payload.path("assigneeEmployeeId").asText(null));
        String title = payload.path("title").asText("Task");
        String status = payload.path("status").asText("");
        String linkRoute = taskId == null ? "/tasks" : "/tasks/" + taskId;

        UUID assigneeUserId = resolveUserId(assigneeEmployeeId);

        switch (event.eventType()) {
            case OutboxEventType.TASK_ASSIGNED -> {
                if (assigneeUserId != null && !assigneeUserId.equals(actorUserId)) {
                    createAndPush(
                        event.id(),
                        assigneeUserId,
                        projectId,
                        "TASK_ASSIGNED",
                        truncate("Task assigned: " + title),
                        "You were assigned to \"" + title + "\".",
                        linkRoute
                    );
                }
            }
            case OutboxEventType.TASK_CREATED -> {
                if (teamId != null) {
                    membershipRepository.findByTeamIdAndRoleAndStatus(teamId, TeamRole.LEAD, TeamMembershipStatus.ACTIVE)
                        .ifPresent(leadMembership -> {
                            UUID leadUserId = resolveUserId(leadMembership.getEmployeeId());
                            if (leadUserId != null
                                && !leadUserId.equals(actorUserId)
                                && !leadUserId.equals(assigneeUserId)) {
                                createAndPush(
                                    event.id(),
                                    leadUserId,
                                    projectId,
                                    "TASK_CREATED",
                                    truncate("New task: " + title),
                                    "A new task \"" + title + "\" was created.",
                                    linkRoute
                                );
                            }
                        });
                }
            }
            case OutboxEventType.TASK_STATUS_CHANGED -> {
                Set<UUID> recipients = new LinkedHashSet<>();
                if (assigneeUserId != null && !assigneeUserId.equals(actorUserId)) {
                    recipients.add(assigneeUserId);
                }
                if (taskId != null) {
                    taskRepository.findById(taskId).ifPresent(task -> {
                        if (task.getCreatedByUserId() != null && !task.getCreatedByUserId().equals(actorUserId)) {
                            recipients.add(task.getCreatedByUserId());
                        }
                    });
                }
                for (UUID userId : recipients) {
                    createAndPush(
                        event.id(),
                        userId,
                        projectId,
                        "TASK_STATUS_CHANGED",
                        truncate("Task updated: " + title),
                        "\"" + title + "\" moved to " + status + ".",
                        linkRoute
                    );
                }
            }
            case OutboxEventType.USER_ACTIVATION_EMAIL -> {
                UUID invitedUserId = parseUuid(payload.path("userId").asText(null));
                if (projectId != null && invitedUserId != null) {
                    createAndPush(
                        event.id(),
                        invitedUserId,
                        projectId,
                        "INVITATION",
                        "Welcome to ProManage",
                        "Your account invitation was sent and your project workspace is ready.",
                        "/dashboard"
                    );
                }
            }
            case OutboxEventType.TEAM_MEMBER_ADDED -> {
                UUID memberUserId = resolveUserId(parseUuid(payload.path("employeeId").asText(null)));
                String role = payload.path("role").asText("MEMBER");
                if (projectId != null && memberUserId != null) {
                    createAndPush(
                        event.id(),
                        memberUserId,
                        projectId,
                        "TEAM_MEMBERSHIP",
                        "Added to team",
                        "You were added to a team as " + role + ".",
                        teamId == null ? "/teams" : "/teams/" + teamId
                    );
                }
            }
            case OutboxEventType.TEAM_MEMBER_ROLE_CHANGED -> {
                UUID memberUserId = resolveUserId(parseUuid(payload.path("employeeId").asText(null)));
                String role = payload.path("role").asText("MEMBER");
                if (projectId != null && memberUserId != null) {
                    createAndPush(
                        event.id(),
                        memberUserId,
                        projectId,
                        "TEAM_MEMBERSHIP",
                        "Team role updated",
                        "Your team role was updated to " + role + ".",
                        teamId == null ? "/teams" : "/teams/" + teamId
                    );
                }
            }
            case OutboxEventType.TEAM_MEMBER_REMOVED -> {
                UUID memberUserId = resolveUserId(parseUuid(payload.path("employeeId").asText(null)));
                if (projectId != null && memberUserId != null) {
                    createAndPush(
                        event.id(),
                        memberUserId,
                        projectId,
                        "TEAM_MEMBERSHIP",
                        "Removed from team",
                        "You were removed from a team.",
                        "/teams"
                    );
                }
            }
            case OutboxEventType.TEAM_MEMBER_TRANSFERRED -> {
                UUID memberUserId = resolveUserId(parseUuid(payload.path("employeeId").asText(null)));
                UUID toTeamId = parseUuid(payload.path("toTeamId").asText(null));
                if (projectId != null && memberUserId != null) {
                    createAndPush(
                        event.id(),
                        memberUserId,
                        projectId,
                        "TEAM_MEMBERSHIP",
                        "Transferred to another team",
                        "You were transferred to a new team.",
                        toTeamId == null ? "/teams" : "/teams/" + toTeamId
                    );
                }
            }
            case OutboxEventType.TEAM_LEAD_CHANGED -> {
                UUID newLeadUserId = resolveUserId(parseUuid(payload.path("newLeadEmployeeId").asText(null)));
                if (projectId != null && newLeadUserId != null) {
                    createAndPush(
                        event.id(),
                        newLeadUserId,
                        projectId,
                        "LEAD_ASSIGNED",
                        "Assigned as Team Lead",
                        "You were assigned as the Team Lead.",
                        teamId == null ? "/teams" : "/teams/" + teamId
                    );
                }
            }
            case OutboxEventType.CHAT_MESSAGE_SENT -> {
                UUID roomId = parseUuid(payload.path("roomId").asText(null));
                UUID senderUserId = parseUuid(payload.path("senderUserId").asText(null));
                String roomName = payload.path("roomName").asText("Chat");
                String senderName = payload.path("senderName").asText("Teammate");
                String bodyPreview = payload.path("bodyPreview").asText("");
                if (projectId != null && roomId != null) {
                    for (ChatMemberEntity member : chatMemberRepository.findAllByRoomId(roomId)) {
                        UUID recipientId = member.getUserId();
                        if (recipientId.equals(senderUserId) || chatSessionRegistry.isUserViewingRoom(recipientId, roomId)) {
                            continue;
                        }
                        boolean changed = notificationService.upsertBatchedChatNotification(
                            event.id(),
                            recipientId,
                            projectId,
                            roomId,
                            roomName,
                            senderName,
                            bodyPreview
                        );
                        if (changed) {
                            pushSender.send(new PushNotificationPayload(
                                recipientId,
                                projectId,
                                "CHAT_MESSAGE",
                                truncate("New message in " + roomName),
                                senderName + ": " + bodyPreview,
                                "/chats/" + roomId
                            ));
                        }
                    }
                }
            }
            default -> {
                // No-op
            }
        }
    }

    private void createAndPush(
        UUID outboxEventId,
        UUID userId,
        UUID projectId,
        String kind,
        String title,
        String body,
        String linkRoute
    ) {
        boolean created = notificationService.createIdempotent(
            outboxEventId,
            userId,
            projectId,
            kind,
            title,
            body,
            linkRoute
        );
        if (created) {
            pushSender.send(new PushNotificationPayload(userId, projectId, kind, title, body, linkRoute));
        }
    }

    private UUID resolveUserId(UUID employeeId) {
        if (employeeId == null) {
            return null;
        }
        return employeeRepository.findById(employeeId)
            .map(EmployeeEntity::getUserId)
            .orElse(null);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return UUID.fromString(raw);
    }

    private static String truncate(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200);
    }
}
