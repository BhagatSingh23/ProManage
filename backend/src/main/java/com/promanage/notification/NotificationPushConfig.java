package com.promanage.notification;

import com.promanage.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class NotificationPushConfig {

    @Bean
    @ConditionalOnMissingBean(PushSender.class)
    public PushSender noOpPushSender(AppProperties appProperties) {
        return new NoOpPushSender(appProperties);
    }
}
