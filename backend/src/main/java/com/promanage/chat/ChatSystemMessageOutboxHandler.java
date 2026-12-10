package com.promanage.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.common.outbox.OutboxEventHandler;
import com.promanage.common.outbox.OutboxEventRecord;
import com.promanage.common.outbox.OutboxEventType;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ChatSystemMessageOutboxHandler implements OutboxEventHandler {

    private final ObjectMapper objectMapper;
    private final ChatSystemMessageService systemMessageService;

    public ChatSystemMessageOutboxHandler(
        ObjectMapper objectMapper,
        ChatSystemMessageService systemMessageService
    ) {
        this.objectMapper = objectMapper;
        this.systemMessageService = systemMessageService;
    }

    @Override
    public boolean supports(String eventType) {
        return OutboxEventType.CHAT_SYSTEM_MESSAGE.equals(eventType);
    }

    @Override
    public void handle(OutboxEventRecord event) {
        try {
            JsonNode payload = objectMapper.readTree(event.payloadJson());
            UUID messageId = UUID.fromString(payload.path("messageId").asText());
            UUID roomId = UUID.fromString(payload.path("roomId").asText());
            String systemEventType = payload.path("systemEventType").asText("SYSTEM");
            String body = payload.path("body").asText("");
            systemMessageService.persistSystemMessageIdempotently(messageId, roomId, systemEventType, body);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to handle CHAT_SYSTEM_MESSAGE outbox event " + event.id(), ex);
        }
    }
}
