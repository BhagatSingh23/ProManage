import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';
import 'package:promanage_app/features/tasks/presentation/task_controller.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class TasksScreen extends ConsumerWidget {
  const TasksScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final state = ref.watch(tasksControllerProvider);
    final authUser = ref.watch(authControllerProvider).user;
    final teamsAsync = ref.watch(teamsListProvider);
    final teams = teamsAsync.value ?? const <TeamSummary>[];
    final isPm = authUser?.isPm == true;
    final canCreateAny =
        isPm || teams.any((t) => t.lead?.userId == authUser?.id);
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Tasks'),
        actions: [
          SegmentedButton<bool>(
            segments: const [
              ButtonSegment(value: true, label: Text('Board'), icon: Icon(Icons.view_kanban_outlined)),
              ButtonSegment(value: false, label: Text('List'), icon: Icon(Icons.list)),
            ],
            selected: {state.isBoardView},
            onSelectionChanged: (s) =>
                ref.read(tasksControllerProvider.notifier).toggleView(s.first),
          ),
          const SizedBox(width: 8),
          if (canCreateAny && teams.isNotEmpty)
            FilledButton.icon(
              onPressed: () => _showCreateTaskDialog(context, ref, teams),
              icon: const Icon(Icons.add, size: 18),
              label: const Text('New Task'),
            ),
          const SizedBox(width: 12),
        ],
      ),
      body: Column(
        children: [
          if (state.actionError != null)
            MaterialBanner(
              backgroundColor: theme.colorScheme.errorContainer,
              content: Text(state.actionError!),
              actions: [
                TextButton(
                  onPressed: () =>
                      ref.read(tasksControllerProvider.notifier).clearActionError(),
                  child: const Text('Dismiss'),
                ),
              ],
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
            child: Wrap(
              spacing: 12,
              runSpacing: 8,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                DropdownButton<String?>(
                  value: state.selectedTeamId,
                  hint: const Text('All Teams'),
                  items: [
                    const DropdownMenuItem<String?>(
                      value: null,
                      child: Text('All Teams'),
                    ),
                    for (final team in teams)
                      DropdownMenuItem<String?>(
                        value: team.id,
                        child: Text(team.name),
                      ),
                  ],
                  onChanged: (val) =>
                      ref.read(tasksControllerProvider.notifier).setTeamFilter(val),
                ),
                DropdownButton<TaskStatus?>(
                  value: state.statusFilter,
                  hint: const Text('All Statuses'),
                  items: [
                    const DropdownMenuItem<TaskStatus?>(
                      value: null,
                      child: Text('All Statuses'),
                    ),
                    for (final s in TaskStatus.values)
                      DropdownMenuItem<TaskStatus?>(
                        value: s,
                        child: Text(s.label),
                      ),
                  ],
                  onChanged: (val) =>
                      ref.read(tasksControllerProvider.notifier).setStatusFilter(val),
                ),
              ],
            ),
          ),
          Expanded(
            child: switch ((state.isLoading && state.tasks.isEmpty, state.errorMessage)) {
              (true, _) => const LoadingStateView(message: 'Loading tasks...'),
              (false, final String err) when state.tasks.isEmpty => ErrorStateView(
                message: err,
                onRetry: () => ref.read(tasksControllerProvider.notifier).loadTasks(),
              ),
              _ when state.tasks.isEmpty => const EmptyStateView(
                icon: Icons.check_box_outlined,
                title: 'No tasks yet',
                subtitle: 'Create a task for a team to start tracking work.',
              ),
              _ => state.isBoardView
                  ? _BoardView(tasks: state.tasks)
                  : _ListView(tasks: state.tasks),
            },
          ),
        ],
      ),
    );
  }

  Future<void> _showCreateTaskDialog(
    BuildContext context,
    WidgetRef ref,
    List<TeamSummary> teams,
  ) async {
    final titleCtrl = TextEditingController();
    final descCtrl = TextEditingController();
    final prCtrl = TextEditingController();
    var selectedTeamId = teams.first.id;
    var priority = TaskPriority.medium;
    String? selectedAssigneeId;

    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setState) => Consumer(
          builder: (ctx, dialogRef, _) {
            final teamDetail = dialogRef.watch(teamDetailProvider(selectedTeamId)).value;
            final members = teamDetail?.members ?? const <TeamMember>[];
            final validAssignee = members.any((m) => m.employeeId == selectedAssigneeId)
                ? selectedAssigneeId
                : null;
            return AlertDialog(
              title: const Text('New Task'),
              content: SizedBox(
                width: 400,
                child: SingleChildScrollView(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                  children: [
                    DropdownButtonFormField<String>(
                      initialValue: selectedTeamId,
                      decoration: const InputDecoration(labelText: 'Team'),
                      items: [
                        for (final t in teams)
                          DropdownMenuItem(value: t.id, child: Text(t.name)),
                      ],
                      onChanged: (v) {
                        if (v != null) {
                          setState(() {
                            selectedTeamId = v;
                            selectedAssigneeId = null;
                          });
                        }
                      },
                    ),
                    const SizedBox(height: 12),
                    TextField(
                      controller: titleCtrl,
                      decoration: const InputDecoration(labelText: 'Title'),
                    ),
                    const SizedBox(height: 12),
                    TextField(
                      controller: descCtrl,
                      decoration: const InputDecoration(labelText: 'Description (optional)'),
                      maxLines: 2,
                    ),
                    const SizedBox(height: 12),
                    DropdownButtonFormField<TaskPriority>(
                      initialValue: priority,
                      decoration: const InputDecoration(labelText: 'Priority'),
                      items: [
                        for (final p in TaskPriority.values)
                          DropdownMenuItem(value: p, child: Text(p.label)),
                      ],
                      onChanged: (v) {
                        if (v != null) setState(() => priority = v);
                      },
                    ),
                    const SizedBox(height: 12),
                    DropdownButtonFormField<String?>(
                      key: Key(teamDetail == null ? 'assignee-loading' : 'assignee-loaded'),
                      initialValue: validAssignee,
                      decoration: const InputDecoration(labelText: 'Assignee (optional)'),
                      items: [
                        const DropdownMenuItem<String?>(
                          value: null,
                          child: Text('Unassigned'),
                        ),
                        for (final m in members)
                          DropdownMenuItem<String?>(
                            value: m.employeeId,
                            child: Text(m.fullName.isNotEmpty ? m.fullName : m.email),
                          ),
                      ],
                      onChanged: (v) => setState(() => selectedAssigneeId = v),
                    ),
                    const SizedBox(height: 12),
                    TextField(
                      controller: prCtrl,
                      decoration: const InputDecoration(
                        labelText: 'GitHub PR URL (optional)',
                        hintText: 'https://github.com/org/repo/pull/1',
                      ),
                    ),
                  ],
                  ),
                ),
              ),
              actions: [
                TextButton(
                  onPressed: () => Navigator.of(ctx).pop(false),
                  child: const Text('Cancel'),
                ),
                FilledButton(
                  onPressed: () => Navigator.of(ctx).pop(true),
                  child: const Text('Create'),
                ),
              ],
            );
          },
        ),
      ),
    );

    if (confirmed == true && titleCtrl.text.trim().isNotEmpty) {
      await ref.read(tasksControllerProvider.notifier).createTask(
            selectedTeamId,
            title: titleCtrl.text.trim(),
            description: descCtrl.text.trim().isEmpty ? null : descCtrl.text.trim(),
            priority: priority,
            assigneeEmployeeId: selectedAssigneeId,
            githubPrUrl: prCtrl.text.trim().isEmpty ? null : prCtrl.text.trim(),
          );
    }
  }
}

class _BoardView extends ConsumerWidget {
  final List<TaskItem> tasks;

  const _BoardView({required this.tasks});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    return SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      padding: const EdgeInsets.all(16),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          for (final status in TaskStatus.values)
            Container(
              width: 260,
              margin: const EdgeInsets.only(right: 12),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: theme.colorScheme.surfaceContainerLow,
                borderRadius: BorderRadius.circular(12),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    '${status.label} (${tasks.where((t) => t.status == status).length})',
                    style: theme.textTheme.titleSmall?.copyWith(
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(height: 8),
                  Expanded(
                    child: ListView(
                      children: [
                        for (final task in tasks.where((t) => t.status == status))
                          _TaskCard(task: task),
                      ],
                    ),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

class _ListView extends StatelessWidget {
  final List<TaskItem> tasks;

  const _ListView({required this.tasks});

  @override
  Widget build(BuildContext context) {
    return ListView.separated(
      padding: const EdgeInsets.all(16),
      itemCount: tasks.length,
      separatorBuilder: (_, _) => const SizedBox(height: 8),
      itemBuilder: (context, i) => _TaskCard(task: tasks[i]),
    );
  }
}

class _TaskCard extends ConsumerWidget {
  final TaskItem task;

  const _TaskCard({required this.task});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    return Card(
      margin: const EdgeInsets.only(bottom: 8),
      child: InkWell(
        onTap: () => context.go('/tasks/${task.id}'),
        borderRadius: BorderRadius.circular(12),
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                task.title,
                style: theme.textTheme.titleSmall?.copyWith(
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 4),
              Text(
                '${task.teamName} • ${task.priority.label}'
                '${task.assigneeName != null ? ' • ${task.assigneeName}' : ''}',
                style: theme.textTheme.bodySmall,
              ),
              const SizedBox(height: 8),
              DropdownButton<TaskStatus>(
                value: task.status,
                isDense: true,
                items: [
                  for (final s in TaskStatus.values)
                    DropdownMenuItem(value: s, child: Text(s.label)),
                ],
                onChanged: (next) {
                  if (next != null && next != task.status) {
                    ref
                        .read(tasksControllerProvider.notifier)
                        .updateTaskStatus(task, next);
                  }
                },
              ),
            ],
          ),
        ),
      ),
    );
  }
}
