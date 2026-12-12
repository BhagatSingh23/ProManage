package com.promanage.notification;

import com.promanage.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default no-op {@link PushSender} used when no external push provider (e.g. FCM/APNs)
 * is configured. Never reports external delivery as succeeded.
 */
public class NoOpPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(NoOpPushSender.class);

    private final AppProperties appProperties;

    public NoOpPushSender(AppProperties appProperties) {
        this.appProperties = appProperties;
    }

    @Override
    public PushDeliveryResult send(PushNotificationPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("PushNotificationPayload must not be null.");
        }
        String reason = isEnabled() ? "no_provider_configured" : "push_disabled";
        log.debug(
            "Skipping external push delivery (noop): userId={}, kind={}, reason={}",
            payload.userId(),
            payload.kind(),
            reason
        );
        return new PushDeliveryResult(false, false, "noop", reason);
    }

    @Override
    public boolean isEnabled() {
        return appProperties.getNotifications().getPush().isEnabled();
    }
}
