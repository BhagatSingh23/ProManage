package com.promanage.task;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.web.PageResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class TaskController {

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @GetMapping("/tasks")
    public PageResponse<TaskDtos.TaskResponse> listTasks(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(required = false) UUID teamId,
        @RequestParam(required = false) TaskStatus status,
        @RequestParam(required = false) TaskPriority priority,
        @RequestParam(required = false) UUID assigneeEmployeeId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "25") int size
    ) {
        return taskService.listTasks(actor, teamId, status, priority, assigneeEmployeeId, page, size);
    }

    @GetMapping("/teams/{teamId}/tasks")
    public PageResponse<TaskDtos.TaskResponse> listTeamTasks(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @RequestParam(required = false) TaskStatus status,
        @RequestParam(required = false) TaskPriority priority,
        @RequestParam(required = false) UUID assigneeEmployeeId,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "25") int size
    ) {
        return taskService.listTasks(actor, teamId, status, priority, assigneeEmployeeId, page, size);
    }

    @PostMapping("/teams/{teamId}/tasks")
    @ResponseStatus(HttpStatus.CREATED)
    public TaskDtos.TaskResponse createTask(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @Valid @RequestBody TaskDtos.CreateTaskRequest req,
        HttpServletRequest http
    ) {
        return taskService.createTask(actor, teamId, req, resolveClientIp(http));
    }

    @GetMapping("/tasks/{taskId}")
    public TaskDtos.TaskResponse getTask(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID taskId
    ) {
        return taskService.getTask(actor, taskId);
    }

    @PatchMapping("/tasks/{taskId}")
    public TaskDtos.TaskResponse updateTask(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID taskId,
        @Valid @RequestBody TaskDtos.UpdateTaskRequest req,
        HttpServletRequest http
    ) {
        return taskService.updateTask(actor, taskId, req, resolveClientIp(http));
    }

    @DeleteMapping("/tasks/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTask(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID taskId,
        HttpServletRequest http
    ) {
        taskService.deleteTask(actor, taskId, resolveClientIp(http));
    }

    private static String resolveClientIp(HttpServletRequest req) {
        String forwarded = req.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return req.getRemoteAddr();
    }
}
