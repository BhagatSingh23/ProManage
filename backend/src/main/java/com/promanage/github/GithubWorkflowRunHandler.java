package com.promanage.github;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class GithubWorkflowRunHandler implements GithubEventHandler {

    @Override
    public String eventType() {
        return "workflow_run";
    }

    @Override
    public Optional<NormalizedGithubEvent> normalize(JsonNode payload, Instant receivedAt) {
        if (!"completed".equals(payload.path("action").asText(""))) {
            return Optional.empty();
        }
        JsonNode run = payload.path("workflow_run");
        String repoFullName = text(payload.path("repository"), "full_name");
        String actor = text(payload.path("sender"), "login");
        String workflowName = GithubTextSanitizer.title(text(run, "name"));
        String conclusion = GithubTextSanitizer.ref(text(run, "conclusion"));
        String branch = GithubTextSanitizer.ref(text(run, "head_branch"));
        long runId = run.path("id").asLong(0);

        String summary = "Workflow " + (workflowName == null ? "\"unknown\"" : "\"" + workflowName + "\"")
            + " completed with " + (conclusion == null ? "an unknown conclusion" : conclusion)
            + (branch == null ? "" : " on " + branch)
            + " in " + repoDisplay(repoFullName) + ".";

        Instant occurredAt = eventTime(run, receivedAt);
        String url = runId > 0
            ? GithubTextSanitizer.repoUrl(repoFullName, "/actions/runs/" + runId)
            : GithubTextSanitizer.repoUrl(repoFullName, null);

        return Optional.of(new NormalizedGithubEvent(
            GithubEventNames.WORKFLOW_RUN_COMPLETED,
            GithubTextSanitizer.summary(summary),
            repoFullName,
            actor,
            occurredAt,
            branch,
            null,
            false,
            false,
            false,
            null,
            null,
            url,
            0,
            conclusion,
            workflowName,
            List.of()
        ));
    }

    private static Instant eventTime(JsonNode run, Instant fallback) {
        for (String field : List.of("updated_at", "created_at")) {
            String raw = text(run, field);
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

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
