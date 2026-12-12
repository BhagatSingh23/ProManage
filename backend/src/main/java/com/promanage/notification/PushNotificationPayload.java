package com.promanage.notification;

import java.util.UUID;

public record PushNotificationPayload(
    UUID userId,
    UUID projectId,
    String kind,
    String title,
    String body,
    String linkRoute
) {}
