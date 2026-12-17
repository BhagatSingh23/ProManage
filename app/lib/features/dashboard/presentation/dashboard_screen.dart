import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_models.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_controller.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';

class DashboardScreen extends ConsumerWidget {
  const DashboardScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final authState = ref.watch(authControllerProvider);
    final projectAsync = ref.watch(currentProjectProvider);
    final summaryAsync = ref.watch(dashboardSummaryProvider);
    final includeArchived = ref.watch(dashboardIncludeArchivedProvider);
    final user = authState.user;
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Dashboard'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () {
              ref.read(currentProjectProvider.notifier).reload();
              ref.read(dashboardSummaryProvider.notifier).reload();
            },
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: ListView(
        padding: EdgeInsets.all(
          MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
        ),
        children: [
          if (user != null)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Welcome, ${user.fullName?.isNotEmpty == true ? user.fullName : user.email}',
                      style: theme.textTheme.titleLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: 8),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      children: [
                        Chip(label: Text('Role: ${user.globalRole}')),
                        Chip(label: Text('Status: ${user.status}')),
                        Chip(label: Text(user.email)),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          const SizedBox(height: 16),
          projectAsync.when(
            loading: () => const Padding(
              padding: EdgeInsets.symmetric(vertical: 32),
              child: LoadingStateView(message: 'Loading project...'),
            ),
            error: (err, _) => ErrorStateView(
              message: err is ApiException
                  ? err.displayMessage
                  : err.toString(),
              onRetry: () => ref.read(currentProjectProvider.notifier).reload(),
            ),
            data: (project) {
              if (project == null) {
                return EmptyStateView(
                  icon: Icons.folder_open_outlined,
                  title: 'No Project Created Yet',
                  subtitle: user?.isPm == true
                      ? 'Create your workspace project to start inviting engineers and organizing teams.'
                      : 'Your Project Manager has not initialized the project yet.',
                  action: user?.isPm == true
                      ? FilledButton.icon(
                          key: const Key('dashboard_create_project_button'),
                          onPressed: () => context.go('/projects'),
                          icon: const Icon(Icons.add),
                          label: const Text('Create Project'),
                        )
                      : null,
                );
              }

              return Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Icon(
                            Icons.workspaces_outline,
                            color: theme.colorScheme.primary,
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              project.name,
                              style: theme.textTheme.titleLarge,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 8),
                      Text('Slug: ${project.slug}'),
                      if (project.description != null &&
                          project.description!.isNotEmpty) ...[
                        const SizedBox(height: 6),
                        Text(project.description!),
                      ],
                      if (project.pm != null) ...[
                        const SizedBox(height: 8),
                        Text(
                          'Project Manager: ${project.pm!.fullName ?? project.pm!.email} (${project.pm!.email})',
                          style: theme.textTheme.bodySmall,
                        ),
                      ],
                      const SizedBox(height: 12),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          OutlinedButton(
                            onPressed: () => context.go('/projects'),
                            child: const Text('Open Project Overview'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/teams'),
                            child: const Text('Teams'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/hierarchy'),
                            child: const Text('Hierarchy'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/employees'),
                            child: const Text('Employees'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              );
            },
          ),
          const SizedBox(height: 16),
          summaryAsync.when(
            loading: () => const Padding(
              padding: EdgeInsets.symmetric(vertical: 24),
              child: LoadingStateView(
                message: 'Loading leadership dashboard...',
              ),
            ),
            error: (err, _) => ErrorStateView(
              message: err is ApiException
                  ? err.displayMessage
                  : err.toString(),
              onRetry: () =>
                  ref.read(dashboardSummaryProvider.notifier).reload(),
            ),
            data: (summary) {
              if (summary == null) {
                return const SizedBox.shrink();
              }
              return _LeadershipDashboardSection(
                summary: summary,
                includeArchived: includeArchived,
                onToggleArchived: (value) => ref
                    .read(dashboardIncludeArchivedProvider.notifier)
                    .setValue(value),
              );
            },
          ),
        ],
      ),
    );
  }
}

class _LeadershipDashboardSection extends StatelessWidget {
  final DashboardSummary summary;
  final bool includeArchived;
  final ValueChanged<bool> onToggleArchived;

  const _LeadershipDashboardSection({
    required this.summary,
    required this.includeArchived,
    required this.onToggleArchived,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final completionPct = (summary.completionRate * 100).round();

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Wrap(
          alignment: WrapAlignment.spaceBetween,
          crossAxisAlignment: WrapCrossAlignment.center,
          spacing: 12,
          runSpacing: 8,
          children: [
            Wrap(
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 8,
              runSpacing: 4,
              children: [
                Text('Leadership Dashboard', style: theme.textTheme.titleLarge),
                Chip(
                  label: Text(
                    summary.isPmScope
                        ? 'Scope: Project-wide (PM)'
                        : 'Scope: Team Lead (${summary.totalTeams})',
                  ),
                ),
              ],
            ),
            FilterChip(
              label: const Text('Include Archived'),
              selected: includeArchived,
              onSelected: onToggleArchived,
            ),
          ],
        ),
        const SizedBox(height: 12),
        if (summary.totalTeams == 0)
          const EmptyStateView(
            icon: Icons.analytics_outlined,
            title: 'No Teams in Scope',
            subtitle: 'Create a team or assign team leadership to view task distribution and team workload.',
          )
        else ...[
          Wrap(
            spacing: 12,
            runSpacing: 12,
            children: [
              _MetricCard(
                label: 'Teams',
                value: '${summary.totalTeams}',
                subtitle:
                    '${summary.activeTeams} active, ${summary.archivedTeams} archived',
              ),
              _MetricCard(
                label: 'Distinct Members',
                value: '${summary.totalDistinctMembers}',
                subtitle: summary.suspendedMembers > 0
                    ? '${summary.suspendedMembers} suspended'
                    : 'All active',
              ),
              _MetricCard(
                label: 'Tasks',
                value: '${summary.totalTasks}',
                subtitle:
                    '${summary.activeTasks} open, $completionPct% complete',
              ),
              _MetricCard(
                label: 'Overdue',
                value: '${summary.overdueTasks}',
                subtitle: '${summary.upcomingTasks} due in 7d',
                highlightError: summary.overdueTasks > 0,
              ),
              _MetricCard(
                label: 'Unassigned',
                value: '${summary.unassignedTasks}',
                subtitle: 'Open without assignee',
              ),
              if (summary.dlqCount != null)
                _MetricCard(
                  label: 'DLQ Dead Events',
                  value: '${summary.dlqCount}',
                  subtitle: 'Outbox failures',
                  highlightError: summary.dlqCount! > 0,
                  onTap: () => context.go('/admin/dlq'),
                ),
            ],
          ),
          const SizedBox(height: 16),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Wrap(
                    alignment: WrapAlignment.spaceBetween,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    spacing: 8,
                    runSpacing: 4,
                    children: [
                      Text(
                        'Task Status Distribution',
                        style: theme.textTheme.titleMedium,
                      ),
                      Text('$completionPct% completed'),
                    ],
                  ),
                  const SizedBox(height: 8),
                  LinearProgressIndicator(value: summary.completionRate),
                  const SizedBox(height: 12),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: summary.taskCountsByStatus.entries
                        .map((e) => Chip(label: Text('${e.key}: ${e.value}')))
                        .toList(),
                  ),
                ],
              ),
            ),
          ),
          const SizedBox(height: 16),
          Text('Team Workload & Progress', style: theme.textTheme.titleMedium),
          const SizedBox(height: 8),
          for (final team in summary.teams)
            Card(
              margin: const EdgeInsets.only(bottom: 10),
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            team.name,
                            style: theme.textTheme.titleMedium,
                          ),
                        ),
                        Chip(label: Text(team.status)),
                      ],
                    ),
                    const SizedBox(height: 4),
                    Text(
                      'Lead: ${team.leadName ?? 'Unassigned'}'
                      '${team.leadSuspended ? ' (Suspended)' : ''}'
                      ' · Members: ${team.activeMemberCount}'
                      '${team.suspendedMemberCount > 0 ? ' (${team.suspendedMemberCount} suspended)' : ''}',
                      style: theme.textTheme.bodySmall,
                    ),
                    const SizedBox(height: 8),
                    LinearProgressIndicator(value: team.completionRate),
                    const SizedBox(height: 8),
                    Wrap(
                      spacing: 8,
                      runSpacing: 6,
                      children: [
                        Chip(label: Text('Total: ${team.totalTasks}')),
                        Chip(label: Text('Completed: ${team.completedTasks}')),
                        Chip(label: Text('Overdue: ${team.overdueTasks}')),
                        Chip(label: Text('Upcoming: ${team.upcomingTasks}')),
                        Chip(
                          label: Text('Unassigned: ${team.unassignedTasks}'),
                        ),
                      ],
                    ),
                    const SizedBox(height: 8),
                    Wrap(
                      spacing: 8,
                      children: [
                        OutlinedButton(
                          onPressed: () => context.go('/teams/${team.teamId}'),
                          child: const Text('Team Detail'),
                        ),
                        OutlinedButton(
                          onPressed: () => context.go('/tasks'),
                          child: const Text('View Tasks'),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
        ],
        const SizedBox(height: 16),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Wrap(
                  alignment: WrapAlignment.spaceBetween,
                  crossAxisAlignment: WrapCrossAlignment.center,
                  spacing: 8,
                  runSpacing: 4,
                  children: [
                    Text(
                      'Recent Notifications (${summary.unreadNotificationsCount} unread)',
                      style: theme.textTheme.titleMedium,
                    ),
                    TextButton(
                      onPressed: () => context.go('/notifications'),
                      child: const Text('View All'),
                    ),
                  ],
                ),
                if (summary.recentNotifications.isEmpty)
                  const Padding(
                    padding: EdgeInsets.symmetric(vertical: 8),
                    child: Text('No recent notifications.'),
                  )
                else
                  for (final notif in summary.recentNotifications)
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      dense: true,
                      leading: Icon(
                        notif.isUnread
                            ? Icons.mark_email_unread_outlined
                            : Icons.notifications_none,
                      ),
                      title: Text(notif.title),
                      subtitle: Text(notif.body),
                      onTap: isSafeDeepLinkRoute(notif.linkRoute)
                          ? () => context.go(notif.linkRoute!)
                          : null,
                    ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}

class _MetricCard extends StatelessWidget {
  final String label;
  final String value;
  final String subtitle;
  final bool highlightError;
  final VoidCallback? onTap;

  const _MetricCard({
    required this.label,
    required this.value,
    required this.subtitle,
    this.highlightError = false,
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final content = SizedBox(
      width: 180,
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(label, style: theme.textTheme.labelMedium),
            const SizedBox(height: 4),
            Text(
              value,
              style: theme.textTheme.headlineSmall?.copyWith(
                color: highlightError ? theme.colorScheme.error : null,
              ),
            ),
            const SizedBox(height: 2),
            Text(subtitle, style: theme.textTheme.bodySmall),
          ],
        ),
      ),
    );
    return Card(
      child: onTap != null ? InkWell(onTap: onTap, child: content) : content,
    );
  }
}
