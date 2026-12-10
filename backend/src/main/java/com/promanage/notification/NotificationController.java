package com.promanage.notification;

import com.promanage.auth.AuthenticatedUser;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public NotificationDtos.NotificationPageResponse listNotifications(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(defaultValue = "false") boolean unreadOnly,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "25") int size
    ) {
        return notificationService.listNotifications(actor, unreadOnly, page, size);
    }

    @GetMapping("/unread-count")
    public NotificationDtos.UnreadCountResponse getUnreadCount(
        @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return notificationService.getUnreadCount(actor);
    }

    @PutMapping("/{notificationId}/read")
    public NotificationDtos.NotificationResponse markRead(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID notificationId
    ) {
        return notificationService.markRead(actor, notificationId);
    }

    @PutMapping("/read-all")
    public NotificationDtos.UnreadCountResponse markAllRead(
        @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return notificationService.markAllRead(actor);
    }
}
