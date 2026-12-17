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
import 'package:promanage_app/features/employees/presentation/employee_detail_screen.dart';

class EmployeesScreen extends ConsumerStatefulWidget {
  const EmployeesScreen({super.key});

  @override
  ConsumerState<EmployeesScreen> createState() => _EmployeesScreenState();
}

class _EmployeesScreenState extends ConsumerState<EmployeesScreen> {
  final _searchCtrl = TextEditingController();
  String? _bannerError;

  @override
  void dispose() {
    _searchCtrl.dispose();
    super.dispose();
  }

  Future<void> _openCreateDialog() async {
    final formKey = GlobalKey<FormState>();
    final emailCtrl = TextEditingController();
    final nameCtrl = TextEditingController();
    final titleCtrl = TextEditingController();
    final deptCtrl = TextEditingController();
    final ghCtrl = TextEditingController();
    var sendInviteNow = false;
    var submitting = false;
    String? dialogError;

    await showDialog<void>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Add Employee'),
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
                      key: const Key('create_employee_email_field'),
                      controller: emailCtrl,
                      decoration: const InputDecoration(
                        labelText: 'Email',
                        hintText: 'alice@promanage.local',
                      ),
                      validator: (v) {
                        final s = v?.trim() ?? '';
                        if (s.isEmpty || !s.contains('@')) {
                          return 'Valid email is required';
                        }
                        return null;
                      },
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_employee_name_field'),
                      controller: nameCtrl,
                      decoration: const InputDecoration(labelText: 'Full Name'),
                      validator: (v) => (v == null || v.trim().isEmpty)
                          ? 'Full name is required'
                          : null,
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_employee_title_field'),
                      controller: titleCtrl,
                      decoration: const InputDecoration(
                        labelText: 'Job Title (optional)',
                      ),
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_employee_dept_field'),
                      controller: deptCtrl,
                      decoration: const InputDecoration(
                        labelText: 'Department (optional)',
                      ),
                    ),
                    const SizedBox(height: 10),
                    TextFormField(
                      key: const Key('create_employee_github_field'),
                      controller: ghCtrl,
                      decoration: const InputDecoration(
                        labelText: 'GitHub Username (optional)',
                      ),
                    ),
                    const SizedBox(height: 8),
                    SwitchListTile(
                      key: const Key('create_employee_invite_switch'),
                      contentPadding: EdgeInsets.zero,
                      title: const Text('Send activation invite immediately'),
                      value: sendInviteNow,
                      onChanged: (v) =>
                          setDialogState(() => sendInviteNow = v),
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
              key: const Key('create_employee_submit_button'),
              onPressed: submitting
                  ? null
                  : () async {
                      if (!(formKey.currentState?.validate() ?? false)) return;
                      setDialogState(() {
                        submitting = true;
                        dialogError = null;
                      });
                      try {
                        final api = ref.read(employeeApiProvider);
                        if (sendInviteNow) {
                          await api.createAndInviteEmployee(
                            email: emailCtrl.text,
                            fullName: nameCtrl.text,
                            jobTitle: titleCtrl.text,
                            department: deptCtrl.text,
                            githubUsername: ghCtrl.text,
                          );
                        } else {
                          await api.createEmployee(
                            email: emailCtrl.text,
                            fullName: nameCtrl.text,
                            jobTitle: titleCtrl.text,
                            department: deptCtrl.text,
                            githubUsername: ghCtrl.text,
                          );
                        }
                        ref.invalidate(employeeDirectoryProvider);
                        ref.invalidate(employeesPagedProvider);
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
                          dialogError = 'Failed to create employee.';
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

  Future<void> _runRowAction(Future<void> Function() action) async {
    setState(() => _bannerError = null);
    try {
      await action();
      ref.invalidate(employeeDirectoryProvider);
      ref.invalidate(employeesPagedProvider);
    } on ApiException catch (e) {
      if (mounted) {
        setState(() => _bannerError = e.displayMessage);
      }
    } catch (_) {
      if (mounted) {
        setState(() => _bannerError = 'Action failed.');
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final user = ref.watch(authControllerProvider).user;
    if (user?.isPm != true) {
      return _NonPmSelfEmployeeView(userId: user?.id);
    }

    final filter = ref.watch(employeeFilterProvider);
    final dirAsync = ref.watch(employeesPagedProvider);
    final isNarrow = MediaQuery.sizeOf(context).width < 600;

    return Scaffold(
      appBar: AppBar(
        title: const Text('Employees'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () {
              ref.invalidate(employeeDirectoryProvider);
              ref.invalidate(employeesPagedProvider);
            },
            icon: const Icon(Icons.refresh),
          ),
          if (!isNarrow) ...[
            const SizedBox(width: 4),
            FilledButton.icon(
              key: const Key('employees_add_button'),
              onPressed: _openCreateDialog,
              icon: const Icon(Icons.person_add_outlined),
              label: const Text('Add Employee'),
            ),
            const SizedBox(width: 16),
          ] else
            const SizedBox(width: 4),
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
                child: Align(
                  alignment: Alignment.centerLeft,
                  child: FilledButton.icon(
                    key: const Key('employees_add_button'),
                    onPressed: _openCreateDialog,
                    icon: const Icon(Icons.person_add_outlined),
                    label: const Text('Add Employee'),
                  ),
                ),
              ),
            if (_bannerError != null)
              InlineErrorBanner(
                message: _bannerError!,
                onDismiss: () => setState(() => _bannerError = null),
              ),
            Wrap(
              spacing: 12,
              runSpacing: 12,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                SizedBox(
                  width: 300,
                  child: TextField(
                    key: const Key('employees_search_field'),
                    controller: _searchCtrl,
                    decoration: InputDecoration(
                      labelText: 'Search employees',
                      prefixIcon: const Icon(Icons.search),
                      suffixIcon: _searchCtrl.text.isNotEmpty
                          ? IconButton(
                              icon: const Icon(Icons.clear),
                              onPressed: () {
                                _searchCtrl.clear();
                                ref
                                    .read(employeeFilterProvider.notifier)
                                    .setQuery('');
                              },
                            )
                          : null,
                    ),
                    onSubmitted: (v) =>
                        ref.read(employeeFilterProvider.notifier).setQuery(v),
                    onChanged: (v) =>
                        ref.read(employeeFilterProvider.notifier).setQuery(v),
                  ),
                ),
                DropdownButton<String?>(
                  key: const Key('employees_status_filter'),
                  value: filter.status,
                  hint: const Text('All statuses'),
                  items: const [
                    DropdownMenuItem(value: null, child: Text('All statuses')),
                    DropdownMenuItem(
                      value: 'UNINVITED',
                      child: Text('UNINVITED'),
                    ),
                    DropdownMenuItem(value: 'INVITED', child: Text('INVITED')),
                    DropdownMenuItem(value: 'ACTIVE', child: Text('ACTIVE')),
                    DropdownMenuItem(
                      value: 'SUSPENDED',
                      child: Text('SUSPENDED'),
                    ),
                    DropdownMenuItem(value: 'LEFT', child: Text('LEFT')),
                  ],
                  onChanged: (v) =>
                      ref.read(employeeFilterProvider.notifier).setStatus(v),
                ),
              ],
            ),
            const SizedBox(height: 16),
            Expanded(
              child: dirAsync.when(
                loading: () =>
                    const LoadingStateView(message: 'Loading employees...'),
                error: (err, _) => ErrorStateView(
                  message: err is ApiException
                      ? err.displayMessage
                      : err.toString(),
                  onRetry: () {
                    ref.invalidate(employeeDirectoryProvider);
                    ref.invalidate(employeesPagedProvider);
                  },
                ),
                data: (paged) {
                  final employees = paged.items;
                  if (employees.isEmpty) {
                    return EmptyStateView(
                      icon: Icons.badge_outlined,
                      title: 'No Employees Found',
                      subtitle:
                          'Add an employee record or adjust your search filters.',
                      action: FilledButton.icon(
                        onPressed: _openCreateDialog,
                        icon: const Icon(Icons.person_add_outlined),
                        label: const Text('Add Employee'),
                      ),
                    );
                  }
                  final extraRow = (paged.hasMore || paged.loadMoreError != null)
                      ? 1
                      : 0;
                  return ListView.separated(
                    itemCount: employees.length + extraRow,
                    separatorBuilder: (_, _) => const SizedBox(height: 8),
                    itemBuilder: (context, idx) {
                      if (idx >= employees.length) {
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
                                  key: const Key('employees_load_more_button'),
                                  onPressed: paged.isLoadingMore
                                      ? null
                                      : () => ref
                                            .read(
                                              employeesPagedProvider.notifier,
                                            )
                                            .loadMore(),
                                  child: Text(
                                    paged.isLoadingMore
                                        ? 'Loading...'
                                        : 'Load more (${employees.length} of ${paged.totalElements})',
                                  ),
                                ),
                              ],
                            ),
                          ),
                        );
                      }
                      final emp = employees[idx];
                      return _EmployeeTile(
                        employee: emp,
                        isSelf: emp.userId == user?.id,
                        onTap: () => context.go('/employees/${emp.id}'),
                        onInvite: emp.status == 'UNINVITED'
                            ? () => _runRowAction(
                                () => ref
                                    .read(employeeApiProvider)
                                    .inviteEmployee(emp.id),
                              )
                            : null,
                        onLeave: emp.status != 'LEFT' && emp.userId != user?.id
                            ? () => _runRowAction(
                                () => ref
                                    .read(employeeApiProvider)
                                    .markEmployeeLeft(emp.id),
                              )
                            : null,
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

class _EmployeeTile extends StatelessWidget {
  final EmployeeSummary employee;
  final bool isSelf;
  final VoidCallback onTap;
  final VoidCallback? onInvite;
  final VoidCallback? onLeave;

  const _EmployeeTile({
    required this.employee,
    required this.isSelf,
    required this.onTap,
    this.onInvite,
    this.onLeave,
  });

  @override
  Widget build(BuildContext context) {
    final subtitleParts = <String>[
      employee.email,
      if (employee.jobTitle?.isNotEmpty == true) employee.jobTitle!,
      if (employee.department?.isNotEmpty == true) employee.department!,
      if (employee.githubUsername?.isNotEmpty == true)
        '@${employee.githubUsername!}',
    ];

    return Card(
      child: ListTile(
        key: Key('employee_row_${employee.id}'),
        leading: CircleAvatar(
          child: Text(
            employee.fullName.isNotEmpty
                ? employee.fullName[0].toUpperCase()
                : '?',
          ),
        ),
        title: Row(
          children: [
            Flexible(child: Text(employee.fullName)),
            const SizedBox(width: 8),
            StatusBadge(status: employee.status),
          ],
        ),
        subtitle: Text(subtitleParts.join(' · ')),
        trailing: Wrap(
          spacing: 8,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            if (onInvite != null)
              FilledButton.tonal(
                key: Key('invite_employee_${employee.id}'),
                onPressed: onInvite,
                child: const Text('Invite'),
              ),
            if (onLeave != null)
              IconButton(
                key: Key('leave_employee_${employee.id}'),
                tooltip: 'Mark Left',
                onPressed: onLeave,
                icon: const Icon(Icons.person_off_outlined),
              ),
            const Icon(Icons.chevron_right),
          ],
        ),
        onTap: onTap,
      ),
    );
  }
}

class _NonPmSelfEmployeeView extends ConsumerWidget {
  final String? userId;

  const _NonPmSelfEmployeeView({required this.userId});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final myEmpAsync = ref.watch(myEmployeeProvider);

    return Scaffold(
      appBar: AppBar(
        title: const Text('My Employee Profile'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () => ref.invalidate(myEmployeeProvider),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: myEmpAsync.when(
        loading: () =>
            const LoadingStateView(message: 'Loading your profile...'),
        error: (err, _) => ErrorStateView(
          message: err is ApiException ? err.displayMessage : err.toString(),
          onRetry: () => ref.invalidate(myEmployeeProvider),
        ),
        data: (emp) {
          if (emp == null) {
            return const EmptyStateView(
              icon: Icons.badge_outlined,
              title: 'No Employee Profile',
              subtitle:
                  'Your account is not linked to an employee profile yet.',
            );
          }
          return EmployeeProfileContent(
            employee: emp,
            isPm: false,
            currentUserId: userId,
            onOpenTeam: (teamId) => context.go('/teams/$teamId'),
          );
        },
      ),
    );
  }
}
