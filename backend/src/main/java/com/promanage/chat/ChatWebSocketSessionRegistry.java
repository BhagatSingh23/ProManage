package com.promanage.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.promanage.config.AppProperties;
import com.promanage.user.GlobalRole;
import com.promanage.user.UserEntity;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

@Component
public class ChatWebSocketSessionRegistry {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketSessionRegistry.class);

    public record LiveRoomAccess(boolean member, boolean userActive, ChatRoomStatus roomStatus) {}

    public static final class WsSessionState {
        private final String sessionId;
        private final ConcurrentWebSocketSessionDecorator senderSession;
        private final WebSocketSession rawSession;
        private final Set<UUID> subscribedRooms = ConcurrentHashMap.newKeySet();
        private volatile UUID userId;
        private volatile String email;
        private volatile GlobalRole globalRole;
        private volatile String fullName;
        private volatile boolean authenticated;
        private volatile Instant lastInboundActivityAt;
        private volatile ScheduledFuture<?> authTimeoutTask;
        private volatile UUID focusedRoomId;
        private volatile boolean focusReported;

        WsSessionState(WebSocketSession rawSession, int sendTimeLimitMs, int sendBufferSizeLimit, Instant now) {
            this.sessionId = rawSession.getId();
            this.rawSession = rawSession;
            this.senderSession = new ConcurrentWebSocketSessionDecorator(
                rawSession,
                sendTimeLimitMs,
                sendBufferSizeLimit
            );
            this.lastInboundActivityAt = now;
        }

        public String getSessionId() {
            return sessionId;
        }

        public UUID getUserId() {
            return userId;
        }

        public String getEmail() {
            return email;
        }

        public GlobalRole getGlobalRole() {
            return globalRole;
        }

        public String getFullName() {
            return fullName;
        }

        public boolean isAuthenticated() {
            return authenticated;
        }

        public Instant getLastInboundActivityAt() {
            return lastInboundActivityAt;
        }

        public void touchInbound(Instant now) {
            this.lastInboundActivityAt = now;
        }

        public Set<UUID> getSubscribedRooms() {
            return subscribedRooms;
        }

        public UUID getFocusedRoomId() {
            return focusedRoomId;
        }

        public void setFocusedRoom(UUID roomId) {
            this.focusReported = true;
            this.focusedRoomId = roomId;
        }

        public boolean isViewingRoom(UUID roomId) {
            if (focusReported) {
                return roomId.equals(focusedRoomId);
            }
            return subscribedRooms.contains(roomId);
        }

        public void setAuthTimeoutTask(ScheduledFuture<?> authTimeoutTask) {
            this.authTimeoutTask = authTimeoutTask;
        }

        public void cancelAuthTimeout() {
            ScheduledFuture<?> task = this.authTimeoutTask;
            if (task != null) {
                task.cancel(false);
            }
        }
    }

    private final ConcurrentHashMap<String, WsSessionState> sessionsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<WsSessionState>> sessionsByUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<WsSessionState>> sessionsByRoom = new ConcurrentHashMap<>();

    private final JdbcTemplate jdbcTemplate;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final Clock clock;

    public ChatWebSocketSessionRegistry(
        JdbcTemplate jdbcTemplate,
        MongoTemplate mongoTemplate,
        StringRedisTemplate redisTemplate,
        ObjectMapper objectMapper,
        AppProperties properties,
        Clock clock
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
    }

    public WsSessionState registerUnauthenticated(WebSocketSession session) {
        AppProperties.Chat.Ws ws = properties.getChat().getWs();
        int sendTimeLimitMs = (int) Math.max(50L, ws.getSendTimeLimit().toMillis());
        int bufferLimit = Math.max(256, ws.getSendBufferSizeLimit());
        WsSessionState state = new WsSessionState(session, sendTimeLimitMs, bufferLimit, Instant.now(clock));
        sessionsById.put(session.getId(), state);
        return state;
    }

    public WsSessionState getState(String sessionId) {
        return sessionsById.get(sessionId);
    }

    public boolean tryAuthenticate(WsSessionState state, UserEntity user) {
        int maxSessions = Math.max(1, properties.getChat().getWs().getMaxSessionsPerUser());
        synchronized (sessionsByUser) {
            Set<WsSessionState> userSessions = sessionsByUser.computeIfAbsent(
                user.getId(),
                k -> ConcurrentHashMap.newKeySet()
            );
            userSessions.removeIf(s -> !s.rawSession.isOpen());
            if (userSessions.size() >= maxSessions) {
                return false;
            }
            state.userId = user.getId();
            state.email = user.getEmail();
            state.globalRole = user.getGlobalRole();
            state.fullName = user.getFullName();
            state.authenticated = true;
            state.touchInbound(Instant.now(clock));
            state.cancelAuthTimeout();
            userSessions.add(state);
            return true;
        }
    }

    public void unregister(String sessionId) {
        WsSessionState state = sessionsById.remove(sessionId);
        if (state == null) {
            return;
        }
        state.cancelAuthTimeout();
        UUID userId = state.getUserId();
        if (userId != null) {
            synchronized (sessionsByUser) {
                Set<WsSessionState> userSessions = sessionsByUser.get(userId);
                if (userSessions != null) {
                    userSessions.remove(state);
                    if (userSessions.isEmpty()) {
                        sessionsByUser.remove(userId);
                    }
                }
            }
        }
        for (UUID roomId : state.getSubscribedRooms()) {
            Set<WsSessionState> roomSessions = sessionsByRoom.get(roomId);
            if (roomSessions != null) {
                roomSessions.remove(state);
                if (roomSessions.isEmpty()) {
                    sessionsByRoom.remove(roomId);
                }
            }
        }
        state.getSubscribedRooms().clear();
        UUID oldFocus = state.getFocusedRoomId();
        state.setFocusedRoom(null);
        if (userId != null && oldFocus != null && !isViewingLocally(userId, oldFocus)) {
            deleteFocusKey(userId, oldFocus);
        }
    }

    public void setFocusedRoom(WsSessionState state, UUID roomId) {
        UUID userId = state.getUserId();
        UUID oldFocus = state.getFocusedRoomId();
        state.setFocusedRoom(roomId);
        if (userId == null) {
            return;
        }
        if (oldFocus != null && !oldFocus.equals(roomId) && !isViewingLocally(userId, oldFocus)) {
            deleteFocusKey(userId, oldFocus);
        }
        if (roomId != null) {
            try {
                redisTemplate.opsForValue().set(focusKey(userId, roomId), "1", Duration.ofSeconds(90));
            } catch (Exception ex) {
                log.debug("Failed to write room.focus to Redis: {}", ex.getMessage());
            }
        }
    }

    public boolean isUserViewingRoom(UUID userId, UUID roomId) {
        if (userId == null || roomId == null) {
            return false;
        }
        try {
            if (Boolean.TRUE.equals(redisTemplate.hasKey(focusKey(userId, roomId)))) {
                return true;
            }
        } catch (Exception ex) {
            log.debug("Failed to read room.focus from Redis: {}", ex.getMessage());
        }
        return isViewingLocally(userId, roomId);
    }

    private boolean isViewingLocally(UUID userId, UUID roomId) {
        Set<WsSessionState> userSessions = sessionsByUser.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return false;
        }
        for (WsSessionState state : userSessions) {
            if (state.isViewingRoom(roomId)) {
                return true;
            }
        }
        return false;
    }

    private String focusKey(UUID userId, UUID roomId) {
        return properties.getChat().getWs().getPubsubPrefix() + ":focus:" + userId + ":" + roomId;
    }

    private void deleteFocusKey(UUID userId, UUID roomId) {
        try {
            redisTemplate.delete(focusKey(userId, roomId));
        } catch (Exception ex) {
            log.debug("Failed to delete room.focus from Redis: {}", ex.getMessage());
        }
    }

    public void subscribe(WsSessionState state, UUID roomId) {
        state.getSubscribedRooms().add(roomId);
        sessionsByRoom.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(state);
    }

    public void unsubscribe(WsSessionState state, UUID roomId) {
        state.getSubscribedRooms().remove(roomId);
        Set<WsSessionState> roomSessions = sessionsByRoom.get(roomId);
        if (roomSessions != null) {
            roomSessions.remove(state);
            if (roomSessions.isEmpty()) {
                sessionsByRoom.remove(roomId);
            }
        }
    }

    public LiveRoomAccess checkLiveRoomAccess(UUID roomId, UUID userId) {
        List<LiveRoomAccess> rows = jdbcTemplate.query(
            """
            SELECT cr.status AS room_status, u.status AS user_status
            FROM chat_members cm
            JOIN chat_rooms cr ON cr.id = cm.room_id
            JOIN users u ON u.id = cm.user_id
            WHERE cm.room_id = ? AND cm.user_id = ?
            """,
            (rs, rn) -> new LiveRoomAccess(
                true,
                "ACTIVE".equals(rs.getString("user_status")),
                ChatRoomStatus.valueOf(rs.getString("room_status"))
            ),
            roomId,
            userId
        );
        return rows.isEmpty() ? new LiveRoomAccess(false, false, null) : rows.getFirst();
    }

    public void broadcastToRoom(UUID roomId, String jsonEnvelope) {
        Set<WsSessionState> subscribers = sessionsByRoom.get(roomId);
        if (subscribers == null || subscribers.isEmpty()) {
            return;
        }
        for (WsSessionState state : List.copyOf(subscribers)) {
            sendRawJson(state, jsonEnvelope);
        }
    }

    public void handleAccessRevoked(UUID userId, UUID roomId, String reason) {
        Set<WsSessionState> userSessions = sessionsByUser.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return;
        }
        for (WsSessionState state : List.copyOf(userSessions)) {
            if (state.getSubscribedRooms().contains(roomId)) {
                unsubscribe(state, roomId);
                sendEnvelope(
                    state,
                    "access.revoked",
                    null,
                    Map.of("roomId", roomId.toString(), "reason", reason == null ? "membership_removed" : reason)
                );
            }
        }
    }

    /**
     * Tells every open session of the user about a room that was just granted to them. The
     * client refetches its room list and syncs the new room; a missed event is repaired by the
     * {@code knownRooms} field of the next heartbeat.
     */
    public void handleRoomAdded(UUID userId, UUID roomId, String roomName) {
        Set<WsSessionState> userSessions = sessionsByUser.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("roomId", roomId.toString());
        if (roomName != null) {
            payload.put("roomName", roomName);
        }
        for (WsSessionState state : List.copyOf(userSessions)) {
            sendEnvelope(state, "room.added", null, payload);
        }
    }

    public void handleUserSuspended(UUID userId, String reason) {
        Set<WsSessionState> userSessions = sessionsByUser.get(userId);
        if (userSessions == null || userSessions.isEmpty()) {
            return;
        }
        for (WsSessionState state : List.copyOf(userSessions)) {
            sendEnvelope(
                state,
                "error",
                null,
                Map.of(
                    "code", "ACCOUNT_SUSPENDED",
                    "message", reason == null ? "Account is no longer active." : reason
                )
            );
            closeQuietly(state, new CloseStatus(4403, "Account inactive"));
        }
    }

    public void revalidateActiveSessions() {
        List<WsSessionState> snapshot = new ArrayList<>(sessionsById.values());
        for (WsSessionState state : snapshot) {
            if (!state.isAuthenticated() || !state.rawSession.isOpen()) {
                continue;
            }
            UUID userId = state.getUserId();
            List<String> statuses = jdbcTemplate.queryForList(
                "SELECT status FROM users WHERE id = ?",
                String.class,
                userId
            );
            if (statuses.isEmpty() || !"ACTIVE".equals(statuses.getFirst())) {
                handleUserSuspended(userId, "Account inactive during periodic revalidation.");
                continue;
            }

            Set<UUID> subscribed = new LinkedHashSet<>(state.getSubscribedRooms());
            if (subscribed.isEmpty()) {
                continue;
            }
            Set<UUID> currentRooms = new LinkedHashSet<>(
                jdbcTemplate.queryForList(
                    "SELECT room_id FROM chat_members WHERE user_id = ?",
                    UUID.class,
                    userId
                )
            );
            for (UUID roomId : subscribed) {
                if (!currentRooms.contains(roomId)) {
                    unsubscribe(state, roomId);
                    sendEnvelope(
                        state,
                        "access.revoked",
                        null,
                        Map.of("roomId", roomId.toString(), "reason", "revalidation")
                    );
                }
            }
        }
    }

    public void sendHeartbeatsAndCloseIdle() {
        Instant now = Instant.now(clock);
        Duration idleTimeout = properties.getChat().getWs().getIdleTimeout();

        List<WsSessionState> activeAuthenticated = new ArrayList<>();
        Set<String> allRoomIds = new LinkedHashSet<>();

        for (WsSessionState state : List.copyOf(sessionsById.values())) {
            if (!state.isAuthenticated() || !state.rawSession.isOpen()) {
                continue;
            }
            if (state.getLastInboundActivityAt().plus(idleTimeout).isBefore(now)) {
                sendEnvelope(
                    state,
                    "error",
                    null,
                    Map.of("code", "IDLE_TIMEOUT", "message", "WebSocket closed due to inactivity.")
                );
                closeQuietly(state, new CloseStatus(4008, "Idle timeout"));
                continue;
            }
            activeAuthenticated.add(state);
            for (UUID rid : state.getSubscribedRooms()) {
                allRoomIds.add(rid.toString());
            }
        }

        if (activeAuthenticated.isEmpty()) {
            return;
        }
        Map<String, Long> latestSeqByRoom = loadLatestSeqs(allRoomIds);
        for (WsSessionState state : activeAuthenticated) {
            Map<String, Long> sessionSeqs = new LinkedHashMap<>();
            for (UUID rid : state.getSubscribedRooms()) {
                String ridStr = rid.toString();
                sessionSeqs.put(ridStr, latestSeqByRoom.getOrDefault(ridStr, 0L));
            }
            List<String> knownRooms = knownRoomIds(state.getUserId());
            if (!sessionSeqs.isEmpty() || !knownRooms.isEmpty()) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("latestSeqByRoom", sessionSeqs);
                payload.put("knownRooms", knownRooms);
                sendEnvelope(state, "heartbeat", null, payload);
            }
        }
    }

    /** Current room ids for the user, capped so a heartbeat stays small. */
    public List<String> knownRoomIds(UUID userId) {
        if (userId == null) {
            return List.of();
        }
        return jdbcTemplate.queryForList(
            "SELECT room_id FROM chat_members WHERE user_id = ? ORDER BY joined_at ASC LIMIT 100",
            UUID.class,
            userId
        ).stream().map(UUID::toString).toList();
    }

    public Map<String, Long> loadLatestSeqs(Set<String> roomIdStrings) {
        Map<String, Long> result = new HashMap<>();
        if (roomIdStrings.isEmpty()) {
            return result;
        }
        List<Document> counters = mongoTemplate.find(
            Query.query(Criteria.where("_id").in(roomIdStrings)),
            Document.class,
            "room_counters"
        );
        for (Document doc : counters) {
            Object seqVal = doc.get("seq");
            if (seqVal instanceof Number num) {
                result.put(doc.getString("_id"), num.longValue());
            }
        }
        return result;
    }

    public int activeAuthenticatedCount() {
        return (int) sessionsById.values().stream()
            .filter(s -> s.isAuthenticated() && s.rawSession.isOpen())
            .count();
    }

    public void sendEnvelope(WsSessionState state, String type, String id, Object payload) {
        try {
            Map<String, Object> env = new LinkedHashMap<>();
            env.put("type", type);
            env.put("id", id != null ? id : UUID.randomUUID().toString());
            env.put("ts", Instant.now(clock).toString());
            env.put("payload", payload == null ? Map.of() : payload);
            sendRawJson(state, objectMapper.writeValueAsString(env));
        } catch (Exception ex) {
            log.debug("Failed to serialize WS envelope type={}", type, ex);
        }
    }

    public void sendRawJson(WsSessionState state, String json) {
        if (!state.rawSession.isOpen()) {
            unregister(state.getSessionId());
            return;
        }
        try {
            state.senderSession.sendMessage(new TextMessage(json));
        } catch (Exception ex) {
            log.debug("Closing WS session {} after send failure: {}", state.getSessionId(), ex.getMessage());
            unregister(state.getSessionId());
            closeQuietly(state, CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    public void closeQuietly(WsSessionState state, CloseStatus status) {
        unregister(state.getSessionId());
        try {
            if (state.rawSession.isOpen()) {
                state.rawSession.close(status);
            }
        } catch (IOException ignored) {
            // Ignore errors while closing broken connections
        }
    }
}
