import 'package:promanage_app/features/notifications/data/notification_models.dart';

class DashboardTeamSummary {
  final String teamId;
  final String name;
  final String slug;
  final String status;
  final String? leadEmployeeId;
  final String? leadName;
  final bool leadSuspended;
  final int activeMemberCount;
  final int suspendedMemberCount;
  final int totalTasks;
  final int activeTasks;
  final int completedTasks;
  final int overdueTasks;
  final int upcomingTasks;
  final int unassignedTasks;
  final double completionRate;
  final Map<String, int> taskCountsByStatus;

  const DashboardTeamSummary({
    required this.teamId,
    required this.name,
    required this.slug,
    required this.status,
    this.leadEmployeeId,
    this.leadName,
    required this.leadSuspended,
    required this.activeMemberCount,
    required this.suspendedMemberCount,
    required this.totalTasks,
    required this.activeTasks,
    required this.completedTasks,
    required this.overdueTasks,
    required this.upcomingTasks,
    required this.unassignedTasks,
    required this.completionRate,
    required this.taskCountsByStatus,
  });

  bool get isArchived => status == 'ARCHIVED';

  factory DashboardTeamSummary.fromJson(Map<String, dynamic> json) {
    final rawCounts =
        json['taskCountsByStatus'] as Map<String, dynamic>? ?? const {};
    return DashboardTeamSummary(
      teamId: json['teamId'].toString(),
      name: json['name'].toString(),
      slug: json['slug'].toString(),
      status: json['status'].toString(),
      leadEmployeeId: json['leadEmployeeId']?.toString(),
      leadName: json['leadName']?.toString(),
      leadSuspended: json['leadSuspended'] == true,
      activeMemberCount: (json['activeMemberCount'] as num?)?.toInt() ?? 0,
      suspendedMemberCount:
          (json['suspendedMemberCount'] as num?)?.toInt() ?? 0,
      totalTasks: (json['totalTasks'] as num?)?.toInt() ?? 0,
      activeTasks: (json['activeTasks'] as num?)?.toInt() ?? 0,
      completedTasks: (json['completedTasks'] as num?)?.toInt() ?? 0,
      overdueTasks: (json['overdueTasks'] as num?)?.toInt() ?? 0,
      upcomingTasks: (json['upcomingTasks'] as num?)?.toInt() ?? 0,
      unassignedTasks: (json['unassignedTasks'] as num?)?.toInt() ?? 0,
      completionRate: (json['completionRate'] as num?)?.toDouble() ?? 0.0,
      taskCountsByStatus: rawCounts.map(
        (k, v) => MapEntry(k, (v as num?)?.toInt() ?? 0),
      ),
    );
  }
}

class DashboardSummary {
  final String scope;
  final String? projectId;
  final String? projectName;
  final int totalTeams;
  final int activeTeams;
  final int archivedTeams;
  final int totalDistinctMembers;
  final int suspendedMembers;
  final int totalTasks;
  final int activeTasks;
  final int completedTasks;
  final int overdueTasks;
  final int upcomingTasks;
  final int unassignedTasks;
  final double completionRate;
  final Map<String, int> taskCountsByStatus;
  final int? dlqCount;
  final int unreadNotificationsCount;
  final List<DashboardTeamSummary> teams;
  final List<AppNotification> recentNotifications;

  const DashboardSummary({
    required this.scope,
    this.projectId,
    this.projectName,
    required this.totalTeams,
    required this.activeTeams,
    required this.archivedTeams,
    required this.totalDistinctMembers,
    required this.suspendedMembers,
    required this.totalTasks,
    required this.activeTasks,
    required this.completedTasks,
    required this.overdueTasks,
    required this.upcomingTasks,
    required this.unassignedTasks,
    required this.completionRate,
    required this.taskCountsByStatus,
    this.dlqCount,
    required this.unreadNotificationsCount,
    required this.teams,
    required this.recentNotifications,
  });

  bool get isPmScope => scope == 'PM';

  factory DashboardSummary.fromJson(Map<String, dynamic> json) {
    final rawCounts =
        json['taskCountsByStatus'] as Map<String, dynamic>? ?? const {};
    final rawTeams = json['teams'] as List<dynamic>? ?? const [];
    final rawNotifs =
        json['recentNotifications'] as List<dynamic>? ?? const [];
    return DashboardSummary(
      scope: json['scope'].toString(),
      projectId: json['projectId']?.toString(),
      projectName: json['projectName']?.toString(),
      totalTeams: (json['totalTeams'] as num?)?.toInt() ?? 0,
      activeTeams: (json['activeTeams'] as num?)?.toInt() ?? 0,
      archivedTeams: (json['archivedTeams'] as num?)?.toInt() ?? 0,
      totalDistinctMembers:
          (json['totalDistinctMembers'] as num?)?.toInt() ?? 0,
      suspendedMembers: (json['suspendedMembers'] as num?)?.toInt() ?? 0,
      totalTasks: (json['totalTasks'] as num?)?.toInt() ?? 0,
      activeTasks: (json['activeTasks'] as num?)?.toInt() ?? 0,
      completedTasks: (json['completedTasks'] as num?)?.toInt() ?? 0,
      overdueTasks: (json['overdueTasks'] as num?)?.toInt() ?? 0,
      upcomingTasks: (json['upcomingTasks'] as num?)?.toInt() ?? 0,
      unassignedTasks: (json['unassignedTasks'] as num?)?.toInt() ?? 0,
      completionRate: (json['completionRate'] as num?)?.toDouble() ?? 0.0,
      taskCountsByStatus: rawCounts.map(
        (k, v) => MapEntry(k, (v as num?)?.toInt() ?? 0),
      ),
      dlqCount: (json['dlqCount'] as num?)?.toInt(),
      unreadNotificationsCount:
          (json['unreadNotificationsCount'] as num?)?.toInt() ?? 0,
      teams: rawTeams
          .map((e) => DashboardTeamSummary.fromJson(e as Map<String, dynamic>))
          .toList(),
      recentNotifications: rawNotifs
          .map((e) => AppNotification.fromJson(e as Map<String, dynamic>))
          .toList(),
    );
  }
}
