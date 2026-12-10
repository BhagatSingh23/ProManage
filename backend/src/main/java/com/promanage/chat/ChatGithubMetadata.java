package com.promanage.chat;

import java.time.Instant;
import java.util.UUID;

/** Structured metadata carried by a {@code GITHUB} chat message. */
public record ChatGithubMetadata(
    String repoFullName,
    String eventName,
    String branch,
    String tag,
    Integer prNumber,
    String prTitle,
    String url,
    String actorLogin,
    UUID actorEmployeeId,
    String actorName,
    Instant occurredAt,
    String deliveryId
) {}
