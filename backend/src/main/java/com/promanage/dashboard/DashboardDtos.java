package com.promanage.dashboard;

import com.promanage.notification.NotificationDtos;
import com.promanage.team.TeamStatus;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class DashboardDtos {

    private DashboardDtos() {}

    public record DashboardSummaryResponse(
        String scope,
        UUID projectId,
        String projectName,
        int totalTeams,
        int activeTeams,
        int archivedTeams,
        int totalDistinctMembers,
        int suspendedMembers,
        long totalTasks,
        long activeTasks,
        long completedTasks,
        long overdueTasks,
        long upcomingTasks,
        long unassignedTasks,
        double completionRate,
        Map<String, Long> taskCountsByStatus,
        Long dlqCount,
        long unreadNotificationsCount,
        List<DashboardTeamSummary> teams,
        List<NotificationDtos.NotificationResponse> recentNotifications
    ) {}

    public record DashboardTeamSummary(
        UUID teamId,
        String name,
        String slug,
        TeamStatus status,
        UUID leadEmployeeId,
        String leadName,
        boolean leadSuspended,
        int activeMemberCount,
        int suspendedMemberCount,
        long totalTasks,
        long activeTasks,
        long completedTasks,
        long overdueTasks,
        long upcomingTasks,
        long unassignedTasks,
        double completionRate,
        Map<String, Long> taskCountsByStatus
    ) {}
}
