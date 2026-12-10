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
          final canDelete =
              authUser?.isPm == true ||
              team?.lead?.userId == authUser?.id;
          return Padding(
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
                if (canDelete) ...[
                  const SizedBox(height: 24),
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
              ],
            ),
          );
        },
      ),
    );
  }
}
