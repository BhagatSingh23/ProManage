package com.promanage.github;

import java.time.Instant;
import java.util.List;

/**
 * Store-independent view of a supported GitHub event. Every field is already sanitized.
 */
public record NormalizedGithubEvent(
    String eventName,
    String summary,
    String repoFullName,
    String actorLogin,
    Instant occurredAt,
    String branch,
    String tag,
    boolean branchCreate,
    boolean branchDelete,
    boolean forcePush,
    Integer prNumber,
    String prTitle,
    String url,
    int commitCount,
    String conclusion,
    String workflowName,
    List<String> labels
) {}
