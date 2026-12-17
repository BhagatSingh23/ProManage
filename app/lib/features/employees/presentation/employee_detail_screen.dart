import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/employees/data/employee_api.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/employees/presentation/employee_controller.dart';

class EmployeeDetailScreen extends ConsumerStatefulWidget {
  final String employeeId;

  const EmployeeDetailScreen({super.key, required this.employeeId});

  @override
  ConsumerState<EmployeeDetailScreen> createState() =>
      _EmployeeDetailScreenState();
}

class _EmployeeDetailScreenState extends ConsumerState<EmployeeDetailScreen> {
  String? _actionError;
  bool _busy = false;

  Future<void> _runAction(Future<void> Function() fn) async {
    setState(() {
      _busy = true;
      _actionError = null;
    });
    try {
      await fn();
      ref.invalidate(employeeDetailProvider(widget.employeeId));
      ref.invalidate(employeeDirectoryProvider);
    } on ApiException catch (e) {
      if (mounted) {
        setState(() => _actionError = e.displayMessage);
      }
    } catch (_) {
      if (mounted) {
        setState(() => _actionError = 'Operation failed.');
      }
    } finally {
      if (mounted) {
        setState(() => _busy = false);
      }
    }
  }

  Future<void> _openEditDialog(EmployeeDetail emp) async {
    final nameCtrl = TextEditingController(text: emp.fullName);
    final titleCtrl = TextEditingController(text: emp.jobTitle ?? '');
    final deptCtrl = TextEditingController(text: emp.department ?? '');
    final ghCtrl = TextEditingController(text: emp.githubUsername ?? '');
    final formKey = GlobalKey<FormState>();
    String? dialogError;

    await showDialog<void>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Edit Employee'),
          content: SizedBox(
            width: 420,
            child: Form(
              key: formKey,
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (dialogError != null)
                      InlineErrorBanner(message: dialogError!),
                    TextFormField(
                      key: const Key('edit_employee_name_field'),
                      controller: nameCtrl,
                      decoration: const InputDecoration(labelText: 'Full Name'),
                      validator: (v) => (v == null || v.trim().isEmpty)
                          ? 'Full name is required'
                          : null,
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('edit_employee_title_field'),
                      controller: titleCtrl,
                      decoration: const InputDecoration(labelText: 'Job Title'),
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('edit_employee_dept_field'),
                      controller: deptCtrl,
                      decoration: const InputDecoration(labelText: 'Department'),
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('edit_employee_github_field'),
                      controller: ghCtrl,
                      decoration: const InputDecoration(
                        labelText: 'GitHub Username',
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.of(dialogContext).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('edit_employee_submit_button'),
              onPressed: () async {
                if (!(formKey.currentState?.validate() ?? false)) return;
                try {
                  await ref
                      .read(employeeApiProvider)
                      .updateEmployee(
                        emp.id,
                        fullName: nameCtrl.text,
                        jobTitle: titleCtrl.text,
                        department: deptCtrl.text,
                        githubUsername: ghCtrl.text,
                      );
                  ref.invalidate(employeeDetailProvider(emp.id));
                  ref.invalidate(employeeDirectoryProvider);
                  if (dialogContext.mounted) {
                    Navigator.of(dialogContext).pop();
                  }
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

  @override
  Widget build(BuildContext context) {
    final user = ref.watch(authControllerProvider).user;
    final detailAsync = ref.watch(employeeDetailProvider(widget.employeeId));
    final isPm = user?.isPm == true;

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          tooltip: 'Back',
          icon: const Icon(Icons.arrow_back),
          onPressed: () => context.go('/employees'),
        ),
        title: const Text('Employee Profile'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () =>
                ref.invalidate(employeeDetailProvider(widget.employeeId)),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: detailAsync.when(
        loading: () => const LoadingStateView(message: 'Loading employee...'),
        error: (err, _) {
          final isNotFound = err is ApiException && err.statusCode == 404;
          return ErrorStateView(
            message: isNotFound
                ? 'Employee not found.'
                : (err is ApiException ? err.displayMessage : err.toString()),
            onRetry: isNotFound
                ? null
                : () => ref.invalidate(
                    employeeDetailProvider(widget.employeeId),
                  ),
          );
        },
        data: (emp) => EmployeeProfileContent(
          employee: emp,
          isPm: isPm,
          currentUserId: user?.id,
          actionError: _actionError,
          busy: _busy,
          onDismissError: () => setState(() => _actionError = null),
          onInvite: () => _runAction(
            () => ref.read(employeeApiProvider).inviteEmployee(emp.id),
          ),
          onEdit: () => _openEditDialog(emp),
          onSuspend: emp.userId == null
              ? null
              : () => _runAction(
                  () => ref.read(employeeApiProvider).suspendUser(emp.userId!),
                ),
          onReactivate: emp.userId == null
              ? null
              : () => _runAction(
                  () =>
                      ref.read(employeeApiProvider).reactivateUser(emp.userId!),
                ),
          onMarkLeft: () => _runAction(
            () => ref.read(employeeApiProvider).markEmployeeLeft(emp.id),
          ),
          onOpenTeam: (teamId) => context.go('/teams/$teamId'),
        ),
      ),
    );
  }
}

class EmployeeProfileContent extends StatelessWidget {
  final EmployeeDetail employee;
  final bool isPm;
  final String? currentUserId;
  final String? actionError;
  final bool busy;
  final VoidCallback? onDismissError;
  final VoidCallback? onInvite;
  final VoidCallback? onEdit;
  final VoidCallback? onSuspend;
  final VoidCallback? onReactivate;
  final VoidCallback? onMarkLeft;
  final void Function(String teamId)? onOpenTeam;

  const EmployeeProfileContent({
    super.key,
    required this.employee,
    required this.isPm,
    this.currentUserId,
    this.actionError,
    this.busy = false,
    this.onDismissError,
    this.onInvite,
    this.onEdit,
    this.onSuspend,
    this.onReactivate,
    this.onMarkLeft,
    this.onOpenTeam,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final isSelf = currentUserId != null && employee.userId == currentUserId;
    final canMutate = isPm && employee.status != 'LEFT';

    return ListView(
      padding: EdgeInsets.all(
        MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
      ),
      children: [
        if (actionError != null)
          InlineErrorBanner(message: actionError!, onDismiss: onDismissError),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    CircleAvatar(
                      radius: 24,
                      child: Text(
                        employee.fullName.isNotEmpty
                            ? employee.fullName[0].toUpperCase()
                            : '?',
                      ),
                    ),
                    const SizedBox(width: 14),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            employee.fullName,
                            style: theme.textTheme.headlineSmall,
                          ),
                          Text(
                            employee.email,
                            style: theme.textTheme.bodyMedium?.copyWith(
                              color: theme.colorScheme.onSurfaceVariant,
                            ),
                          ),
                        ],
                      ),
                    ),
                    StatusBadge(status: employee.status),
                  ],
                ),
                const Divider(height: 28),
                Wrap(
                  spacing: 16,
                  runSpacing: 8,
                  children: [
                    if (employee.jobTitle != null &&
                        employee.jobTitle!.isNotEmpty)
                      Chip(
                        avatar: const Icon(Icons.work_outline, size: 16),
                        label: Text(employee.jobTitle!),
                      ),
                    if (employee.department != null &&
                        employee.department!.isNotEmpty)
                      Chip(
                        avatar: const Icon(Icons.apartment_outlined, size: 16),
                        label: Text('Dept: ${employee.department!}'),
                      ),
                    if (employee.githubUsername != null &&
                        employee.githubUsername!.isNotEmpty)
                      Chip(
                        avatar: const Icon(Icons.code, size: 16),
                        label: Text('@${employee.githubUsername!}'),
                      ),
                  ],
                ),
                if (canMutate) ...[
                  const SizedBox(height: 16),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      if (employee.status == 'UNINVITED' && onInvite != null)
                        FilledButton.icon(
                          key: const Key('employee_invite_button'),
                          onPressed: busy ? null : onInvite,
                          icon: const Icon(Icons.mail_outline),
                          label: const Text('Send Invite'),
                        ),
                      if (onEdit != null)
                        OutlinedButton.icon(
                          key: const Key('employee_edit_button'),
                          onPressed: busy ? null : onEdit,
                          icon: const Icon(Icons.edit_outlined),
                          label: const Text('Edit'),
                        ),
                      if (!isSelf &&
                          (employee.status == 'ACTIVE' ||
                              employee.status == 'INVITED') &&
                          onSuspend != null)
                        OutlinedButton.icon(
                          key: const Key('employee_suspend_button'),
                          onPressed: busy ? null : onSuspend,
                          icon: const Icon(Icons.pause_circle_outline),
                          label: const Text('Suspend'),
                        ),
                      if (!isSelf &&
                          employee.status == 'SUSPENDED' &&
                          onReactivate != null)
                        FilledButton.tonalIcon(
                          key: const Key('employee_reactivate_button'),
                          onPressed: busy ? null : onReactivate,
                          icon: const Icon(Icons.play_circle_outline),
                          label: const Text('Reactivate'),
                        ),
                      if (!isSelf && onMarkLeft != null)
                        OutlinedButton.icon(
                          key: const Key('employee_leave_button'),
                          onPressed: busy ? null : onMarkLeft,
                          icon: Icon(
                            Icons.person_off_outlined,
                            color: theme.colorScheme.error,
                          ),
                          label: Text(
                            'Mark Left',
                            style: TextStyle(color: theme.colorScheme.error),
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
                  'Team Assignments (${employee.teams.length})',
                  style: theme.textTheme.titleMedium,
                ),
                const SizedBox(height: 12),
                if (employee.teams.isEmpty)
                  Text(
                    'Not assigned to any active teams.',
                    style: theme.textTheme.bodyMedium?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                  )
                else
                  ...employee.teams.map(
                    (t) => ListTile(
                      contentPadding: EdgeInsets.zero,
                      leading: const Icon(Icons.groups_outlined),
                      title: Text(t.teamName),
                      subtitle: Text('Slug: ${t.teamSlug}'),
                      trailing: RoleBadge(role: t.role),
                      onTap: onOpenTeam == null
                          ? null
                          : () => onOpenTeam!(t.teamId),
                    ),
                  ),
              ],
            ),
          ),
        ),
      ],
    );
  }
}
