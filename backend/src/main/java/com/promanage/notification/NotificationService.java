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

    @Transactional
    public void createIdempotent(
        UUID outboxEventId,
        UUID userId,
        UUID projectId,
        String kind,
        String title,
        String body,
        String linkRoute
    ) {
        Instant now = clock.instant();
        jdbcTemplate.update(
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
