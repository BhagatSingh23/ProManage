import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';
import 'package:promanage_app/features/tasks/presentation/task_controller.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class TaskDetailScreen extends ConsumerWidget {
  final String taskId;

  const TaskDetailScreen({super.key, required this.taskId});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final detailAsync = ref.watch(taskDetailProvider(taskId));
    final tasksState = ref.watch(tasksControllerProvider);
    final authUser = ref.watch(authControllerProvider).user;
    final teams = ref.watch(teamsListProvider).value ?? const <TeamSummary>[];

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          icon: const Icon(Icons.arrow_back),
          onPressed: () => context.go('/tasks'),
        ),
        title: const Text('Task Details'),
      ),
      body: detailAsync.when(
        loading: () => const LoadingStateView(message: 'Loading task...'),
        error: (err, _) => ErrorStateView(
          message: err.toString(),
          onRetry: () => ref.invalidate(taskDetailProvider(taskId)),
        ),
        data: (task) {
          final team = teams.where((t) => t.id == task.teamId).firstOrNull;
          final canManage =
              authUser?.isPm == true ||
              team?.lead?.userId == authUser?.id ||
              team?.myRole == 'LEAD' ||
              team?.myRole == 'SENIOR';
          return SingleChildScrollView(
            padding: const EdgeInsets.all(20),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (tasksState.actionError != null)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 12),
                    child: MaterialBanner(
                      content: Text(tasksState.actionError!),
                      actions: [
                        TextButton(
                          onPressed: () => ref
                              .read(tasksControllerProvider.notifier)
                              .clearActionError(),
                          child: const Text('Dismiss'),
                        ),
                      ],
                    ),
                  ),
                Text(
                  task.title,
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
                const SizedBox(height: 8),
                Wrap(
                  spacing: 8,
                  children: [
                    Chip(label: Text(task.teamName)),
                    Chip(label: Text('Status: ${task.status.label}')),
                    Chip(label: Text('Priority: ${task.priority.label}')),
                    if (task.assigneeName != null)
                      Chip(label: Text('Assignee: ${task.assigneeName}')),
                    if (task.dueDate != null)
                      Chip(
                        key: const Key('task_due_date_chip'),
                        label: Text('Due: ${formatDueDate(task.dueDate)}'),
                      ),
                  ],
                ),
                if (task.description != null) ...[
                  const SizedBox(height: 16),
                  Text(task.description!),
                ],
                if (task.githubPrUrl != null) ...[
                  const SizedBox(height: 16),
                  Row(
                    children: [
                      Expanded(child: SelectableText('GitHub PR: ${task.githubPrUrl}')),
                      IconButton(
                        tooltip: 'Copy PR link',
                        icon: const Icon(Icons.copy),
                        onPressed: () {
                          Clipboard.setData(ClipboardData(text: task.githubPrUrl!));
                          ScaffoldMessenger.of(context).showSnackBar(
                            const SnackBar(content: Text('Copied PR link')),
                          );
                        },
                      ),
                    ],
                  ),
                ],
                if (task.githubIssueUrl != null) ...[
                  const SizedBox(height: 8),
                  Row(
                    children: [
                      Expanded(
                        child: SelectableText(
                          'GitHub Issue${task.githubIssueNumber != null ? ' #${task.githubIssueNumber}' : ''}: ${task.githubIssueUrl}',
                        ),
                      ),
                      IconButton(
                        tooltip: 'Copy Issue link',
                        icon: const Icon(Icons.copy),
                        onPressed: () {
                          Clipboard.setData(ClipboardData(text: task.githubIssueUrl!));
                          ScaffoldMessenger.of(context).showSnackBar(
                            const SnackBar(content: Text('Copied Issue link')),
                          );
                        },
                      ),
                    ],
                  ),
                ],
                const SizedBox(height: 20),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    for (final s in TaskStatus.values)
                      ChoiceChip(
                        label: Text(s.label),
                        selected: task.status == s,
                        onSelected: (selected) async {
                          if (selected && s != task.status) {
                            final ok = await ref
                                .read(tasksControllerProvider.notifier)
                                .updateTaskStatus(task, s);
                            if (ok) {
                              ref.invalidate(taskDetailProvider(taskId));
                            }
                          }
                        },
                      ),
                  ],
                ),
                if (canManage) ...[
                  const SizedBox(height: 24),
                  Wrap(
                    spacing: 12,
                    runSpacing: 8,
                    children: [
                      FilledButton.tonalIcon(
                        key: const Key('task_edit_btn'),
                        onPressed: () => _showEditTaskDialog(context, ref, task),
                        icon: const Icon(Icons.edit_outlined),
                        label: const Text('Edit Task'),
                      ),
                      OutlinedButton.icon(
                        onPressed: () async {
                          final ok = await ref
                              .read(tasksControllerProvider.notifier)
                              .deleteTask(task.id);
                          if (ok && context.mounted) {
                            context.go('/tasks');
                          }
                        },
                        icon: const Icon(Icons.delete_outline),
                        label: const Text('Delete Task'),
                      ),
                    ],
                  ),
                ],
              ],
            ),
          );
        },
      ),
    );
  }

  Future<void> _showEditTaskDialog(
    BuildContext context,
    WidgetRef ref,
    TaskItem task,
  ) async {
    final titleCtrl = TextEditingController(text: task.title);
    final descCtrl = TextEditingController(text: task.description ?? '');
    final prCtrl = TextEditingController(text: task.githubPrUrl ?? '');
    final issueCtrl = TextEditingController(text: task.githubIssueUrl ?? '');
    var priority = task.priority;
    var selectedAssigneeId = task.assigneeEmployeeId;
    var dueDate = task.dueDate;

    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setState) => Consumer(
          builder: (ctx, dialogRef, _) {
            final teamDetail =
                dialogRef.watch(teamDetailProvider(task.teamId)).value;
            final members = teamDetail?.members ?? const <TeamMember>[];
            final validAssignee =
                members.any((m) => m.employeeId == selectedAssigneeId)
                    ? selectedAssigneeId
                    : null;
            return AlertDialog(
              title: const Text('Edit Task'),
              content: SizedBox(
                width: 400,
                child: SingleChildScrollView(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      TextField(
                        key: const Key('edit_task_title_field'),
                        controller: titleCtrl,
                        decoration: const InputDecoration(labelText: 'Title'),
                      ),
                      const SizedBox(height: 12),
                      TextField(
                        key: const Key('edit_task_desc_field'),
                        controller: descCtrl,
                        decoration:
                            const InputDecoration(labelText: 'Description'),
                        maxLines: 2,
                      ),
                      const SizedBox(height: 12),
                      DropdownButtonFormField<TaskPriority>(
                        initialValue: priority,
                        decoration:
                            const InputDecoration(labelText: 'Priority'),
                        items: [
                          for (final p in TaskPriority.values)
                            DropdownMenuItem(value: p, child: Text(p.label)),
                        ],
                        onChanged: (v) {
                          if (v != null) setState(() => priority = v);
                        },
                      ),
                      const SizedBox(height: 12),
                      Row(
                        children: [
                          Expanded(
                            child: OutlinedButton.icon(
                              onPressed: () async {
                                final picked = await showDatePicker(
                                  context: context,
                                  initialDate: dueDate ?? DateTime.now(),
                                  firstDate: DateTime(2000),
                                  lastDate: DateTime(2100),
                                  helpText: 'Task due date',
                                );
                                if (picked != null) {
                                  setState(() => dueDate = picked);
                                }
                              },
                              icon: const Icon(Icons.event_outlined, size: 18),
                              label: Text(
                                dueDate == null
                                    ? 'No due date'
                                    : 'Due ${formatDueDate(dueDate!)}',
                              ),
                            ),
                          ),
                          if (dueDate != null)
                            IconButton(
                              tooltip: 'Clear due date',
                              icon: const Icon(Icons.clear),
                              onPressed: () => setState(() => dueDate = null),
                            ),
                        ],
                      ),
                      const SizedBox(height: 12),
                      DropdownButtonFormField<String?>(
                        initialValue: validAssignee,
                        decoration: const InputDecoration(
                            labelText: 'Assignee (optional)'),
                        items: [
                          const DropdownMenuItem<String?>(
                            value: null,
                            child: Text('Unassigned'),
                          ),
                          for (final m in members)
                            DropdownMenuItem<String?>(
                              value: m.employeeId,
                              child: Text(
                                  m.fullName.isNotEmpty ? m.fullName : m.email),
                            ),
                        ],
                        onChanged: (v) =>
                            setState(() => selectedAssigneeId = v),
                      ),
                      const SizedBox(height: 12),
                      TextField(
                        key: const Key('edit_task_pr_field'),
                        controller: prCtrl,
                        decoration: const InputDecoration(
                          labelText: 'GitHub PR URL (optional)',
                        ),
                      ),
                      const SizedBox(height: 12),
                      TextField(
                        key: const Key('edit_task_issue_field'),
                        controller: issueCtrl,
                        decoration: const InputDecoration(
                          labelText: 'GitHub Issue URL (optional)',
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
                  child: const Text('Save'),
                ),
              ],
            );
          },
        ),
      ),
    );

    if (confirmed == true && titleCtrl.text.trim().isNotEmpty) {
      final prTrim = prCtrl.text.trim();
      final issueTrim = issueCtrl.text.trim();
      await ref.read(tasksControllerProvider.notifier).updateTask(
            task,
            title: titleCtrl.text.trim(),
            description: descCtrl.text.trim(),
            priority: priority,
            assigneeEmployeeId: selectedAssigneeId,
            clearAssignee:
                selectedAssigneeId == null && task.assigneeEmployeeId != null,
            githubPrUrl: prTrim.isEmpty ? null : prTrim,
            clearGithubPrUrl: prTrim.isEmpty && task.githubPrUrl != null,
            githubIssueUrl: issueTrim.isEmpty ? null : issueTrim,
            clearGithubIssueUrl:
                issueTrim.isEmpty && task.githubIssueUrl != null,
            dueDate: dueDate,
            clearDueDate: dueDate == null && task.dueDate != null,
          );
    }
  }
}
