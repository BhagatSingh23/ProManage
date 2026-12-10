package com.promanage.task;

import java.util.Map;
import java.util.Set;

public enum TaskStatus {
    BACKLOG,
    TODO,
    IN_PROGRESS,
    IN_REVIEW,
    BLOCKED,
    COMPLETED;

    private static final Map<TaskStatus, Set<TaskStatus>> ALLOWED_TRANSITIONS = Map.of(
        BACKLOG, Set.of(BACKLOG, TODO, IN_PROGRESS, BLOCKED),
        TODO, Set.of(BACKLOG, TODO, IN_PROGRESS, IN_REVIEW, BLOCKED, COMPLETED),
        IN_PROGRESS, Set.of(BACKLOG, TODO, IN_PROGRESS, IN_REVIEW, BLOCKED, COMPLETED),
        IN_REVIEW, Set.of(IN_PROGRESS, IN_REVIEW, BLOCKED, COMPLETED),
        BLOCKED, Set.of(BACKLOG, TODO, IN_PROGRESS, IN_REVIEW, BLOCKED),
        COMPLETED, Set.of(IN_PROGRESS, IN_REVIEW, COMPLETED)
    );

    public boolean canTransitionTo(TaskStatus target) {
        return ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()).contains(target);
    }
}
