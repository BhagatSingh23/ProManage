package com.promanage.user;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.user.UserAdminDtos.InviteEmployeeRequest;
import com.promanage.user.UserAdminDtos.InviteEmployeeResponse;
import com.promanage.user.UserAdminDtos.SuspendUserRequest;
import com.promanage.user.UserAdminDtos.UserStatusResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
public class UserAdminController {

    private final UserAdminService userAdminService;

    public UserAdminController(UserAdminService userAdminService) {
        this.userAdminService = userAdminService;
    }

    @PostMapping("/invite")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('PM')")
    public InviteEmployeeResponse invite(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody InviteEmployeeRequest req,
        HttpServletRequest http
    ) {
        return userAdminService.inviteEmployee(actor, req, resolveClientIp(http));
    }

    @PostMapping("/{userId}/suspend")
    @PreAuthorize("hasRole('PM')")
    public UserStatusResponse suspend(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID userId,
        @Valid @RequestBody(required = false) SuspendUserRequest req,
        HttpServletRequest http
    ) {
        return userAdminService.suspendUser(actor, userId, req, resolveClientIp(http));
    }

    @PostMapping("/{userId}/reactivate")
    @PreAuthorize("hasRole('PM')")
    public UserStatusResponse reactivate(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID userId,
        HttpServletRequest http
    ) {
        return userAdminService.reactivateUser(actor, userId, resolveClientIp(http));
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
