package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class GithubPullRequestHandler implements GithubEventHandler {

    @Override
    public String eventType() {
        return "pull_request";
    }

    @Override
    public Optional<NormalizedGithubEvent> normalize(JsonNode payload, Instant receivedAt) {
        String action = payload.path("action").asText("");
        boolean merged = payload.path("pull_request").path("merged").asBoolean(false);
        String eventName;
        if ("opened".equals(action)) {
            eventName = GithubEventNames.PULL_REQUEST_OPENED;
        } else if ("closed".equals(action)) {
            eventName = merged ? GithubEventNames.PULL_REQUEST_MERGED : GithubEventNames.PULL_REQUEST_CLOSED;
        } else {
            return Optional.empty();
        }

        JsonNode pr = payload.path("pull_request");
        JsonNode repository = payload.path("repository");
        String repoFullName = text(repository, "full_name");
        String actor = text(payload.path("sender"), "login");
        Integer number = pr.path("number").isNumber() ? pr.path("number").asInt() : null;
        String title = GithubTextSanitizer.title(text(pr, "title"));
        String baseBranch = GithubTextSanitizer.ref(text(pr.path("base"), "ref"));
        String repoDisplay = repoDisplay(repoFullName);
        String prLabel = number == null ? "a pull request" : "PR #" + number;
        String titlePart = title == null ? "" : " \"" + title + "\"";

        String summary;
        if (eventName.equals(GithubEventNames.PULL_REQUEST_MERGED)) {
            summary = actorDisplay(actor) + " merged " + prLabel + titlePart
                + (baseBranch == null ? "" : " into " + baseBranch) + " in " + repoDisplay + ".";
        } else if (eventName.equals(GithubEventNames.PULL_REQUEST_CLOSED)) {
            summary = actorDisplay(actor) + " closed " + prLabel + titlePart
                + " without merging in " + repoDisplay + ".";
        } else {
            summary = actorDisplay(actor) + " opened " + prLabel + titlePart + " in " + repoDisplay + ".";
        }

        List<String> labels = new ArrayList<>();
        for (JsonNode label : pr.path("labels")) {
            String name = GithubTextSanitizer.ref(label.path("name").asText(null));
            if (name != null) {
                labels.add(name);
            }
        }

        Instant occurredAt = eventTime(pr, receivedAt);
        String url = number == null ? GithubTextSanitizer.repoUrl(repoFullName, null)
            : GithubTextSanitizer.repoUrl(repoFullName, "/pull/" + number);

        return Optional.of(new NormalizedGithubEvent(
            eventName,
            GithubTextSanitizer.summary(summary),
            repoFullName,
            actor,
            occurredAt,
            baseBranch,
            null,
            false,
            false,
            false,
            number,
            title,
            url,
            0,
            null,
            null,
            labels
        ));
    }

    private static Instant eventTime(JsonNode pr, Instant fallback) {
        for (String field : List.of("merged_at", "closed_at", "updated_at", "created_at")) {
            String raw = text(pr, field);
            if (raw != null) {
                try {
                    return Instant.parse(raw);
                } catch (Exception ignored) {
                    // try next
                }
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
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
