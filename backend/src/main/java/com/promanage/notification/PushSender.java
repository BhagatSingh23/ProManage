package com.promanage.notification;

public interface PushSender {

    PushDeliveryResult send(PushNotificationPayload payload);

    boolean isEnabled();
}
