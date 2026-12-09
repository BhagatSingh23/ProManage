package com.promanage.user;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.web.PageResponse;
import com.promanage.user.EmployeeDtos.CreateEmployeeRequest;
import com.promanage.user.EmployeeDtos.EmployeeDetailResponse;
import com.promanage.user.EmployeeDtos.EmployeeSummary;
import com.promanage.user.EmployeeDtos.LeaveEmployeeRequest;
import com.promanage.user.EmployeeDtos.UpdateEmployeeRequest;
import com.promanage.user.UserAdminDtos.InviteEmployeeResponse;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/employees")
public class EmployeeController {

    private final EmployeeService employeeService;

    public EmployeeController(EmployeeService employeeService) {
        this.employeeService = employeeService;
    }

    @GetMapping
    @PreAuthorize("hasRole('PM')")
    public PageResponse<EmployeeSummary> list(
        @RequestParam(required = false) EmployeeStatus status,
        @RequestParam(required = false) String q,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "20") int size
    ) {
        return employeeService.listEmployees(status, q, page, size);
    }

    @GetMapping("/me")
    public EmployeeDetailResponse me(@AuthenticationPrincipal AuthenticatedUser actor) {
        return employeeService.getMyEmployee(actor);
    }

    @GetMapping("/{employeeId}")
    public EmployeeDetailResponse get(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID employeeId
    ) {
        return employeeService.getEmployee(actor, employeeId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('PM')")
    public EmployeeSummary create(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @Valid @RequestBody CreateEmployeeRequest req,
        HttpServletRequest http
    ) {
        return employeeService.createUnlinkedEmployee(actor, req, resolveClientIp(http));
    }

    @PatchMapping("/{employeeId}")
    @PreAuthorize("hasRole('PM')")
    public EmployeeSummary update(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID employeeId,
        @Valid @RequestBody UpdateEmployeeRequest req,
        HttpServletRequest http
    ) {
        return employeeService.updateEmployee(actor, employeeId, req, resolveClientIp(http));
    }

    @PostMapping("/{employeeId}/invite")
    @PreAuthorize("hasRole('PM')")
    public InviteEmployeeResponse invite(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID employeeId,
        HttpServletRequest http
    ) {
        return employeeService.inviteExistingEmployee(actor, employeeId, resolveClientIp(http));
    }

    @PostMapping("/{employeeId}/leave")
    @PreAuthorize("hasRole('PM')")
    public EmployeeSummary leave(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @PathVariable UUID employeeId,
        @Valid @RequestBody(required = false) LeaveEmployeeRequest req,
        HttpServletRequest http
    ) {
        return employeeService.markEmployeeLeft(actor, employeeId, req, resolveClientIp(http));
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
