package com.promanage.chat;

import java.util.List;
import java.util.UUID;

/**
 * Internal Spring application event published inside Postgres reconciliation transactions
 * so Redis caches invalidate immediately after commit.
 */
public record ChatRoomReconciledEvent(
    UUID roomId,
    List<UUID> addedUserIds,
    List<UUID> removedUserIds
) {}
