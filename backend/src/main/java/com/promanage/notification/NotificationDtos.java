package com.promanage.notification;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class NotificationDtos {

    private NotificationDtos() {}

    public record NotificationResponse(
        UUID id,
        UUID projectId,
        String kind,
        String title,
        String body,
        String linkRoute,
        Instant readAt,
        Instant createdAt
    ) {}

    public record NotificationPageResponse(
        List<NotificationResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        long unreadCount
    ) {}

    public record UnreadCountResponse(long unreadCount) {}
}
