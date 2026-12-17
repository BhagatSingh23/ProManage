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
  final Set<String> _collapsedTeamIds = {};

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
            padding: EdgeInsets.all(
              MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
            ),
            children: [
              // Root Node: Project -> PM
              Card(
                key: const Key('hierarchy_project_node'),
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Wrap(
                        spacing: 10,
                        runSpacing: 8,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        alignment: WrapAlignment.spaceBetween,
                        children: [
                          Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Icon(
                                Icons.workspaces_outlined,
                                color: theme.colorScheme.primary,
                              ),
                              const SizedBox(width: 10),
                              Flexible(
                                child: Text(
                                  '${hierarchy.projectName} (${hierarchy.projectSlug})',
                                  style: theme.textTheme.headlineSmall,
                                ),
                              ),
                            ],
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
                      if (hierarchy.pm != null) ...[
                        Padding(
                          padding: const EdgeInsets.only(left: 11),
                          child: Container(
                            width: 2,
                            height: 16,
                            color: theme.colorScheme.outlineVariant,
                          ),
                        ),
                        Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            Container(
                              width: 16,
                              height: 2,
                              margin: const EdgeInsets.only(left: 11, right: 8),
                              color: theme.colorScheme.outlineVariant,
                            ),
                            const RoleBadge(role: 'PM'),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                '${hierarchy.pm!.fullName ?? hierarchy.pm!.email} (${hierarchy.pm!.email})',
                                style: theme.textTheme.titleSmall,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          ],
                        ),
                      ],
                    ],
                  ),
                ),
              ),
              if (hierarchy.teams.isEmpty) ...[
                const SizedBox(height: 16),
                const EmptyStateView(
                  icon: Icons.groups_outlined,
                  title: 'No Visible Teams',
                  subtitle: 'No active teams are visible for your account.',
                ),
              ] else ...[
                // Visual tree trunk from Project/PM to Teams
                Padding(
                  padding: const EdgeInsets.only(left: 24),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Container(
                        key: const Key('hierarchy_tree_trunk'),
                        width: 2,
                        height: 16,
                        color: theme.colorScheme.outlineVariant,
                      ),
                      for (var i = 0; i < hierarchy.teams.length; i++)
                        _TeamTreeBranch(
                          team: hierarchy.teams[i],
                          isLast: i == hierarchy.teams.length - 1,
                          expanded: !_collapsedTeamIds.contains(
                            hierarchy.teams[i].id,
                          ),
                          onToggleExpand: () => setState(() {
                            final id = hierarchy.teams[i].id;
                            if (_collapsedTeamIds.contains(id)) {
                              _collapsedTeamIds.remove(id);
                            } else {
                              _collapsedTeamIds.add(id);
                            }
                          }),
                          onOpenTeam: () =>
                              context.go('/teams/${hierarchy.teams[i].id}'),
                        ),
                    ],
                  ),
                ),
              ],
            ],
          );
        },
      ),
    );
  }
}

class _TeamTreeBranch extends StatelessWidget {
  final dynamic team;
  final bool isLast;
  final bool expanded;
  final VoidCallback onToggleExpand;
  final VoidCallback onOpenTeam;

  const _TeamTreeBranch({
    required this.team,
    required this.isLast,
    required this.expanded,
    required this.onToggleExpand,
    required this.onOpenTeam,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final lineColor = theme.colorScheme.outlineVariant;
    final members = (team.members as List).cast<dynamic>();
    final leads = members.where((m) => m.role == 'LEAD').toList();
    final seniors = members.where((m) => m.role == 'SENIOR').toList();
    final engineers = members.where((m) => m.role == 'ENGINEER').toList();
    final others = members
        .where(
          (m) => m.role != 'LEAD' && m.role != 'SENIOR' && m.role != 'ENGINEER',
        )
        .toList();

    return IntrinsicHeight(
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          SizedBox(
            width: 24,
            child: CustomPaint(
              painter: _TreeBranchPainter(color: lineColor, isLast: isLast),
            ),
          ),
          Expanded(
            child: Padding(
              padding: const EdgeInsets.only(bottom: 12),
              child: Card(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    InkWell(
                      key: Key('hierarchy_team_${team.slug}'),
                      borderRadius: BorderRadius.circular(12),
                      onTap: onOpenTeam,
                      child: Padding(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 14,
                          vertical: 12,
                        ),
                        child: Wrap(
                          spacing: 8,
                          runSpacing: 6,
                          crossAxisAlignment: WrapCrossAlignment.center,
                          alignment: WrapAlignment.spaceBetween,
                          children: [
                            Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                IconButton(
                                  key: Key('hierarchy_toggle_${team.slug}'),
                                  visualDensity: VisualDensity.compact,
                                  tooltip: expanded ? 'Collapse' : 'Expand',
                                  onPressed: onToggleExpand,
                                  icon: Icon(
                                    expanded
                                        ? Icons.expand_more
                                        : Icons.chevron_right,
                                  ),
                                ),
                                Icon(
                                  Icons.groups_outlined,
                                  color: theme.colorScheme.primary,
                                ),
                                const SizedBox(width: 8),
                                Flexible(
                                  child: Text(
                                    team.name as String,
                                    style: theme.textTheme.titleMedium,
                                  ),
                                ),
                                const SizedBox(width: 8),
                                StatusBadge(status: team.status as String),
                              ],
                            ),
                            Text(
                              '${members.length} members',
                              style: theme.textTheme.bodySmall,
                            ),
                          ],
                        ),
                      ),
                    ),
                    if (expanded)
                      Padding(
                        padding: const EdgeInsets.fromLTRB(24, 0, 14, 14),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            _RoleTierNode(
                              label: 'Team Lead',
                              members: leads,
                              emptyLabel: 'No lead assigned',
                              lineColor: lineColor,
                            ),
                            if (seniors.isNotEmpty)
                              _RoleTierNode(
                                label: 'Seniors',
                                members: seniors,
                                lineColor: lineColor,
                              ),
                            if (engineers.isNotEmpty)
                              _RoleTierNode(
                                label: 'Engineers',
                                members: engineers,
                                lineColor: lineColor,
                              ),
                            if (others.isNotEmpty)
                              _RoleTierNode(
                                label: 'Other',
                                members: others,
                                lineColor: lineColor,
                              ),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _RoleTierNode extends StatelessWidget {
  final String label;
  final List<dynamic> members;
  final String? emptyLabel;
  final Color lineColor;

  const _RoleTierNode({
    required this.label,
    required this.members,
    required this.lineColor,
    this.emptyLabel,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Container(
      margin: const EdgeInsets.only(top: 8),
      padding: const EdgeInsets.only(left: 12),
      decoration: BoxDecoration(
        border: Border(left: BorderSide(color: lineColor, width: 2)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            label,
            style: theme.textTheme.labelSmall?.copyWith(
              color: theme.colorScheme.onSurfaceVariant,
            ),
          ),
          const SizedBox(height: 4),
          if (members.isEmpty && emptyLabel != null)
            Text(emptyLabel!, style: theme.textTheme.bodySmall)
          else
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                for (final m in members)
                  Chip(
                    avatar: RoleBadge(role: m.role as String),
                    label: Text(m.fullName as String),
                  ),
              ],
            ),
        ],
      ),
    );
  }
}

class _TreeBranchPainter extends CustomPainter {
  final Color color;
  final bool isLast;

  const _TreeBranchPainter({required this.color, required this.isLast});

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..color = color
      ..strokeWidth = 2.0
      ..style = PaintingStyle.stroke;
    const branchY = 28.0;
    canvas.drawLine(
      const Offset(0, 0),
      Offset(0, isLast ? branchY : size.height),
      paint,
    );
    canvas.drawLine(
      const Offset(0, branchY),
      Offset(size.width, branchY),
      paint,
    );
  }

  @override
  bool shouldRepaint(_TreeBranchPainter oldDelegate) =>
      color != oldDelegate.color || isLast != oldDelegate.isLast;
}
