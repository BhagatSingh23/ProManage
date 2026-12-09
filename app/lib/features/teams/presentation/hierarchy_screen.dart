import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/employees/presentation/employee_controller.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class HierarchyScreen extends ConsumerStatefulWidget {
  const HierarchyScreen({super.key});

  @override
  ConsumerState<HierarchyScreen> createState() => _HierarchyScreenState();
}

class _HierarchyScreenState extends ConsumerState<HierarchyScreen> {
  Future<void> _openTransferPmDialog(String? currentPmUserId) async {
    List<EmployeeSummary> employees = const [];
    try {
      employees = await ref.read(employeeDirectoryProvider.future);
    } catch (_) {
      employees = const [];
    }
    final candidates = employees
        .where((e) => e.userId != currentPmUserId && e.status != 'LEFT')
        .toList();
    String? selectedEmployeeId =
        candidates.isNotEmpty ? candidates.first.id : null;
    final manualCtrl = TextEditingController();
    var submitting = false;
    String? dialogError;

    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Transfer Project Manager'),
          content: SizedBox(
            width: 440,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (dialogError != null)
                  InlineErrorBanner(message: dialogError!),
                const Text(
                  'Transferring PM demotes you to EMPLOYEE and removes your PM team memberships. Target must have an ACTIVE user account and must not be an active team lead.',
                ),
                const SizedBox(height: 12),
                if (candidates.isNotEmpty)
                  DropdownButtonFormField<String>(
                    key: const Key('transfer_pm_target_dropdown'),
                    isExpanded: true,
                    initialValue: selectedEmployeeId,
                    decoration: const InputDecoration(
                      labelText: 'New Project Manager',
                    ),
                    items: candidates
                        .map(
                          (e) => DropdownMenuItem(
                            value: e.id,
                            child: Text(
                              '${e.fullName} (${e.status}) · ${e.email}',
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                        )
                        .toList(),
                    onChanged: (v) =>
                        setDialogState(() => selectedEmployeeId = v),
                  )
                else
                  TextFormField(
                    key: const Key('transfer_pm_target_id_field'),
                    controller: manualCtrl,
                    decoration: const InputDecoration(
                      labelText: 'Target Employee ID',
                    ),
                  ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: submitting ? null : () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('transfer_pm_submit_button'),
              onPressed: submitting
                  ? null
                  : () async {
                      final targetId = candidates.isNotEmpty
                          ? selectedEmployeeId
                          : manualCtrl.text.trim();
                      if (targetId == null || targetId.isEmpty) return;
                      setDialogState(() {
                        submitting = true;
                        dialogError = null;
                      });
                      try {
                        await ref
                            .read(currentProjectProvider.notifier)
                            .transferPm(targetId);
                        ref.invalidate(hierarchyProvider);
                        ref.invalidate(teamsListProvider);
                        if (ctx.mounted) Navigator.of(ctx).pop();
                      } on ApiException catch (e) {
                        setDialogState(() {
                          submitting = false;
                          dialogError = e.displayMessage;
                        });
                      } catch (_) {
                        setDialogState(() {
                          submitting = false;
                          dialogError = 'PM transfer failed.';
                        });
                      }
                    },
              child: const Text('Confirm Transfer'),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final user = ref.watch(authControllerProvider).user;
    final isPm = user?.isPm == true;
    final hierarchyAsync = ref.watch(hierarchyProvider);
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'Back to Teams',
          icon: const Icon(Icons.arrow_back),
          onPressed: () => context.go('/teams'),
        ),
        title: const Text('Organization Hierarchy'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () => ref.invalidate(hierarchyProvider),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: hierarchyAsync.when(
        loading: () =>
            const LoadingStateView(message: 'Loading organization hierarchy...'),
        error: (err, _) => ErrorStateView(
          message: err is ApiException ? err.displayMessage : err.toString(),
          onRetry: () => ref.invalidate(hierarchyProvider),
        ),
        data: (hierarchy) {
          if (hierarchy == null) {
            return const EmptyStateView(
              icon: Icons.account_tree_outlined,
              title: 'No Project Found',
              subtitle: 'Initialize a project to view its team hierarchy.',
            );
          }

          return ListView(
            padding: const EdgeInsets.all(24),
            children: [
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(
                            Icons.workspaces_outlined,
                            color: theme.colorScheme.primary,
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Text(
                              '${hierarchy.projectName} (${hierarchy.projectSlug})',
                              style: theme.textTheme.headlineSmall,
                            ),
                          ),
                          if (isPm)
                            FilledButton.tonalIcon(
                              key: const Key('hierarchy_transfer_pm_button'),
                              onPressed: () =>
                                  _openTransferPmDialog(hierarchy.pm?.userId),
                              icon: const Icon(Icons.swap_horiz),
                              label: const Text('Transfer PM'),
                            ),
                        ],
                      ),
                      const SizedBox(height: 12),
                      if (hierarchy.pm != null)
                        Row(
                          children: [
                            const RoleBadge(role: 'PM'),
                            const SizedBox(width: 10),
                            Text(
                              '${hierarchy.pm!.fullName ?? hierarchy.pm!.email} (${hierarchy.pm!.email})',
                              style: theme.textTheme.titleSmall,
                            ),
                          ],
                        ),
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 16),
              if (hierarchy.teams.isEmpty)
                const EmptyStateView(
                  icon: Icons.groups_outlined,
                  title: 'No Visible Teams',
                  subtitle: 'No active teams are visible for your account.',
                )
              else
                ...hierarchy.teams.map(
                  (team) => Card(
                    margin: const EdgeInsets.only(bottom: 12),
                    child: InkWell(
                      key: Key('hierarchy_team_${team.slug}'),
                      borderRadius: BorderRadius.circular(12),
                      onTap: () => context.go('/teams/${team.id}'),
                      child: Padding(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Row(
                              children: [
                                Icon(
                                  Icons.subdirectory_arrow_right,
                                  color: theme.colorScheme.primary,
                                ),
                                const SizedBox(width: 8),
                                Text(
                                  team.name,
                                  style: theme.textTheme.titleMedium,
                                ),
                                const SizedBox(width: 8),
                                StatusBadge(status: team.status),
                                const Spacer(),
                                Text(
                                  team.lead != null
                                      ? 'Lead: ${team.lead!.fullName}'
                                      : 'No lead assigned',
                                  style: theme.textTheme.bodySmall,
                                ),
                              ],
                            ),
                            const SizedBox(height: 10),
                            Wrap(
                              spacing: 8,
                              runSpacing: 8,
                              children: team.members
                                  .map(
                                    (m) => Chip(
                                      avatar: RoleBadge(role: m.role),
                                      label: Text(m.fullName),
                                    ),
                                  )
                                  .toList(),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }
}
