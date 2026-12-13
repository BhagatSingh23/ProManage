package com.promanage.team;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.web.PageResponse;
import com.promanage.team.TeamDtos.AddTeamMemberRequest;
import com.promanage.team.TeamDtos.AssignLeadRequest;
import com.promanage.team.TeamDtos.CreateTeamRequest;
import com.promanage.team.TeamDtos.ProjectHierarchyResponse;
import com.promanage.team.TeamDtos.TeamDetailResponse;
import com.promanage.team.TeamDtos.TeamMemberResponse;
import com.promanage.team.TeamDtos.TeamSummary;
import com.promanage.team.TeamDtos.TransferMemberRequest;
import com.promanage.team.TeamDtos.UpdateMemberRoleRequest;
import com.promanage.team.TeamDtos.UpdateTeamRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class TeamController {

    private final TeamCommandService teamCommandService;
    private final TeamQueryService teamQueryService;

    public TeamController(TeamCommandService teamCommandService, TeamQueryService teamQueryService) {
        this.teamCommandService = teamCommandService;
        this.teamQueryService = teamQueryService;
    }

    @GetMapping("/teams")
    public PageResponse<TeamSummary> listTeams(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(defaultValue = "false") boolean includeArchived,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size
    ) {
        return teamQueryService.listTeams(actor, includeArchived, page, size);
    }

    @GetMapping("/teams/{teamId}")
    public TeamDetailResponse getTeam(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId
    ) {
        return teamQueryService.getTeam(actor, teamId);
    }

    @PostMapping("/teams")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('PM')")
    public TeamDetailResponse createTeam(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody CreateTeamRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.createTeam(actor, req, resolveClientIp(http));
    }

    @PatchMapping("/teams/{teamId}")
    @PreAuthorize("hasRole('PM')")
    public TeamDetailResponse updateTeam(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @Valid @RequestBody UpdateTeamRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.updateTeam(actor, teamId, req, resolveClientIp(http));
    }

    @DeleteMapping("/teams/{teamId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('PM')")
    public void deleteTeam(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        HttpServletRequest http
    ) {
        teamCommandService.deleteTeam(actor, teamId, resolveClientIp(http));
    }

    @PostMapping("/teams/{teamId}/archive")
    @PreAuthorize("hasRole('PM')")
    public TeamDetailResponse archiveTeam(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        HttpServletRequest http
    ) {
        return teamCommandService.archiveTeam(actor, teamId, resolveClientIp(http));
    }

    @PostMapping("/teams/{teamId}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public TeamMemberResponse addMember(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @Valid @RequestBody AddTeamMemberRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.addMember(actor, teamId, req, resolveClientIp(http));
    }

    @PatchMapping("/teams/{teamId}/members/{employeeId}")
    public TeamMemberResponse updateMemberRole(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @PathVariable UUID employeeId,
        @Valid @RequestBody UpdateMemberRoleRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.updateMemberRole(actor, teamId, employeeId, req, resolveClientIp(http));
    }

    @DeleteMapping("/teams/{teamId}/members/{employeeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @PathVariable UUID employeeId,
        @RequestParam(required = false) UUID replacementEmployeeId,
        HttpServletRequest http
    ) {
        teamCommandService.removeMember(actor, teamId, employeeId, replacementEmployeeId, resolveClientIp(http));
    }

    @PutMapping("/teams/{teamId}/lead")
    @PreAuthorize("hasRole('PM')")
    public TeamDetailResponse assignLead(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID teamId,
        @Valid @RequestBody AssignLeadRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.assignLead(actor, teamId, req, resolveClientIp(http));
    }

    @PostMapping("/teams/transfer-member")
    @PreAuthorize("hasRole('PM')")
    public TeamDetailResponse transferMember(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody TransferMemberRequest req,
        HttpServletRequest http
    ) {
        return teamCommandService.transferMember(actor, req, resolveClientIp(http));
    }

    @GetMapping("/hierarchy")
    public ProjectHierarchyResponse getHierarchy(@AuthenticationPrincipal AuthenticatedUser actor) {
        return teamQueryService.getHierarchy(actor);
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
