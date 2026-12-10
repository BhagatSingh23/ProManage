package com.promanage.task;

import java.util.Map;
import java.util.Set;

public enum TaskStatus {
    TODO,
    IN_PROGRESS,
    IN_REVIEW,
    DONE;

    private static final Map<TaskStatus, Set<TaskStatus>> ALLOWED_TRANSITIONS = Map.of(
        TODO, Set.of(TODO, IN_PROGRESS, IN_REVIEW, DONE),
        IN_PROGRESS, Set.of(TODO, IN_PROGRESS, IN_REVIEW, DONE),
        IN_REVIEW, Set.of(IN_PROGRESS, IN_REVIEW, DONE),
        DONE, Set.of(IN_PROGRESS, IN_REVIEW, DONE)
    );

    public boolean canTransitionTo(TaskStatus target) {
        return ALLOWED_TRANSITIONS.getOrDefault(this, Set.of()).contains(target);
    }
}
