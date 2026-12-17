import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/employees/presentation/employee_controller.dart';
import 'package:promanage_app/features/teams/data/team_api.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class TeamsScreen extends ConsumerStatefulWidget {
  const TeamsScreen({super.key});

  @override
  ConsumerState<TeamsScreen> createState() => _TeamsScreenState();
}

class _TeamsScreenState extends ConsumerState<TeamsScreen> {
  Future<void> _openCreateTeamDialog() async {
    final formKey = GlobalKey<FormState>();
    final nameCtrl = TextEditingController();
    final slugCtrl = TextEditingController();
    final descCtrl = TextEditingController();
    var slugManuallyEdited = false;
    String? selectedLeadId;
    var submitting = false;
    String? dialogError;

    List<EmployeeSummary> employees = const [];
    try {
      employees = await ref.read(employeeDirectoryProvider.future);
    } catch (_) {
      employees = const [];
    }
    final eligibleLeads = employees
        .where((e) => e.status != 'LEFT' && e.status != 'SUSPENDED')
        .toList();

    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Create Team'),
          content: SizedBox(
            width: 440,
            child: Form(
              key: formKey,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (dialogError != null)
                      InlineErrorBanner(message: dialogError!),
                    TextFormField(
                      key: const Key('create_team_name_field'),
                      controller: nameCtrl,
                      decoration: const InputDecoration(labelText: 'Team Name'),
                      onChanged: (v) {
                        if (slugManuallyEdited) return;
                        slugCtrl.text = v
                            .toLowerCase()
                            .replaceAll(RegExp(r'[^a-z0-9]+'), '-')
                            .replaceAll(RegExp(r'^-+|-+$'), '');
                      },
                      validator: (v) => (v == null || v.trim().isEmpty)
                          ? 'Team name is required'
                          : null,
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_team_slug_field'),
                      controller: slugCtrl,
                      decoration: const InputDecoration(labelText: 'Slug'),
                      onChanged: (_) => slugManuallyEdited = true,
                      validator: (v) {
                        final s = v?.trim() ?? '';
                        if (s.length < 2 ||
                            !RegExp(r'^[a-z0-9]+(?:-[a-z0-9]+)*$')
                                .hasMatch(s)) {
                          return 'Lowercase alphanumeric with hyphens';
                        }
                        return null;
                      },
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_team_desc_field'),
                      controller: descCtrl,
                      maxLines: 2,
                      decoration: const InputDecoration(
                        labelText: 'Description (optional)',
                      ),
                    ),
                    const SizedBox(height: 10),
                    DropdownButtonFormField<String?>(
                      key: const Key('create_team_lead_dropdown'),
                      isExpanded: true,
                      initialValue: selectedLeadId,
                      decoration: const InputDecoration(
                        labelText: 'Initial Team Lead (optional)',
                      ),
                      items: [
                        const DropdownMenuItem<String?>(
                          value: null,
                          child: Text(
                            'No lead assigned yet',
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                        ...eligibleLeads.map(
                          (e) => DropdownMenuItem<String?>(
                            value: e.id,
                            child: Text(
                              '${e.fullName} (${e.email})',
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                        ),
                      ],
                      onChanged: (v) =>
                          setDialogState(() => selectedLeadId = v),
                    ),
                  ],
                ),
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: submitting
                  ? null
                  : () => Navigator.of(dialogContext).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('create_team_submit_button'),
              onPressed: submitting
                  ? null
                  : () async {
                      if (!(formKey.currentState?.validate() ?? false)) return;
                      setDialogState(() {
                        submitting = true;
                        dialogError = null;
                      });
                      try {
                        await ref
                            .read(teamApiProvider)
                            .createTeam(
                              name: nameCtrl.text,
                              slug: slugCtrl.text,
                              description: descCtrl.text,
                              leadEmployeeId: selectedLeadId,
                            );
                        ref.invalidate(teamsListProvider);
                        ref.invalidate(teamsPagedProvider);
                        ref.invalidate(hierarchyProvider);
                        if (dialogContext.mounted) {
                          Navigator.of(dialogContext).pop();
                        }
                      } on ApiException catch (e) {
                        setDialogState(() {
                          submitting = false;
                          dialogError = e.displayMessage;
                        });
                      } catch (_) {
                        setDialogState(() {
                          submitting = false;
                          dialogError = 'Failed to create team.';
                        });
                      }
                    },
              child: const Text('Create'),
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
    final isNarrow = MediaQuery.sizeOf(context).width < 600;
    final includeArchived = ref.watch(includeArchivedTeamsProvider);
    final teamsAsync = ref.watch(teamsPagedProvider);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Teams'),
        actions: [
          if (!isNarrow) ...[
            OutlinedButton.icon(
              key: const Key('open_hierarchy_button'),
              onPressed: () => context.go('/hierarchy'),
              icon: const Icon(Icons.account_tree_outlined),
              label: const Text('Hierarchy'),
            ),
            const SizedBox(width: 8),
          ],
          IconButton(
            tooltip: 'Refresh',
            onPressed: () {
              ref.invalidate(teamsListProvider);
              ref.invalidate(teamsPagedProvider);
            },
            icon: const Icon(Icons.refresh),
          ),
          if (!isNarrow && isPm) ...[
            const SizedBox(width: 4),
            FilledButton.icon(
              key: const Key('teams_create_button'),
              onPressed: _openCreateTeamDialog,
              icon: const Icon(Icons.group_add_outlined),
              label: const Text('Create Team'),
            ),
          ],
          SizedBox(width: isNarrow ? 4 : 16),
        ],
      ),
      body: Padding(
        padding: EdgeInsets.all(isNarrow ? 16 : 24),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            if (isNarrow)
              Padding(
                padding: const EdgeInsets.only(bottom: 12),
                child: Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    OutlinedButton.icon(
                      key: const Key('open_hierarchy_button'),
                      onPressed: () => context.go('/hierarchy'),
                      icon: const Icon(Icons.account_tree_outlined),
                      label: const Text('Hierarchy'),
                    ),
                    if (isPm)
                      FilledButton.icon(
                        key: const Key('teams_create_button'),
                        onPressed: _openCreateTeamDialog,
                        icon: const Icon(Icons.group_add_outlined),
                        label: const Text('Create Team'),
                      ),
                  ],
                ),
              ),
            Row(
              children: [
                Expanded(
                  child: Text(
                    isPm
                        ? 'All project teams'
                        : 'Teams you are a member of',
                    style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                      color: Theme.of(context).colorScheme.onSurfaceVariant,
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Text('Include archived'),
                    const SizedBox(width: 8),
                    Switch(
                      key: const Key('teams_include_archived_switch'),
                      value: includeArchived,
                      onChanged: (v) => ref
                          .read(includeArchivedTeamsProvider.notifier)
                          .setIncludeArchived(v),
                    ),
                  ],
                ),
              ],
            ),
            const SizedBox(height: 12),
            Expanded(
              child: teamsAsync.when(
                loading: () =>
                    const LoadingStateView(message: 'Loading teams...'),
                error: (err, _) => ErrorStateView(
                  message: err is ApiException
                      ? err.displayMessage
                      : err.toString(),
                  onRetry: () {
                    ref.invalidate(teamsListProvider);
                    ref.invalidate(teamsPagedProvider);
                  },
                ),
                data: (paged) {
                  final teams = paged.items;
                  if (teams.isEmpty) {
                    return EmptyStateView(
                      icon: Icons.groups_outlined,
                      title: 'No Teams Found',
                      subtitle: isPm
                          ? 'Create a team or initialize the project to seed default engineering teams.'
                          : 'You are not assigned to any teams yet.',
                      action: isPm
                          ? FilledButton.icon(
                              onPressed: _openCreateTeamDialog,
                              icon: const Icon(Icons.group_add_outlined),
                              label: const Text('Create Team'),
                            )
                          : null,
                    );
                  }
                  final extraRow = (paged.hasMore || paged.loadMoreError != null)
                      ? 1
                      : 0;
                  return ListView.separated(
                    itemCount: teams.length + extraRow,
                    separatorBuilder: (_, _) => const SizedBox(height: 8),
                    itemBuilder: (context, idx) {
                      if (idx >= teams.length) {
                        return Center(
                          child: Padding(
                            padding: const EdgeInsets.symmetric(vertical: 8),
                            child: Column(
                              children: [
                                if (paged.loadMoreError != null)
                                  InlineErrorBanner(
                                    message: paged.loadMoreError!,
                                  ),
                                OutlinedButton(
                                  key: const Key('teams_load_more_button'),
                                  onPressed: paged.isLoadingMore
                                      ? null
                                      : () => ref
                                            .read(teamsPagedProvider.notifier)
                                            .loadMore(),
                                  child: Text(
                                    paged.isLoadingMore
                                        ? 'Loading...'
                                        : 'Load more (${teams.length} of ${paged.totalElements})',
                                  ),
                                ),
                              ],
                            ),
                          ),
                        );
                      }
                      final team = teams[idx];
                      return _TeamCard(
                        team: team,
                        onTap: () => context.go('/teams/${team.id}'),
                      );
                    },
                  );
                },
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _TeamCard extends StatelessWidget {
  final TeamSummary team;
  final VoidCallback onTap;

  const _TeamCard({required this.team, required this.onTap});

  @override
  Widget build(BuildContext context) {
    final leadText = team.lead != null
        ? 'Lead: ${team.lead!.fullName}'
        : 'No lead assigned';
    return Card(
      child: ListTile(
        key: Key('team_row_${team.slug}'),
        leading: const CircleAvatar(child: Icon(Icons.groups_outlined)),
        title: Row(
          children: [
            Flexible(child: Text(team.name)),
            const SizedBox(width: 8),
            StatusBadge(status: team.status),
          ],
        ),
        subtitle: Text(
          '${team.slug} · $leadText · ${team.memberCount} members',
        ),
        trailing: const Icon(Icons.chevron_right),
        onTap: onTap,
      ),
    );
  }
}
