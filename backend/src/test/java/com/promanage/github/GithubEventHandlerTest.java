package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class GithubEventHandlerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant RECEIVED = Instant.parse("2026-12-09T12:00:00Z");

    private final GithubPushHandler pushHandler = new GithubPushHandler();
    private final GithubPullRequestHandler prHandler = new GithubPullRequestHandler();
    private final GithubWorkflowRunHandler workflowHandler = new GithubWorkflowRunHandler();

    @Test
    void pushSummarizesCommitsAndBuildsTrustedUrl() throws Exception {
        NormalizedGithubEvent event = pushHandler.normalize(MAPPER.readTree("""
            {"ref":"refs/heads/main","repository":{"full_name":"acme/backend-api"},
             "sender":{"login":"bhagat"},"commits":[{"id":"a"},{"id":"b"}],
             "head_commit":{"timestamp":"2026-12-08T10:00:00Z"},
             "html_url":"https://evil.example/steal"}
            """), RECEIVED).orElseThrow();

        assertThat(event.eventName()).isEqualTo("push");
        assertThat(event.branch()).isEqualTo("main");
        assertThat(event.commitCount()).isEqualTo(2);
        assertThat(event.summary()).isEqualTo("bhagat pushed 2 commits to main in backend-api.");
        assertThat(event.url()).isEqualTo("https://github.com/acme/backend-api/tree/main");
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-12-08T10:00:00Z"));
    }

    @Test
    void pushCoversBranchCreateDeleteTagAndForcePush() throws Exception {
        NormalizedGithubEvent created = pushHandler.normalize(MAPPER.readTree("""
            {"ref":"refs/heads/feature/x","created":true,"repository":{"full_name":"acme/api"},
             "sender":{"login":"dev"},"commits":[]}
            """), RECEIVED).orElseThrow();
        assertThat(created.summary()).isEqualTo("dev created branch feature/x in api.");
        assertThat(created.branchCreate()).isTrue();

        NormalizedGithubEvent deleted = pushHandler.normalize(MAPPER.readTree("""
            {"ref":"refs/heads/old","deleted":true,"repository":{"full_name":"acme/api"},
             "sender":{"login":"dev"},"commits":[]}
            """), RECEIVED).orElseThrow();
        assertThat(deleted.summary()).isEqualTo("dev deleted branch old in api.");
        assertThat(deleted.branchDelete()).isTrue();

        NormalizedGithubEvent tag = pushHandler.normalize(MAPPER.readTree("""
            {"ref":"refs/tags/v1.0.0","repository":{"full_name":"acme/api"},
             "sender":{"login":"dev"},"commits":[]}
            """), RECEIVED).orElseThrow();
        assertThat(tag.tag()).isEqualTo("v1.0.0");
        assertThat(tag.branch()).isNull();
        assertThat(tag.summary()).isEqualTo("dev pushed tag v1.0.0 in api.");

        NormalizedGithubEvent forced = pushHandler.normalize(MAPPER.readTree("""
            {"ref":"refs/heads/main","forced":true,"repository":{"full_name":"acme/api"},
             "sender":{"login":"dev"},"commits":[{"id":"a"}]}
            """), RECEIVED).orElseThrow();
        assertThat(forced.forcePush()).isTrue();
        assertThat(forced.summary()).isEqualTo("dev pushed 1 commit to main in api. (force push)");
    }

    @Test
    void pullRequestEventsUseBaseBranchAndLabels() throws Exception {
        String opened = """
            {"action":"opened","number":12,
             "pull_request":{"number":12,"title":"Fix \\u0007login","merged":false,
                             "base":{"ref":"main"},"updated_at":"2026-12-08T09:00:00Z",
                             "labels":[{"name":"bug"},{"name":"Urgent"}]},
             "repository":{"full_name":"acme/api"},"sender":{"login":"dev"}}
            """;
        NormalizedGithubEvent event = prHandler.normalize(MAPPER.readTree(opened), RECEIVED).orElseThrow();
        assertThat(event.eventName()).isEqualTo("pull_request.opened");
        assertThat(event.branch()).isEqualTo("main");
        assertThat(event.prNumber()).isEqualTo(12);
        assertThat(event.prTitle()).isEqualTo("Fix login");
        assertThat(event.labels()).containsExactly("bug", "Urgent");
        assertThat(event.url()).isEqualTo("https://github.com/acme/api/pull/12");
        assertThat(event.summary()).isEqualTo("dev opened PR #12 \"Fix login\" in api.");

        NormalizedGithubEvent closed = prHandler.normalize(MAPPER.readTree("""
            {"action":"closed","pull_request":{"number":12,"title":"Fix login","merged":false,
             "base":{"ref":"main"},"closed_at":"2026-12-08T11:00:00Z","labels":[]},
             "repository":{"full_name":"acme/api"},"sender":{"login":"dev"}}
            """), RECEIVED).orElseThrow();
        assertThat(closed.eventName()).isEqualTo("pull_request.closed");
        assertThat(closed.summary()).isEqualTo("dev closed PR #12 \"Fix login\" without merging in api.");

        NormalizedGithubEvent merged = prHandler.normalize(MAPPER.readTree("""
            {"action":"closed","pull_request":{"number":12,"title":"Fix login","merged":true,
             "base":{"ref":"main"},"merged_at":"2026-12-08T11:30:00Z","labels":[]},
             "repository":{"full_name":"acme/api"},"sender":{"login":"dev"}}
            """), RECEIVED).orElseThrow();
        assertThat(merged.eventName()).isEqualTo("pull_request.merged");
        assertThat(merged.summary()).isEqualTo("dev merged PR #12 \"Fix login\" into main in api.");
        assertThat(merged.occurredAt()).isEqualTo(Instant.parse("2026-12-08T11:30:00Z"));
    }

    @Test
    void unsupportedActionsAndEventsReturnEmpty() throws Exception {
        assertThat(prHandler.normalize(MAPPER.readTree("""
            {"action":"labeled","pull_request":{"number":1},"repository":{"full_name":"acme/api"}}
            """), RECEIVED)).isEmpty();
        assertThat(workflowHandler.normalize(MAPPER.readTree("""
            {"action":"requested","workflow_run":{"name":"CI"}}
            """), RECEIVED)).isEmpty();
        assertThat(pushHandler.normalize(MAPPER.readTree("""
            {"repository":{"full_name":"acme/api"}}
            """), RECEIVED)).isEmpty();
    }

    @Test
    void workflowRunSummaryUsesRunIdForUrl() throws Exception {
        NormalizedGithubEvent event = workflowHandler.normalize(MAPPER.readTree("""
            {"action":"completed","workflow_run":{"id":99,"name":"CI","conclusion":"success",
             "head_branch":"main","updated_at":"2026-12-08T12:00:00Z",
             "html_url":"https://evil.example/x"},
             "repository":{"full_name":"acme/api"},"sender":{"login":"dev"}}
            """), RECEIVED).orElseThrow();

        assertThat(event.eventName()).isEqualTo("workflow_run.completed");
        assertThat(event.branch()).isEqualTo("main");
        assertThat(event.conclusion()).isEqualTo("success");
        assertThat(event.summary()).isEqualTo("Workflow \"CI\" completed with success on main in api.");
        assertThat(event.url()).isEqualTo("https://github.com/acme/api/actions/runs/99");
    }

    @Test
    void sanitizerRemovesControlCharactersAndTruncates() {
        assertThat(GithubTextSanitizer.sanitize("a\u0000b\u0007c", 100)).isEqualTo("a b c");
        assertThat(GithubTextSanitizer.sanitize("   ", 100)).isNull();
        assertThat(GithubTextSanitizer.title("x".repeat(400))).hasSize(300);
        assertThat(GithubTextSanitizer.repoUrl("not a repo", null)).isNull();
        assertThat(GithubTextSanitizer.repoUrl("acme/api", "/pull/1"))
            .isEqualTo("https://github.com/acme/api/pull/1");
    }
}
