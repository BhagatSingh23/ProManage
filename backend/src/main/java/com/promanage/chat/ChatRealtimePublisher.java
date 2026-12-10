package com.promanage.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes real-time chat room events and membership/session control events over Redis Pub/Sub.
 */
@Service
public class ChatRealtimePublisher {

    private static final Logger log = LoggerFactory.getLogger(ChatRealtimePublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final Clock clock;

    public ChatRealtimePublisher(
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        AppProperties properties,
        Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    public String roomTopicPrefix() {
        return properties.getChat().getWs().getPubsubPrefix() + ":room:";
    }

    public String roomTopic(UUID roomId) {
        return roomTopicPrefix() + roomId;
    }

    public String controlTopic() {
        return properties.getChat().getWs().getPubsubPrefix() + ":control";
    }

    public void publishRoomEnvelope(UUID roomId, String type, Object payload) {
        try {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("type", type);
            msg.put("id", UUID.randomUUID().toString());
            msg.put("ts", Instant.now(clock).toString());
            msg.put("roomId", roomId.toString());
            msg.put("payload", payload);
            redisTemplate.convertAndSend(roomTopic(roomId), objectMapper.writeValueAsString(msg));
        } catch (Exception ex) {
            log.warn("Failed to publish {} event to Redis pub/sub for room {}", type, roomId, ex);
        }
    }

    public void publishControlEvent(ChatControlEvent event) {
        try {
            redisTemplate.convertAndSend(controlTopic(), objectMapper.writeValueAsString(event));
        } catch (Exception ex) {
            log.warn("Failed to publish control event {} for user {}", event.kind(), event.userId(), ex);
        }
    }
}
