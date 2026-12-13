package com.promanage.notification;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.error.ApiException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public NotificationService(
        NotificationRepository notificationRepository,
        JdbcTemplate jdbcTemplate,
        Clock clock
    ) {
        this.notificationRepository = notificationRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public NotificationDtos.NotificationPageResponse listNotifications(
        AuthenticatedUser actor,
        boolean unreadOnly,
        int page,
        int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));

        Page<NotificationEntity> result = notificationRepository.findForUser(
            actor.userId(),
            unreadOnly,
            PageRequest.of(safePage, safeSize)
        );
        long unreadCount = notificationRepository.countByUserIdAndReadAtIsNull(actor.userId());

        return new NotificationDtos.NotificationPageResponse(
            result.getContent().stream().map(NotificationService::toDto).toList(),
            result.getNumber(),
            result.getSize(),
            result.getTotalElements(),
            result.getTotalPages(),
            unreadCount
        );
    }

    @Transactional(readOnly = true)
    public NotificationDtos.UnreadCountResponse getUnreadCount(AuthenticatedUser actor) {
        return new NotificationDtos.UnreadCountResponse(
            notificationRepository.countByUserIdAndReadAtIsNull(actor.userId())
        );
    }

    @Transactional
    public NotificationDtos.NotificationResponse markRead(AuthenticatedUser actor, UUID notificationId) {
        NotificationEntity entity = notificationRepository.findByIdAndUserId(notificationId, actor.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "about:blank", "Not Found", "Notification not found."));
        if (entity.getReadAt() == null) {
            entity.setReadAt(clock.instant());
            entity = notificationRepository.saveAndFlush(entity);
        }
        return toDto(entity);
    }

    @Transactional
    public NotificationDtos.UnreadCountResponse markAllRead(AuthenticatedUser actor) {
        notificationRepository.markAllRead(actor.userId(), clock.instant());
        return new NotificationDtos.UnreadCountResponse(0L);
    }

    /**
     * Marks the unread chat notification of one room as read, because the user
     * has opened that room and read it to the end.
     */
    @Transactional
    public int markChatRoomRead(UUID userId, UUID roomId) {
        return notificationRepository.markKindAndLinkRead(
            userId,
            "CHAT_MESSAGE",
            "/chats/" + roomId,
            clock.instant()
        );
    }

    @Transactional
    public boolean createIdempotent(
        UUID outboxEventId,
        UUID userId,
        UUID projectId,
        String kind,
        String title,
        String body,
        String linkRoute
    ) {
        Instant now = clock.instant();
        int inserted = jdbcTemplate.update(
            """
            INSERT INTO notifications (id, user_id, project_id, kind, title, body, link_route, outbox_event_id, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (outbox_event_id, user_id) WHERE outbox_event_id IS NOT NULL DO NOTHING
            """,
            UUID.randomUUID(),
            userId,
            projectId,
            kind,
            title,
            body,
            linkRoute,
            outboxEventId,
            Timestamp.from(now)
        );
        return inserted > 0;
    }

    @Transactional
    public boolean upsertBatchedChatNotification(
        UUID outboxEventId,
        UUID userId,
        UUID projectId,
        UUID roomId,
        String roomName,
        String senderName,
        String bodyPreview
    ) {
        String linkRoute = "/chats/" + roomId;
        Integer alreadyProcessed = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notifications WHERE outbox_event_id = ? AND user_id = ?",
            Integer.class,
            outboxEventId,
            userId
        );
        if (alreadyProcessed != null && alreadyProcessed > 0) {
            return false;
        }

        Instant now = clock.instant();
        String body = senderName + ": " + bodyPreview;
        int updated = jdbcTemplate.update(
            """
            UPDATE notifications
               SET title = ?,
                   body = ?,
                   outbox_event_id = ?,
                   created_at = ?
             WHERE id = (
                 SELECT id
                   FROM notifications
                  WHERE user_id = ?
                    AND link_route = ?
                    AND kind = 'CHAT_MESSAGE'
                    AND read_at IS NULL
                  ORDER BY created_at DESC
                  LIMIT 1
             )
            """,
            truncate("New messages in " + roomName),
            body,
            outboxEventId,
            Timestamp.from(now),
            userId,
            linkRoute
        );
        if (updated > 0) {
            return true;
        }

        return createIdempotent(
            outboxEventId,
            userId,
            projectId,
            "CHAT_MESSAGE",
            truncate("New message in " + roomName),
            body,
            linkRoute
        );
    }

    private static String truncate(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200);
    }

    private static NotificationDtos.NotificationResponse toDto(NotificationEntity e) {
        return new NotificationDtos.NotificationResponse(
            e.getId(),
            e.getProjectId(),
            e.getKind(),
            e.getTitle(),
            e.getBody(),
            e.getLinkRoute(),
            e.getReadAt(),
            e.getCreatedAt()
        );
    }
}
