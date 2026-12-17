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

class TeamDetailScreen extends ConsumerStatefulWidget {
  final String teamId;

  const TeamDetailScreen({super.key, required this.teamId});

  @override
  ConsumerState<TeamDetailScreen> createState() => _TeamDetailScreenState();
}

class _TeamDetailScreenState extends ConsumerState<TeamDetailScreen> {
  String? _bannerError;
  bool _busy = false;

  void _refreshAll() {
    ref.invalidate(teamDetailProvider(widget.teamId));
    ref.invalidate(teamsListProvider);
    ref.invalidate(hierarchyProvider);
  }

  Future<void> _runMutation(Future<void> Function() fn) async {
    setState(() {
      _busy = true;
      _bannerError = null;
    });
    try {
      await fn();
      _refreshAll();
    } on ApiException catch (e) {
      if (mounted) {
        setState(() => _bannerError = e.displayMessage);
      }
    } catch (_) {
      if (mounted) {
        setState(() => _bannerError = 'Action failed.');
      }
    } finally {
      if (mounted) {
        setState(() => _busy = false);
      }
    }
  }

  Future<List<EmployeeSummary>> _loadEligibleEmployees() async {
    try {
      final all = await ref.read(employeeDirectoryProvider.future);
      return all
          .where((e) => e.status != 'LEFT' && e.status != 'SUSPENDED')
          .toList();
    } catch (_) {
      return const [];
    }
  }

  Future<void> _openRenameDialog(TeamDetail team) async {
    final nameCtrl = TextEditingController(text: team.name);
    final descCtrl = TextEditingController(text: team.description ?? '');
    final formKey = GlobalKey<FormState>();
    String? dialogError;

    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Rename / Edit Team'),
          content: SizedBox(
            width: 420,
            child: Form(
              key: formKey,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (dialogError != null)
                    InlineErrorBanner(message: dialogError!),
                  TextFormField(
                    key: const Key('rename_team_name_field'),
                    controller: nameCtrl,
                    decoration: const InputDecoration(labelText: 'Team Name'),
                    validator: (v) => (v == null || v.trim().isEmpty)
                        ? 'Name is required'
                        : null,
                  ),
                  const SizedBox(height: 10),
                  TextFormField(
                    key: const Key('rename_team_desc_field'),
                    controller: descCtrl,
                    maxLines: 2,
                    decoration: const InputDecoration(labelText: 'Description'),
                  ),
                ],
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('rename_team_submit_button'),
              onPressed: () async {
                if (!(formKey.currentState?.validate() ?? false)) return;
                try {
                  await ref
                      .read(teamApiProvider)
                      .updateTeam(
                        team.id,
                        name: nameCtrl.text,
                        description: descCtrl.text,
                      );
                  _refreshAll();
                  if (ctx.mounted) Navigator.of(ctx).pop();
                } on ApiException catch (e) {
                  setDialogState(() => dialogError = e.displayMessage);
                }
              },
              child: const Text('Save'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _openAssignLeadDialog(TeamDetail team) async {
    final employees = await _loadEligibleEmployees();
    final currentLeadId = team.lead?.employeeId;
    final candidates = employees
        .where((e) => !team.members.any((m) => m.employeeId == e.id && m.role == 'PM'))
        .toList();
    final manualIdCtrl = TextEditingController();
    String? selectedId = candidates.isNotEmpty ? candidates.first.id : null;
    var previousLeadRole = PreviousLeadRole.senior;
    String? dialogError;

    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: Text(team.lead == null ? 'Assign Team Lead' : 'Replace Team Lead'),
          content: SizedBox(
            width: 440,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (dialogError != null)
                  InlineErrorBanner(message: dialogError!),
                if (candidates.isNotEmpty)
                  DropdownButtonFormField<String>(
                    key: const Key('assign_lead_employee_dropdown'),
                    isExpanded: true,
                    initialValue: selectedId,
                    decoration: const InputDecoration(
                      labelText: 'New Team Lead (auto-added if not a member)',
                    ),
                    items: candidates
                        .map(
                          (e) => DropdownMenuItem(
                            value: e.id,
                            child: Text(
                              '${e.fullName} (${e.email})',
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                        )
                        .toList(),
                    onChanged: (v) => setDialogState(() => selectedId = v),
                  )
                else
                  TextFormField(
                    key: const Key('assign_lead_employee_id_field'),
                    controller: manualIdCtrl,
                    decoration: const InputDecoration(
                      labelText: 'Employee ID',
                    ),
                  ),
                if (currentLeadId != null) ...[
                  const SizedBox(height: 12),
                  DropdownButtonFormField<PreviousLeadRole>(
                    key: const Key('previous_lead_role_dropdown'),
                    isExpanded: true,
                    initialValue: previousLeadRole,
                    decoration: const InputDecoration(
                      labelText: 'Previous Lead Action',
                    ),
                    items: const [
                      DropdownMenuItem(
                        value: PreviousLeadRole.senior,
                        child: Text('Demote to SENIOR'),
                      ),
                      DropdownMenuItem(
                        value: PreviousLeadRole.engineer,
                        child: Text('Demote to ENGINEER'),
                      ),
                      DropdownMenuItem(
                        value: PreviousLeadRole.remove,
                        child: Text('Remove from team'),
                      ),
                    ],
                    onChanged: (v) {
                      if (v != null) {
                        setDialogState(() => previousLeadRole = v);
                      }
                    },
                  ),
                ],
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('assign_lead_submit_button'),
              onPressed: () async {
                final empId = candidates.isNotEmpty
                    ? selectedId
                    : manualIdCtrl.text.trim();
                if (empId == null || empId.isEmpty) return;
                try {
                  await ref
                      .read(teamApiProvider)
                      .assignLead(
                        team.id,
                        employeeId: empId,
                        previousLeadRole: previousLeadRole,
                      );
                  _refreshAll();
                  if (ctx.mounted) Navigator.of(ctx).pop();
                } on ApiException catch (e) {
                  setDialogState(() => dialogError = e.displayMessage);
                }
              },
              child: const Text('Assign Lead'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _openAddMemberDialog(TeamDetail team) async {
    final employees = await _loadEligibleEmployees();
    final existingIds = team.members.map((m) => m.employeeId).toSet();
    final nonMembers =
        employees.where((e) => !existingIds.contains(e.id)).toList();
    final manualIdCtrl = TextEditingController();
    String? selectedId = nonMembers.isNotEmpty ? nonMembers.first.id : null;
    var role = 'ENGINEER';
    String? dialogError;

    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Add Team Member'),
          content: SizedBox(
            width: 440,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (dialogError != null)
                  InlineErrorBanner(message: dialogError!),
                if (nonMembers.isNotEmpty)
                  DropdownButtonFormField<String>(
                    key: const Key('add_member_employee_dropdown'),
                    isExpanded: true,
                    initialValue: selectedId,
                    decoration: const InputDecoration(labelText: 'Employee'),
                    items: nonMembers
                        .map(
                          (e) => DropdownMenuItem(
                            value: e.id,
                            child: Text(
                              '${e.fullName} (${e.email})',
                              overflow: TextOverflow.ellipsis,
                            ),
                          ),
                        )
                        .toList(),
                    onChanged: (v) => setDialogState(() => selectedId = v),
                  )
                else
                  TextFormField(
                    key: const Key('add_member_employee_id_field'),
                    controller: manualIdCtrl,
                    decoration: const InputDecoration(
                      labelText: 'Employee ID',
                    ),
                  ),
                const SizedBox(height: 12),
                DropdownButtonFormField<String>(
                  key: const Key('add_member_role_dropdown'),
                  initialValue: role,
                  decoration: const InputDecoration(labelText: 'Team Role'),
                  items: const [
                    DropdownMenuItem(value: 'SENIOR', child: Text('SENIOR')),
                    DropdownMenuItem(
                      value: 'ENGINEER',
                      child: Text('ENGINEER'),
                    ),
                  ],
                  onChanged: (v) {
                    if (v != null) setDialogState(() => role = v);
                  },
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('add_member_submit_button'),
              onPressed: () async {
                final empId = nonMembers.isNotEmpty
                    ? selectedId
                    : manualIdCtrl.text.trim();
                if (empId == null || empId.isEmpty) return;
                try {
                  await ref
                      .read(teamApiProvider)
                      .addMember(team.id, employeeId: empId, role: role);
                  _refreshAll();
                  if (ctx.mounted) Navigator.of(ctx).pop();
                } on ApiException catch (e) {
                  setDialogState(() => dialogError = e.displayMessage);
                }
              },
              child: const Text('Add Member'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _openRemoveLeadDialog(TeamDetail team, TeamMember lead) async {
    final employees = await _loadEligibleEmployees();
    final candidates = employees
        .where(
          (e) =>
              e.id != lead.employeeId &&
              !team.members.any((m) => m.employeeId == e.id && m.role == 'PM'),
        )
        .toList();
    String? replacementId;
    String? dialogError;

    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Remove Team Lead'),
          content: SizedBox(
            width: 440,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (dialogError != null)
                  InlineErrorBanner(message: dialogError!),
                Text(
                  '${lead.fullName} is the sole LEAD of ${team.name}. Select a replacement lead or submit without one to verify the conflict guard.',
                ),
                const SizedBox(height: 12),
                DropdownButtonFormField<String?>(
                  key: const Key('remove_lead_replacement_dropdown'),
                  isExpanded: true,
                  initialValue: replacementId,
                  decoration: const InputDecoration(
                    labelText: 'Replacement Lead (required by rule)',
                  ),
                  items: [
                    const DropdownMenuItem<String?>(
                      value: null,
                      child: Text(
                        'None (triggers 409 conflict)',
                        overflow: TextOverflow.ellipsis,
                      ),
                    ),
                    ...candidates.map(
                      (e) => DropdownMenuItem<String?>(
                        value: e.id,
                        child: Text(
                          '${e.fullName} (${e.email})',
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                    ),
                  ],
                  onChanged: (v) => setDialogState(() => replacementId = v),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('remove_lead_confirm_button'),
              onPressed: () async {
                try {
                  await ref
                      .read(teamApiProvider)
                      .removeMember(
                        team.id,
                        lead.employeeId,
                        replacementEmployeeId: replacementId,
                      );
                  _refreshAll();
                  if (ctx.mounted) Navigator.of(ctx).pop();
                } on ApiException catch (e) {
                  setDialogState(() => dialogError = e.displayMessage);
                }
              },
              child: const Text('Remove Lead'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _confirmDeleteTeam(TeamDetail team) async {
    String? dialogError;

    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: Text('Delete ${team.name}?'),
          content: SizedBox(
            width: 440,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (dialogError != null)
                  InlineErrorBanner(message: dialogError!),
                const Text(
                  'This deletes the team, its memberships, its chat room and its tasks. This cannot be undone.',
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('delete_team_confirm_button'),
              style: FilledButton.styleFrom(
                backgroundColor: Theme.of(context).colorScheme.error,
              ),
              onPressed: () async {
                try {
                  await ref.read(teamApiProvider).deleteTeam(team.id);
                  if (ctx.mounted) Navigator.of(ctx).pop();
                  _refreshAll();
                  if (mounted) this.context.go('/teams');
                } on ApiException catch (e) {
                  setDialogState(() => dialogError = e.displayMessage);
                }
              },
              child: const Text('Delete Team'),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final user = ref.watch(authControllerProvider).user;
    final teamAsync = ref.watch(teamDetailProvider(widget.teamId));
    final isPm = user?.isPm == true;

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'Back to Teams',
          icon: const Icon(Icons.arrow_back),
          onPressed: () => context.go('/teams'),
        ),
        title: const Text('Team Details'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: _refreshAll,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: teamAsync.when(
        loading: () => const LoadingStateView(message: 'Loading team...'),
        error: (err, _) {
          if (err is ApiException && err.statusCode == 404) {
            return EmptyStateView(
              key: const Key('team_not_found_view'),
              icon: Icons.visibility_off_outlined,
              title: 'Team Not Found (404)',
              subtitle:
                  'This team does not exist or you are not a member of it.',
              action: FilledButton(
                onPressed: () => context.go('/teams'),
                child: const Text('Back to Teams'),
              ),
            );
          }
          return ErrorStateView(
            message: err is ApiException ? err.displayMessage : err.toString(),
            onRetry: _refreshAll,
          );
        },
        data: (team) {
          final callerRole = team.roleForUser(user?.id);
          final isTeamLead = callerRole == 'LEAD';
          final canManageMembers = !team.isArchived && (isPm || isTeamLead);
          final canManageTeamAndLead = !team.isArchived && isPm;
          final theme = Theme.of(context);

          return ListView(
            padding: EdgeInsets.all(
              MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
            ),
            children: [
              if (_bannerError != null)
                InlineErrorBanner(
                  message: _bannerError!,
                  onDismiss: () => setState(() => _bannerError = null),
                ),
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  children: [
                                    Flexible(
                                      child: Text(
                                        team.name,
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                        style: theme.textTheme.headlineSmall,
                                      ),
                                    ),
                                    const SizedBox(width: 10),
                                    StatusBadge(status: team.status),
                                  ],
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  'Slug: ${team.slug}',
                                  style: theme.textTheme.bodySmall,
                                ),
                              ],
                            ),
                          ),
                          if (callerRole != null) RoleBadge(role: callerRole),
                        ],
                      ),
                      if (team.description != null &&
                          team.description!.isNotEmpty) ...[
                        const SizedBox(height: 10),
                        Text(team.description!),
                      ],
                      const SizedBox(height: 12),
                      Text(
                        team.lead != null
                            ? 'Team Lead: ${team.lead!.fullName} (${team.lead!.email})'
                            : 'Team Lead: No lead assigned yet',
                        style: theme.textTheme.titleSmall,
                      ),
                      if (canManageTeamAndLead || canManageMembers) ...[
                        const SizedBox(height: 16),
                        Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          children: [
                            if (canManageMembers)
                              FilledButton.icon(
                                key: const Key('team_add_member_button'),
                                onPressed: _busy
                                    ? null
                                    : () => _openAddMemberDialog(team),
                                icon: const Icon(Icons.person_add_outlined),
                                label: const Text('Add Member'),
                              ),
                            if (canManageTeamAndLead)
                              FilledButton.tonalIcon(
                                key: const Key('team_assign_lead_button'),
                                onPressed: _busy
                                    ? null
                                    : () => _openAssignLeadDialog(team),
                                icon: const Icon(Icons.star_outline),
                                label: Text(
                                  team.lead == null
                                      ? 'Assign Lead'
                                      : 'Change Lead',
                                ),
                              ),
                            if (canManageTeamAndLead)
                              OutlinedButton.icon(
                                key: const Key('team_rename_button'),
                                onPressed: _busy
                                    ? null
                                    : () => _openRenameDialog(team),
                                icon: const Icon(Icons.edit_outlined),
                                label: const Text('Edit'),
                              ),
                            if (canManageTeamAndLead)
                              OutlinedButton.icon(
                                key: const Key('team_archive_button'),
                                onPressed: _busy
                                    ? null
                                    : () => _runMutation(
                                        () => ref
                                            .read(teamApiProvider)
                                            .archiveTeam(team.id),
                                      ),
                                icon: Icon(
                                  Icons.archive_outlined,
                                  color: theme.colorScheme.error,
                                ),
                                label: Text(
                                  'Archive',
                                  style: TextStyle(
                                    color: theme.colorScheme.error,
                                  ),
                                ),
                              ),
                            if (canManageTeamAndLead)
                              OutlinedButton.icon(
                                key: const Key('team_delete_button'),
                                onPressed: _busy
                                    ? null
                                    : () => _confirmDeleteTeam(team),
                                icon: Icon(
                                  Icons.delete_forever_outlined,
                                  color: theme.colorScheme.error,
                                ),
                                label: Text(
                                  'Delete Team',
                                  style: TextStyle(
                                    color: theme.colorScheme.error,
                                  ),
                                ),
                              ),
                          ],
                        ),
                      ],
                    ],
                  ),
                ),
              ),
              const SizedBox(height: 16),
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Members (${team.members.length})',
                        style: theme.textTheme.titleMedium,
                      ),
                      const SizedBox(height: 12),
                      ...team.members.map((member) {
                        final isPmMember = member.role == 'PM';
                        final isLeadMember = member.role == 'LEAD';
                        final canEditRole =
                            canManageMembers && !isPmMember && !isLeadMember;
                        final canRemoveNormal =
                            canManageMembers && !isPmMember && !isLeadMember;
                        final canRemoveLead =
                            canManageTeamAndLead && isLeadMember;

                        return ListTile(
                          key: Key('member_row_${member.employeeId}'),
                          contentPadding: EdgeInsets.zero,
                          leading: CircleAvatar(
                            child: Text(
                              member.fullName.isNotEmpty
                                  ? member.fullName[0].toUpperCase()
                                  : '?',
                            ),
                          ),
                          title: Row(
                            children: [
                              Flexible(child: Text(member.fullName)),
                              const SizedBox(width: 8),
                              RoleBadge(role: member.role),
                            ],
                          ),
                          subtitle: Text(
                            [
                              member.email,
                              if (member.jobTitle?.isNotEmpty == true)
                                member.jobTitle!,
                            ].join(' · '),
                          ),
                          trailing: Wrap(
                            spacing: 8,
                            crossAxisAlignment: WrapCrossAlignment.center,
                            children: [
                              if (canEditRole)
                                DropdownButton<String>(
                                  key: Key(
                                    'member_role_dropdown_${member.employeeId}',
                                  ),
                                  value: member.role,
                                  items: const [
                                    DropdownMenuItem(
                                      value: 'SENIOR',
                                      child: Text('SENIOR'),
                                    ),
                                    DropdownMenuItem(
                                      value: 'ENGINEER',
                                      child: Text('ENGINEER'),
                                    ),
                                  ],
                                  onChanged: _busy
                                      ? null
                                      : (newRole) {
                                          if (newRole == null ||
                                              newRole == member.role) {
                                            return;
                                          }
                                          _runMutation(
                                            () => ref
                                                .read(teamApiProvider)
                                                .updateMemberRole(
                                                  team.id,
                                                  member.employeeId,
                                                  role: newRole,
                                                ),
                                          );
                                        },
                                ),
                              if (canRemoveNormal)
                                IconButton(
                                  key: Key(
                                    'remove_member_${member.employeeId}',
                                  ),
                                  tooltip: 'Remove member',
                                  onPressed: _busy
                                      ? null
                                      : () => _runMutation(
                                          () => ref
                                              .read(teamApiProvider)
                                              .removeMember(
                                                team.id,
                                                member.employeeId,
                                              ),
                                        ),
                                  icon: const Icon(Icons.person_remove_outlined),
                                ),
                              if (canRemoveLead)
                                IconButton(
                                  key: Key(
                                    'remove_member_${member.employeeId}',
                                  ),
                                  tooltip: 'Remove sole lead',
                                  onPressed: _busy
                                      ? null
                                      : () => _openRemoveLeadDialog(
                                          team,
                                          member,
                                        ),
                                  icon: const Icon(Icons.person_remove_outlined),
                                ),
                            ],
                          ),
                        );
                      }),
                    ],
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
