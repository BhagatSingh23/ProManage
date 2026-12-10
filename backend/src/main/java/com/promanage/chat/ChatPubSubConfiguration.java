package com.promanage.chat;

import com.promanage.config.AppProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration
public class ChatPubSubConfiguration {

    @Bean
    public RedisMessageListenerContainer chatRedisMessageListenerContainer(
        RedisConnectionFactory connectionFactory,
        ChatRedisPubSubListener listener,
        ChatRealtimePublisher publisher,
        AppProperties properties
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        long recoveryMs = Math.max(200L, properties.getChat().getWs().getPubsubRecoveryInterval().toMillis());
        container.setRecoveryInterval(recoveryMs);
        container.addMessageListener(listener, new PatternTopic(publisher.roomTopicPrefix() + "*"));
        container.addMessageListener(listener, new ChannelTopic(publisher.controlTopic()));
        return container;
    }
}
