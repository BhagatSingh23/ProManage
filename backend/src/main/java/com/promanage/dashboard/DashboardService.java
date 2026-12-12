package com.promanage.dashboard;

import com.promanage.auth.AuthenticatedUser;
import com.promanage.common.error.ApiException;
import com.promanage.dashboard.DashboardDtos.DashboardSummaryResponse;
import com.promanage.dashboard.DashboardDtos.DashboardTeamSummary;
import com.promanage.notification.NotificationDtos;
import com.promanage.notification.NotificationRepository;
import com.promanage.project.ProjectEntity;
import com.promanage.project.ProjectRepository;
import com.promanage.task.TaskStatus;
import com.promanage.team.TeamMembershipRepository;
import com.promanage.team.TeamMembershipStatus;
import com.promanage.team.TeamRole;
import com.promanage.team.TeamStatus;
import com.promanage.user.EmployeeEntity;
import com.promanage.user.EmployeeRepository;
import com.promanage.user.GlobalRole;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {

    private static final int MAX_TEAMS = 100;
    private static final int UPCOMING_DAYS = 7;

    private final ProjectRepository projectRepository;
    private final EmployeeRepository employeeRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final NotificationRepository notificationRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public DashboardService(
        ProjectRepository projectRepository,
        EmployeeRepository employeeRepository,
        TeamMembershipRepository teamMembershipRepository,
        NotificationRepository notificationRepository,
        JdbcTemplate jdbcTemplate,
        Clock clock
    ) {
        this.projectRepository = projectRepository;
        this.employeeRepository = employeeRepository;
        this.teamMembershipRepository = teamMembershipRepository;
        this.notificationRepository = notificationRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public DashboardSummaryResponse getSummary(
        AuthenticatedUser actor,
        boolean includeArchived,
        int activityLimit
    ) {
        int safeLimit = Math.min(25, Math.max(1, activityLimit));
        boolean isPm = actor.globalRole() == GlobalRole.PM;

        ProjectEntity project = projectRepository.findFirstByOrderByCreatedAtAsc().orElse(null);
        UUID callerEmployeeId = null;

        if (!isPm) {
            EmployeeEntity employee = employeeRepository.findByUserId(actor.userId())
                .orElseThrow(() -> new ApiException(
                    HttpStatus.FORBIDDEN,
                    "about:blank",
                    "Forbidden",
                    "Leadership dashboard is restricted to Project Managers and Team Leads."
                ));
            callerEmployeeId = employee.getId();
            boolean isAnyLead = teamMembershipRepository.existsByEmployeeIdAndRoleAndStatus(
                callerEmployeeId,
                TeamRole.LEAD,
                TeamMembershipStatus.ACTIVE
            );
            if (!isAnyLead || project == null) {
                throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "about:blank",
                    "Forbidden",
                    "Leadership dashboard is restricted to Project Managers and Team Leads."
                );
            }
        }

        long unreadCount = notificationRepository.countByUserIdAndReadAtIsNull(actor.userId());
        List<NotificationDtos.NotificationResponse> recentNotifications = notificationRepository
            .findForUser(actor.userId(), false, PageRequest.of(0, safeLimit))
            .getContent()
            .stream()
            .map(e -> new NotificationDtos.NotificationResponse(
                e.getId(),
                e.getProjectId(),
                e.getKind(),
                e.getTitle(),
                e.getBody(),
                e.getLinkRoute(),
                e.getReadAt(),
                e.getCreatedAt()
            ))
            .toList();

        Long dlqCount = isPm ? countDeadOutbox() : null;

        if (project == null) {
            return new DashboardSummaryResponse(
                "PM",
                null,
                null,
                0,
                0,
                0,
                0,
                0,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0.0,
                emptyStatusMap(),
                dlqCount,
                unreadCount,
                List.of(),
                recentNotifications
            );
        }

        List<TeamBaseRow> teamRows = loadScopedTeams(project.getId(), isPm, callerEmployeeId, includeArchived);
        if (teamRows.isEmpty()) {
            return new DashboardSummaryResponse(
                isPm ? "PM" : "TEAM_LEAD",
                project.getId(),
                project.getName(),
                0,
                0,
                0,
                0,
                0,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0.0,
                emptyStatusMap(),
                dlqCount,
                unreadCount,
                List.of(),
                recentNotifications
            );
        }

        List<UUID> teamIds = teamRows.stream().map(TeamBaseRow::teamId).toList();
        UUID[] teamIdArray = teamIds.toArray(UUID[]::new);

        Map<UUID, MemberCounts> memberCountsByTeam = loadTeamMemberCounts(teamIdArray);
        MemberCounts distinctMembers = loadDistinctMemberCounts(teamIdArray);
        Map<UUID, TaskAgg> taskAggByTeam = loadTeamTaskAggregates(teamIdArray);

        int activeTeams = 0;
        int archivedTeams = 0;
        long totalTasks = 0L;
        long completedTasks = 0L;
        long overdueTasks = 0L;
        long upcomingTasks = 0L;
        long unassignedTasks = 0L;
        Map<String, Long> overallByStatus = emptyStatusMap();
        List<DashboardTeamSummary> teamSummaries = new ArrayList<>(teamRows.size());

        for (TeamBaseRow row : teamRows) {
            if (row.status() == TeamStatus.ACTIVE) {
                activeTeams++;
            } else {
                archivedTeams++;
            }
            MemberCounts mc = memberCountsByTeam.getOrDefault(row.teamId(), new MemberCounts(0, 0));
            TaskAgg ta = taskAggByTeam.getOrDefault(row.teamId(), TaskAgg.empty());

            long teamTotal = ta.totalTasks();
            long teamCompleted = ta.completedTasks();
            long teamActive = teamTotal - teamCompleted;
            double teamCompletionRate = teamTotal == 0 ? 0.0 : (double) teamCompleted / teamTotal;

            totalTasks += teamTotal;
            completedTasks += teamCompleted;
            overdueTasks += ta.overdueTasks;
            upcomingTasks += ta.upcomingTasks;
            unassignedTasks += ta.unassignedTasks;
            for (TaskStatus status : TaskStatus.values()) {
                String key = status.name();
                overallByStatus.put(key, overallByStatus.get(key) + ta.byStatus.getOrDefault(key, 0L));
            }

            teamSummaries.add(new DashboardTeamSummary(
                row.teamId(),
                row.name(),
                row.slug(),
                row.status(),
                row.leadEmployeeId(),
                row.leadName(),
                row.leadSuspended(),
                mc.activeMembers(),
                mc.suspendedMembers(),
                teamTotal,
                teamActive,
                teamCompleted,
                ta.overdueTasks,
                ta.upcomingTasks,
                ta.unassignedTasks,
                teamCompletionRate,
                ta.byStatus
            ));
        }

        long activeTasks = totalTasks - completedTasks;
        double completionRate = totalTasks == 0 ? 0.0 : (double) completedTasks / totalTasks;

        return new DashboardSummaryResponse(
            isPm ? "PM" : "TEAM_LEAD",
            project.getId(),
            project.getName(),
            teamSummaries.size(),
            activeTeams,
            archivedTeams,
            distinctMembers.activeMembers(),
            distinctMembers.suspendedMembers(),
            totalTasks,
            activeTasks,
            completedTasks,
            overdueTasks,
            upcomingTasks,
            unassignedTasks,
            completionRate,
            overallByStatus,
            dlqCount,
            unreadCount,
            teamSummaries,
            recentNotifications
        );
    }

    private List<TeamBaseRow> loadScopedTeams(
        UUID projectId,
        boolean isPm,
        UUID callerEmployeeId,
        boolean includeArchived
    ) {
        String sql = """
            SELECT t.id,
                   t.name,
                   t.slug,
                   t.status,
                   lead_emp.id AS lead_employee_id,
                   lead_emp.full_name AS lead_name,
                   CASE
                       WHEN lead_emp.id IS NULL THEN FALSE
                       WHEN lead_emp.status = 'SUSPENDED' OR lead_usr.status = 'SUSPENDED' THEN TRUE
                       ELSE FALSE
                   END AS lead_suspended
            FROM teams t
            LEFT JOIN team_memberships lead_m
              ON lead_m.team_id = t.id
             AND lead_m.role = 'LEAD'
             AND lead_m.status = 'ACTIVE'
            LEFT JOIN employees lead_emp
              ON lead_emp.id = lead_m.employee_id
            LEFT JOIN users lead_usr
              ON lead_usr.id = lead_emp.user_id
            WHERE t.project_id = ?
              AND (? = TRUE OR t.status = 'ACTIVE')
              AND (? = TRUE OR EXISTS (
                  SELECT 1
                  FROM team_memberships caller_m
                  WHERE caller_m.team_id = t.id
                    AND caller_m.employee_id = ?
                    AND caller_m.role = 'LEAD'
                    AND caller_m.status = 'ACTIVE'
              ))
            ORDER BY t.name ASC
            LIMIT ?
            """;

        return jdbcTemplate.query(
            sql,
            (rs, rowNum) -> new TeamBaseRow(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("slug"),
                TeamStatus.valueOf(rs.getString("status")),
                rs.getObject("lead_employee_id", UUID.class),
                rs.getString("lead_name"),
                rs.getBoolean("lead_suspended")
            ),
            projectId,
            includeArchived,
            isPm,
            callerEmployeeId,
            MAX_TEAMS
        );
    }

    private Map<UUID, MemberCounts> loadTeamMemberCounts(UUID[] teamIds) {
        String sql = """
            SELECT m.team_id,
                   COUNT(DISTINCT m.employee_id) FILTER (
                       WHERE e.status <> 'SUSPENDED' AND (u.id IS NULL OR u.status <> 'SUSPENDED')
                   ) AS active_members,
                   COUNT(DISTINCT m.employee_id) FILTER (
                       WHERE e.status = 'SUSPENDED' OR u.status = 'SUSPENDED'
                   ) AS suspended_members
            FROM team_memberships m
            JOIN employees e ON e.id = m.employee_id
            LEFT JOIN users u ON u.id = e.user_id
            WHERE m.team_id = ANY(?)
              AND m.status = 'ACTIVE'
            GROUP BY m.team_id
            """;

        Map<UUID, MemberCounts> map = new HashMap<>();
        jdbcTemplate.query(
            con -> {
                var ps = con.prepareStatement(sql);
                ps.setArray(1, con.createArrayOf("uuid", teamIds));
                return ps;
            },
            rs -> {
                map.put(
                    rs.getObject("team_id", UUID.class),
                    new MemberCounts(rs.getInt("active_members"), rs.getInt("suspended_members"))
                );
            }
        );
        return map;
    }

    private MemberCounts loadDistinctMemberCounts(UUID[] teamIds) {
        String sql = """
            SELECT COUNT(DISTINCT m.employee_id) FILTER (
                       WHERE e.status <> 'SUSPENDED' AND (u.id IS NULL OR u.status <> 'SUSPENDED')
                   ) AS active_members,
                   COUNT(DISTINCT m.employee_id) FILTER (
                       WHERE e.status = 'SUSPENDED' OR u.status = 'SUSPENDED'
                   ) AS suspended_members
            FROM team_memberships m
            JOIN employees e ON e.id = m.employee_id
            LEFT JOIN users u ON u.id = e.user_id
            WHERE m.team_id = ANY(?)
              AND m.status = 'ACTIVE'
            """;

        List<MemberCounts> rows = jdbcTemplate.query(
            con -> {
                var ps = con.prepareStatement(sql);
                ps.setArray(1, con.createArrayOf("uuid", teamIds));
                return ps;
            },
            (rs, rowNum) -> new MemberCounts(rs.getInt("active_members"), rs.getInt("suspended_members"))
        );
        return rows.isEmpty() ? new MemberCounts(0, 0) : rows.getFirst();
    }

    private Map<UUID, TaskAgg> loadTeamTaskAggregates(UUID[] teamIds) {
        Instant now = clock.instant();
        Instant upcomingCutoff = now.plus(UPCOMING_DAYS, ChronoUnit.DAYS);
        Timestamp nowTs = Timestamp.from(now);
        Timestamp cutoffTs = Timestamp.from(upcomingCutoff);

        String sql = """
            SELECT t.team_id,
                   t.status,
                   COUNT(*) AS status_cnt,
                   COUNT(*) FILTER (
                       WHERE t.due_date IS NOT NULL AND t.due_date < ? AND t.status <> 'COMPLETED'
                   ) AS overdue_cnt,
                   COUNT(*) FILTER (
                       WHERE t.due_date IS NOT NULL AND t.due_date >= ? AND t.due_date <= ? AND t.status <> 'COMPLETED'
                   ) AS upcoming_cnt,
                   COUNT(*) FILTER (
                       WHERE t.assignee_employee_id IS NULL AND t.status <> 'COMPLETED'
                   ) AS unassigned_cnt
            FROM tasks t
            WHERE t.team_id = ANY(?)
            GROUP BY t.team_id, t.status
            """;

        Map<UUID, TaskAgg> map = new HashMap<>();
        jdbcTemplate.query(
            con -> {
                var ps = con.prepareStatement(sql);
                ps.setTimestamp(1, nowTs);
                ps.setTimestamp(2, nowTs);
                ps.setTimestamp(3, cutoffTs);
                ps.setArray(4, con.createArrayOf("uuid", teamIds));
                return ps;
            },
            rs -> {
                UUID teamId = rs.getObject("team_id", UUID.class);
                String status = rs.getString("status");
                long cnt = rs.getLong("status_cnt");
                long overdue = rs.getLong("overdue_cnt");
                long upcoming = rs.getLong("upcoming_cnt");
                long unassigned = rs.getLong("unassigned_cnt");

                TaskAgg agg = map.computeIfAbsent(teamId, ignored -> TaskAgg.empty());
                agg.byStatus.put(status, agg.byStatus.getOrDefault(status, 0L) + cnt);
                agg.overdueTasks += overdue;
                agg.upcomingTasks += upcoming;
                agg.unassignedTasks += unassigned;
            }
        );
        return map;
    }

    private long countDeadOutbox() {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM outbox_events WHERE status = 'DEAD'",
            Long.class
        );
        return count == null ? 0L : count;
    }

    private static Map<String, Long> emptyStatusMap() {
        Map<String, Long> map = new LinkedHashMap<>();
        for (TaskStatus status : TaskStatus.values()) {
            map.put(status.name(), 0L);
        }
        return map;
    }

    private record TeamBaseRow(
        UUID teamId,
        String name,
        String slug,
        TeamStatus status,
        UUID leadEmployeeId,
        String leadName,
        boolean leadSuspended
    ) {}

    private record MemberCounts(int activeMembers, int suspendedMembers) {}

    private static final class TaskAgg {
        final Map<String, Long> byStatus;
        long overdueTasks;
        long upcomingTasks;
        long unassignedTasks;

        private TaskAgg(Map<String, Long> byStatus) {
            this.byStatus = byStatus;
        }

        static TaskAgg empty() {
            return new TaskAgg(emptyStatusMap());
        }

        long totalTasks() {
            long sum = 0L;
            for (long v : byStatus.values()) {
                sum += v;
            }
            return sum;
        }

        long completedTasks() {
            return byStatus.getOrDefault(TaskStatus.COMPLETED.name(), 0L);
        }
    }
}
