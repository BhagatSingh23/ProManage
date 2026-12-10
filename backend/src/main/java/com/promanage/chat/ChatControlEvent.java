package com.promanage.chat;

import java.util.UUID;

public record ChatControlEvent(
    String kind,
    UUID userId,
    UUID roomId,
    String reason,
    String roomName
) {
    public static final String ACCESS_REVOKED = "ACCESS_REVOKED";
    public static final String USER_SUSPENDED = "USER_SUSPENDED";
    public static final String ROOM_ADDED = "ROOM_ADDED";

    public ChatControlEvent(String kind, UUID userId, UUID roomId, String reason) {
        this(kind, userId, roomId, reason, null);
    }
}
