package com.promanage.dashboard;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.dashboard.DashboardDtos.DashboardSummaryResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/summary")
    public DashboardSummaryResponse summary(
        @AuthenticationPrincipal AuthenticatedUser actor,
        @RequestParam(defaultValue = "false") boolean includeArchived,
        @RequestParam(defaultValue = "10") int activityLimit
    ) {
        return dashboardService.getSummary(actor, includeArchived, activityLimit);
    }
}
