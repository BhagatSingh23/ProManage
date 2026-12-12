package com.promanage.task;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class TaskDtos {

    private TaskDtos() {}

    public record CreateTaskRequest(
        @NotBlank(message = "Task title is required.")
        @Size(max = 200, message = "Task title must be at most 200 characters.")
        String title,
        @Size(max = 10000, message = "Task description must be at most 10000 characters.")
        String description,
        TaskPriority priority,
        UUID assigneeEmployeeId,
        @Size(max = 500, message = "GitHub PR URL must be at most 500 characters.")
        String githubPrUrl,
        @Size(max = 500, message = "GitHub Issue URL must be at most 500 characters.")
        String githubIssueUrl,
        Integer githubIssueNumber,
        Long githubRepoId,
        Instant dueDate
    ) {}

    public record UpdateTaskRequest(
        @Size(max = 200, message = "Task title must be at most 200 characters.")
        String title,
        @Size(max = 10000, message = "Task description must be at most 10000 characters.")
        String description,
        TaskStatus status,
        TaskPriority priority,
        UUID assigneeEmployeeId,
        Boolean clearAssignee,
        @Size(max = 500, message = "GitHub PR URL must be at most 500 characters.")
        String githubPrUrl,
        Boolean clearGithubPrUrl,
        @Size(max = 500, message = "GitHub Issue URL must be at most 500 characters.")
        String githubIssueUrl,
        Boolean clearGithubIssueUrl,
        Integer githubIssueNumber,
        Long githubRepoId,
        Instant dueDate,
        Boolean clearDueDate,
        Long expectedVersion
    ) {}

    public record TaskResponse(
        UUID id,
        UUID projectId,
        UUID teamId,
        String teamName,
        String title,
        String description,
        TaskStatus status,
        TaskPriority priority,
        UUID assigneeEmployeeId,
        String assigneeName,
        UUID createdByUserId,
        String githubPrUrl,
        String githubIssueUrl,
        Integer githubIssueNumber,
        Long githubRepoId,
        Instant dueDate,
        long version,
        Instant createdAt,
        Instant updatedAt
    ) {}
}
