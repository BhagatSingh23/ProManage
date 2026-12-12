package com.promanage.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.promanage.config.AppProperties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PushSenderTest {

    @Test
    void noOpPushSenderDisabledReportsNotDelivered() {
        AppProperties props = new AppProperties();
        props.getNotifications().getPush().setEnabled(false);

        NoOpPushSender sender = new NoOpPushSender(props);
        assertThat(sender.isEnabled()).isFalse();

        PushDeliveryResult result = sender.send(new PushNotificationPayload(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "TASK_ASSIGNED",
            "Task assigned",
            "Body",
            "/tasks/1"
        ));

        assertThat(result.attempted()).isFalse();
        assertThat(result.delivered()).isFalse();
        assertThat(result.provider()).isEqualTo("noop");
        assertThat(result.reason()).isEqualTo("push_disabled");
    }

    @Test
    void noOpPushSenderEnabledWithoutProviderStillReportsNotDelivered() {
        AppProperties props = new AppProperties();
        props.getNotifications().getPush().setEnabled(true);

        NoOpPushSender sender = new NoOpPushSender(props);
        assertThat(sender.isEnabled()).isTrue();

        PushDeliveryResult result = sender.send(new PushNotificationPayload(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "LEAD_ASSIGNED",
            "Assigned",
            "Body",
            "/teams/1"
        ));

        assertThat(result.attempted()).isFalse();
        assertThat(result.delivered()).isFalse();
        assertThat(result.provider()).isEqualTo("noop");
        assertThat(result.reason()).isEqualTo("no_provider_configured");
    }

    @Test
    void noOpPushSenderRejectsNullPayload() {
        NoOpPushSender sender = new NoOpPushSender(new AppProperties());
        assertThatThrownBy(() -> sender.send(null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void conditionalOnMissingBeanSelectsNoOpByDefaultAndYieldsToCustomProvider() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(AppProperties.class, AppProperties::new)
            .withUserConfiguration(NotificationPushConfig.class);

        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(PushSender.class);
            assertThat(ctx.getBean(PushSender.class)).isInstanceOf(NoOpPushSender.class);
        });

        PushSender customSender = new PushSender() {
            @Override
            public PushDeliveryResult send(PushNotificationPayload payload) {
                return new PushDeliveryResult(true, true, "fcm", "sent");
            }

            @Override
            public boolean isEnabled() {
                return true;
            }
        };

        runner.withBean("customPushSender", PushSender.class, () -> customSender)
            .run(ctx -> {
                assertThat(ctx).hasSingleBean(PushSender.class);
                assertThat(ctx.getBean(PushSender.class)).isSameAs(customSender);
            });
    }
}
