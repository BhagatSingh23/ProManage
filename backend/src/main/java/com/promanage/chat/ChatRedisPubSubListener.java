package com.promanage.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

@Component
public class ChatRedisPubSubListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(ChatRedisPubSubListener.class);

    private final ChatWebSocketSessionRegistry sessionRegistry;
    private final ChatRealtimePublisher publisher;
    private final ObjectMapper objectMapper;

    public ChatRedisPubSubListener(
        ChatWebSocketSessionRegistry sessionRegistry,
        ChatRealtimePublisher publisher,
        ObjectMapper objectMapper
    ) {
        this.sessionRegistry = sessionRegistry;
        this.publisher = publisher;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String body = new String(message.getBody(), StandardCharsets.UTF_8);

        if (channel.equals(publisher.controlTopic())) {
            handleControl(body);
        } else if (channel.startsWith(publisher.roomTopicPrefix())) {
            handleRoomMessage(channel.substring(publisher.roomTopicPrefix().length()), body);
        }
    }

    private void handleControl(String body) {
        try {
            ChatControlEvent event = objectMapper.readValue(body, ChatControlEvent.class);
            if (ChatControlEvent.ACCESS_REVOKED.equals(event.kind())
                && event.userId() != null
                && event.roomId() != null) {
                sessionRegistry.handleAccessRevoked(event.userId(), event.roomId(), event.reason());
            } else if (ChatControlEvent.USER_SUSPENDED.equals(event.kind()) && event.userId() != null) {
                sessionRegistry.handleUserSuspended(event.userId(), event.reason());
            } else if (ChatControlEvent.ROOM_ADDED.equals(event.kind())
                && event.userId() != null
                && event.roomId() != null) {
                sessionRegistry.handleRoomAdded(event.userId(), event.roomId(), event.roomName());
            }
        } catch (Exception ex) {
            log.warn("Failed to process WS Redis control message", ex);
        }
    }

    private void handleRoomMessage(String roomIdStr, String body) {
        try {
            UUID roomId = UUID.fromString(roomIdStr);
            JsonNode root = objectMapper.readTree(body);
            // Strip internal routing field "roomId" from top-level if desired, or keep standard envelope {type,id,ts,payload}
            var envelope = new java.util.LinkedHashMap<String, Object>();
            envelope.put("type", root.path("type").asText());
            envelope.put("id", root.path("id").asText());
            envelope.put("ts", root.path("ts").asText());
            envelope.put("payload", root.path("payload"));
            sessionRegistry.broadcastToRoom(roomId, objectMapper.writeValueAsString(envelope));
        } catch (Exception ex) {
            log.warn("Failed to process WS Redis room message for room {}", roomIdStr, ex);
        }
    }
}
