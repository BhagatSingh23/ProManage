package com.promanage.github;

import java.util.List;
import java.util.Set;

public final class GithubEventNames {

    public static final String PUSH = "push";
    public static final String PULL_REQUEST_OPENED = "pull_request.opened";
    public static final String PULL_REQUEST_CLOSED = "pull_request.closed";
    public static final String PULL_REQUEST_MERGED = "pull_request.merged";
    public static final String WORKFLOW_RUN_COMPLETED = "workflow_run.completed";

    /** Event types that a mapping may select. Empty mapping list means every value here. */
    public static final List<String> SELECTABLE = List.of(
        PUSH,
        PULL_REQUEST_OPENED,
        PULL_REQUEST_CLOSED,
        PULL_REQUEST_MERGED,
        WORKFLOW_RUN_COMPLETED
    );

    public static final Set<String> SELECTABLE_SET = Set.copyOf(SELECTABLE);

    private GithubEventNames() {}
}
