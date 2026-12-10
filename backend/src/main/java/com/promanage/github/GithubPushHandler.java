package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class GithubPushHandler implements GithubEventHandler {

    @Override
    public String eventType() {
        return "push";
    }

    @Override
    public Optional<NormalizedGithubEvent> normalize(JsonNode payload, Instant receivedAt) {
        String ref = text(payload, "ref");
        if (ref == null) {
            return Optional.empty();
        }
        String repoFullName = text(payload.path("repository"), "full_name");
        String actor = text(payload.path("sender"), "login");
        int commitCount = payload.path("commits").isArray() ? payload.path("commits").size() : 0;

        String branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : null;
        String tag = ref.startsWith("refs/tags/") ? ref.substring("refs/tags/".length()) : null;
        String branchName = GithubTextSanitizer.ref(branch);
        String tagName = GithubTextSanitizer.ref(tag);

        boolean created = payload.path("created").asBoolean(false);
        boolean deleted = payload.path("deleted").asBoolean(false);
        boolean forced = payload.path("forced").asBoolean(false);

        if (branchName == null && tagName == null) {
            return Optional.empty();
        }

        String repoDisplay = repoDisplay(repoFullName);
        String summary;
        if (branchName != null && created) {
            summary = actorDisplay(actor) + " created branch " + branchName + " in " + repoDisplay + ".";
        } else if (branchName != null && deleted) {
            summary = actorDisplay(actor) + " deleted branch " + branchName + " in " + repoDisplay + ".";
        } else if (tagName != null) {
            summary = actorDisplay(actor) + " pushed tag " + tagName + " in " + repoDisplay + ".";
        } else {
            summary = actorDisplay(actor) + " pushed " + commitCount + " commit" + (commitCount == 1 ? "" : "s")
                + " to " + branchName + " in " + repoDisplay + "."
                + (forced ? " (force push)" : "");
        }

        String url = GithubTextSanitizer.repoUrl(
            repoFullName,
            branchName != null ? "/tree/" + branchName : "/releases/tag/" + tagName
        );

        return Optional.of(new NormalizedGithubEvent(
            GithubEventNames.PUSH,
            GithubTextSanitizer.summary(summary),
            repoFullName,
            actor,
            eventTime(payload, receivedAt),
            branchName,
            tagName,
            created,
            deleted,
            forced,
            null,
            null,
            url,
            commitCount,
            null,
            null,
            List.of()
        ));
    }

    private static Instant eventTime(JsonNode payload, Instant fallback) {
        String head = text(payload.path("head_commit"), "timestamp");
        if (head != null) {
            try {
                return Instant.parse(head);
            } catch (Exception ignored) {
                // fall back below
            }
        }
        return fallback;
    }

    private static String repoDisplay(String repoFullName) {
        if (repoFullName == null) {
            return "the repository";
        }
        int slash = repoFullName.indexOf('/');
        return slash >= 0 ? repoFullName.substring(slash + 1) : repoFullName;
    }

    private static String actorDisplay(String actor) {
        return actor == null ? "Someone" : actor;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : GithubTextSanitizer.ref(value.asText());
    }
}
