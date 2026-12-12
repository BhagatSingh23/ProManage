package com.promanage.project;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.project.ProjectDtos.CreateProjectRequest;
import com.promanage.project.ProjectDtos.ProjectResponse;
import com.promanage.project.ProjectDtos.TransferPmRequest;
import com.promanage.project.ProjectDtos.UpdateProjectRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('PM')")
    public ProjectResponse createProject(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody CreateProjectRequest req,
        HttpServletRequest http
    ) {
        return projectService.createProject(actor, req, resolveClientIp(http));
    }

    @GetMapping("/current")
    public ProjectResponse getCurrentProject(@AuthenticationPrincipal AuthenticatedUser actor) {
        return projectService.getCurrentProject(actor);
    }

    @PatchMapping("/current")
    @PreAuthorize("hasRole('PM')")
    public ProjectResponse updateCurrentProject(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody UpdateProjectRequest req,
        HttpServletRequest http
    ) {
        return projectService.updateCurrentProject(actor, req, resolveClientIp(http));
    }

    @PostMapping("/current/transfer-pm")
    @PreAuthorize("hasRole('PM')")
    public ProjectResponse transferPm(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody TransferPmRequest req,
        HttpServletRequest http
    ) {
        return projectService.transferPm(actor, req, resolveClientIp(http));
    }

    @GetMapping("/{projectId}")
    public ProjectResponse getProject(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID projectId
    ) {
        return projectService.getProject(actor, projectId);
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
