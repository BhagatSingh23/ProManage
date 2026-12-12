package com.promanage.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.auth.AuthenticatedUser;
import com.promanage.chat.ChatDtos.ChatMessagePageResponse;
import com.promanage.chat.ChatDtos.ChatMessageResponse;
import com.promanage.chat.ChatDtos.ReadCursorResponse;
import com.promanage.chat.ChatDtos.SendMessageRequest;
import com.promanage.chat.ChatDtos.UpdateReadCursorRequest;
import com.promanage.chat.ChatService.SendMessageResult;
import com.promanage.chat.ChatWebSocketSessionRegistry.LiveRoomAccess;
import com.promanage.chat.ChatWebSocketSessionRegistry.WsSessionState;
import com.promanage.common.error.ApiException;
import com.promanage.config.AppProperties;
import com.promanage.user.UserEntity;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);
    private static final int MAX_ROOMS_PER_SYNC = 20;

    private final ChatWebSocketSessionRegistry sessionRegistry;
    private final WsTicketService ticketService;
    private final ChatService chatService;
    private final ChatRealtimePublisher realtimePublisher;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final ScheduledExecutorService authTimerPool = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ws-auth-timeout");
        t.setDaemon(true);
        return t;
    });

    public ChatWebSocketHandler(
        ChatWebSocketSessionRegistry sessionRegistry,
        WsTicketService ticketService,
        ChatService chatService,
        ChatRealtimePublisher realtimePublisher,
        ObjectMapper objectMapper,
        AppProperties properties
    ) {
        this.sessionRegistry = sessionRegistry;
        this.ticketService = ticketService;
        this.chatService = chatService;
        this.realtimePublisher = realtimePublisher;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @PreDestroy
    public void shutdown() {
        authTimerPool.shutdownNow();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        WsSessionState state = sessionRegistry.registerUnauthenticated(session);
        long authTimeoutMs = Math.max(200L, properties.getChat().getWs().getAuthTimeout().toMillis());
        state.setAuthTimeoutTask(
            authTimerPool.schedule(() -> enforceAuthTimeout(state), authTimeoutMs, TimeUnit.MILLISECONDS)
        );
    }

    private void enforceAuthTimeout(WsSessionState state) {
        if (!state.isAuthenticated()) {
            sessionRegistry.sendEnvelope(
                state,
                "error",
                null,
                Map.of("code", "AUTH_TIMEOUT", "message", "First-frame authentication timed out.")
            );
            sessionRegistry.closeQuietly(state, new CloseStatus(4401, "Authentication timeout"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessionRegistry.unregister(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WS transport error for session {}: {}", session.getId(), exception.getMessage());
        sessionRegistry.unregister(session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        WsSessionState state = sessionRegistry.getState(session.getId());
        if (state == null) {
            return;
        }

        int maxBytes = properties.getChat().getWs().getMaxFrameBytes();
        int payloadBytes = message.getPayload().getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > maxBytes) {
            sessionRegistry.sendEnvelope(
                state,
                "error",
                null,
                Map.of("code", "FRAME_TOO_LARGE", "message", "WebSocket frame exceeds max limit of " + maxBytes + " bytes.")
            );
            sessionRegistry.closeQuietly(state, CloseStatus.TOO_BIG_TO_PROCESS);
            return;
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(message.getPayload());
        } catch (Exception ex) {
            sessionRegistry.sendEnvelope(
                state,
                "error",
                null,
                Map.of("code", "INVALID_JSON", "message", "Malformed JSON envelope.")
            );
            if (!state.isAuthenticated()) {
                sessionRegistry.closeQuietly(state, new CloseStatus(4401, "Invalid auth frame"));
            }
            return;
        }

        String type = root.path("type").asText("");
        String id = root.hasNonNull("id") ? root.get("id").asText() : null;
        JsonNode payload = root.path("payload");

        if (!state.isAuthenticated()) {
            handleFirstFrameAuth(state, type, id, payload);
            return;
        }

        state.touchInbound(Instant.now());
        AuthenticatedUser actor = new AuthenticatedUser(
            state.getUserId(),
            state.getEmail(),
            state.getFullName(),
            state.getGlobalRole()
        );

        try {
            switch (type) {
                case "room.sync" -> handleRoomSync(state, actor, id, payload);
                case "room.unsubscribe" -> handleRoomUnsubscribe(state, id, payload);
                case "room.focus" -> handleRoomFocus(state, payload);
                case "message.send" -> handleMessageSend(state, actor, id, payload);
                case "typing.start" -> handleTyping(state, id, payload, true);
                case "typing.stop" -> handleTyping(state, id, payload, false);
                case "read.update" -> handleReadUpdate(state, actor, id, payload);
                case "ping" -> handlePing(state, id);
                default -> sendError(state, id, "UNSUPPORTED_TYPE", "Unsupported message type: " + type, null);
            }
        } catch (ApiException ex) {
            sendError(state, id, ex.getStatus().name(), ex.getMessage(), ex.getStatus().value());
        } catch (Exception ex) {
            log.warn("Unexpected error handling WS frame type={} session={}", type, state.getSessionId(), ex);
            sendError(state, id, "INTERNAL_ERROR", "Internal error processing WebSocket frame.", 500);
        }
    }

    private void handleFirstFrameAuth(WsSessionState state, String type, String id, JsonNode payload) {
        if (!"auth".equals(type)) {
            sendError(state, id, "UNAUTHORIZED", "First frame must be type 'auth'.", 401);
            sessionRegistry.closeQuietly(state, new CloseStatus(4401, "Authentication required"));
            return;
        }
        String ticket = payload.path("ticket").asText(null);
        Optional<UserEntity> authenticatedUser = ticketService.consumeTicket(ticket);
        if (authenticatedUser.isEmpty()) {
            sendError(state, id, "UNAUTHORIZED", "Invalid or expired WebSocket ticket.", 401);
            sessionRegistry.closeQuietly(state, new CloseStatus(4401, "Invalid or expired ticket"));
            return;
        }

        UserEntity user = authenticatedUser.get();
        if (!sessionRegistry.tryAuthenticate(state, user)) {
            sendError(state, id, "TOO_MANY_SESSIONS", "Maximum concurrent WebSocket sessions exceeded.", 429);
            sessionRegistry.closeQuietly(state, new CloseStatus(4408, "Too many concurrent sessions"));
            return;
        }

        sessionRegistry.sendEnvelope(
            state,
            "auth.ok",
            id,
            Map.of(
                "userId", user.getId().toString(),
                "fullName", user.getFullName(),
                "sessionId", state.getSessionId()
            )
        );
    }

    private void handleRoomSync(WsSessionState state, AuthenticatedUser actor, String refId, JsonNode payload) {
        if (payload.has("rooms") && payload.get("rooms").isArray()) {
            if (payload.get("rooms").size() > MAX_ROOMS_PER_SYNC) {
                sendError(
                    state,
                    refId,
                    "INVALID_PAYLOAD",
                    "At most " + MAX_ROOMS_PER_SYNC + " rooms can be synced per request.",
                    400
                );
                return;
            }
            for (JsonNode entry : payload.get("rooms")) {
                UUID roomId = parseUuidOrNull(entry.path("roomId").asText(null));
                Long afterSeq = entry.hasNonNull("afterSeq") ? entry.get("afterSeq").asLong() : null;
                syncSingleRoom(state, actor, refId, roomId, afterSeq);
            }
            return;
        }
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        Long afterSeq = payload.hasNonNull("afterSeq") ? payload.get("afterSeq").asLong() : null;
        syncSingleRoom(state, actor, refId, roomId, afterSeq);
    }

    private void syncSingleRoom(
        WsSessionState state,
        AuthenticatedUser actor,
        String refId,
        UUID roomId,
        Long afterSeq
    ) {
        if (roomId == null) {
            sendError(state, refId, "INVALID_PAYLOAD", "Valid roomId is required.", 400);
            return;
        }
        LiveRoomAccess access = sessionRegistry.checkLiveRoomAccess(roomId, actor.userId());
        if (!access.member() || !access.userActive()) {
            sessionRegistry.unsubscribe(state, roomId);
            sessionRegistry.sendEnvelope(
                state,
                "error",
                refId,
                Map.of(
                    "refId", refId == null ? "" : refId,
                    "code", "NOT_FOUND",
                    "roomId", roomId.toString(),
                    "message", "Chat room not found or access denied."
                )
            );
            return;
        }

        sessionRegistry.subscribe(state, roomId);
        int pageSize = properties.getChat().getMaxPageSize();

        if (afterSeq != null) {
            long cursor = afterSeq;
            while (true) {
                ChatMessagePageResponse page = chatService.listMessages(actor, roomId, null, cursor, pageSize);
                for (ChatMessageResponse msg : page.items()) {
                    sessionRegistry.sendEnvelope(state, "message.new", null, msg);
                    cursor = msg.seq();
                }
                if (!page.hasMore() || page.items().isEmpty()) {
                    break;
                }
            }
        }

        long latestSeq = sessionRegistry.loadLatestSeqs(Set.of(roomId.toString()))
            .getOrDefault(roomId.toString(), 0L);
        Map<String, Object> syncedPayload = new LinkedHashMap<>();
        if (refId != null) {
            syncedPayload.put("refId", refId);
        }
        syncedPayload.put("roomId", roomId.toString());
        syncedPayload.put("syncedUpToSeq", latestSeq);
        sessionRegistry.sendEnvelope(state, "room.synced", null, syncedPayload);
    }

    private void handleRoomFocus(WsSessionState state, JsonNode payload) {
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        sessionRegistry.setFocusedRoom(state, roomId);
    }

    private void handleRoomUnsubscribe(WsSessionState state, String refId, JsonNode payload) {
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        if (roomId == null) {
            sendError(state, refId, "INVALID_PAYLOAD", "Valid roomId is required.", 400);
            return;
        }
        sessionRegistry.unsubscribe(state, roomId);
        sessionRegistry.sendEnvelope(state, "ack", refId, Map.of("roomId", roomId.toString(), "status", "unsubscribed"));
    }

    private void handleMessageSend(WsSessionState state, AuthenticatedUser actor, String refId, JsonNode payload) {
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        if (roomId == null) {
            sendError(state, refId, "INVALID_PAYLOAD", "Valid roomId is required.", 400);
            return;
        }
        LiveRoomAccess access = sessionRegistry.checkLiveRoomAccess(roomId, actor.userId());
        if (!access.member() || !access.userActive()) {
            sessionRegistry.unsubscribe(state, roomId);
            sendError(state, refId, "NOT_FOUND", "Chat room not found or access denied.", 404);
            return;
        }

        String body = payload.path("body").asText("");
        UUID replyToId = parseOptionalUuid(payload.path("replyToMessageId").asText(null), "replyToMessageId");
        UUID clientMsgId = parseOptionalUuid(payload.path("clientMessageId").asText(null), "clientMessageId");

        SendMessageResult res = chatService.sendMessage(actor, roomId, new SendMessageRequest(body, replyToId, clientMsgId));
        Map<String, Object> ackPayload = new LinkedHashMap<>();
        if (refId != null) {
            ackPayload.put("refId", refId);
        }
        ackPayload.put("roomId", roomId.toString());
        ackPayload.put("messageId", res.message().messageId());
        ackPayload.put("seq", res.message().seq());
        ackPayload.put("duplicate", res.duplicate());
        sessionRegistry.sendEnvelope(state, "ack", null, ackPayload);
    }

    private void handleTyping(WsSessionState state, String refId, JsonNode payload, boolean isTyping) {
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        if (roomId == null) {
            sendError(state, refId, "INVALID_PAYLOAD", "Valid roomId is required.", 400);
            return;
        }
        LiveRoomAccess access = sessionRegistry.checkLiveRoomAccess(roomId, state.getUserId());
        if (!access.member() || !access.userActive()) {
            sessionRegistry.unsubscribe(state, roomId);
            sendError(state, refId, "NOT_FOUND", "Chat room not found or access denied.", 404);
            return;
        }
        if (access.roomStatus() == ChatRoomStatus.READ_ONLY) {
            sendError(state, refId, "CONFLICT", "Cannot type in an archived read-only chat.", 409);
            return;
        }

        realtimePublisher.publishRoomEnvelope(
            roomId,
            "typing.update",
            Map.of(
                "roomId", roomId.toString(),
                "userId", state.getUserId().toString(),
                "fullName", state.getFullName(),
                "isTyping", isTyping
            )
        );
    }

    private void handleReadUpdate(WsSessionState state, AuthenticatedUser actor, String refId, JsonNode payload) {
        UUID roomId = parseUuidOrNull(payload.path("roomId").asText(null));
        UUID lastReadMsgId = parseUuidOrNull(payload.path("lastReadMessageId").asText(null));
        if (roomId == null || lastReadMsgId == null) {
            sendError(state, refId, "INVALID_PAYLOAD", "Valid roomId and lastReadMessageId are required.", 400);
            return;
        }
        LiveRoomAccess access = sessionRegistry.checkLiveRoomAccess(roomId, actor.userId());
        if (!access.member() || !access.userActive()) {
            sessionRegistry.unsubscribe(state, roomId);
            sendError(state, refId, "NOT_FOUND", "Chat room not found or access denied.", 404);
            return;
        }

        ReadCursorResponse cursor = chatService.updateReadCursor(actor, roomId, new UpdateReadCursorRequest(lastReadMsgId));
        Map<String, Object> ackPayload = new LinkedHashMap<>();
        if (refId != null) {
            ackPayload.put("refId", refId);
        }
        ackPayload.put("roomId", roomId.toString());
        ackPayload.put("lastReadMessageId", cursor.lastReadMessageId());
        ackPayload.put("lastReadSeq", cursor.lastReadSeq());
        ackPayload.put("unreadCount", cursor.unreadCount());
        sessionRegistry.sendEnvelope(state, "ack", null, ackPayload);
    }

    private void handlePing(WsSessionState state, String refId) {
        Set<String> roomStrings = state.getSubscribedRooms().stream()
            .map(UUID::toString)
            .collect(java.util.stream.Collectors.toSet());
        Map<String, Long> seqs = sessionRegistry.loadLatestSeqs(roomStrings);
        Map<String, Object> payload = new LinkedHashMap<>();
        if (refId != null) {
            payload.put("refId", refId);
        }
        payload.put("latestSeqByRoom", seqs);
        payload.put("knownRooms", sessionRegistry.knownRoomIds(state.getUserId()));
        sessionRegistry.sendEnvelope(state, "pong", null, payload);
    }

    private void sendError(WsSessionState state, String refId, String code, String message, Integer status) {
        Map<String, Object> err = new LinkedHashMap<>();
        if (refId != null) {
            err.put("refId", refId);
        }
        err.put("code", code);
        if (status != null) {
            err.put("status", status);
        }
        err.put("message", message);
        sessionRegistry.sendEnvelope(state, "error", null, err);
    }

    private static UUID parseUuidOrNull(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static UUID parseOptionalUuid(String raw, String field) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("invalid-" + field, "Bad Request", "Invalid UUID for " + field + ".");
        }
    }
}
