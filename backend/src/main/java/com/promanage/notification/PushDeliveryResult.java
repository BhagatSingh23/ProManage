package com.promanage.notification;

public record PushDeliveryResult(
    boolean attempted,
    boolean delivered,
    String provider,
    String reason
) {}
