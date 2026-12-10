package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Optional;

/**
 * Normalizes one GitHub webhook event type. New event types are added by registering a new
 * bean; the routing and chat pipeline does not change.
 */
public interface GithubEventHandler {

    /** Value of the {@code X-GitHub-Event} header this handler supports. */
    String eventType();

    /**
     * @return a normalized event, or empty when this payload action is not supported
     */
    Optional<NormalizedGithubEvent> normalize(JsonNode payload, Instant receivedAt);
}
