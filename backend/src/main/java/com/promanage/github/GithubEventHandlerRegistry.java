package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Selects the normalizer for the {@code X-GitHub-Event} header. Unknown event types return
 * empty, which the routing step records as {@code IGNORED}.
 */
@Component
public class GithubEventHandlerRegistry {

    private final Map<String, GithubEventHandler> handlers = new HashMap<>();

    public GithubEventHandlerRegistry(List<GithubEventHandler> handlers) {
        for (GithubEventHandler handler : handlers) {
            this.handlers.put(handler.eventType(), handler);
        }
    }

    public Optional<NormalizedGithubEvent> normalize(String eventTypeHeader, JsonNode payload, Instant receivedAt) {
        GithubEventHandler handler = handlers.get(eventTypeHeader);
        if (handler == null) {
            return Optional.empty();
        }
        return handler.normalize(payload, receivedAt);
    }

    public boolean supports(String eventTypeHeader) {
        return handlers.containsKey(eventTypeHeader);
    }
}
