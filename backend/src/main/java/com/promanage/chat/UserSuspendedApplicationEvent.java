package com.promanage.chat;

import java.util.UUID;

/**
 * Spring application event published inside Postgres transactions when a user is
 * suspended or leaves, so open WebSocket sessions close immediately after commit.
 */
public record UserSuspendedApplicationEvent(UUID userId, String reason) {}
