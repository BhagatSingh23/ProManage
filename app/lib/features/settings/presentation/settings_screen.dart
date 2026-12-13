import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_controller.dart';
import 'package:promanage_app/features/notifications/presentation/notification_permission_controller.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';
import 'package:promanage_app/features/settings/data/admin_api.dart';

class SettingsScreen extends ConsumerWidget {
  final int initialTab;

  const SettingsScreen({super.key, this.initialTab = 0});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final user = ref.watch(authControllerProvider).user;
    final isPm = user?.isPm == true;
    final tabCount = isPm ? 4 : 1;
    final safeInitial = initialTab.clamp(0, tabCount - 1);

    return DefaultTabController(
      length: tabCount,
      initialIndex: safeInitial,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('Settings'),
          bottom: TabBar(
            isScrollable: true,
            tabs: [
              const Tab(text: 'User Settings'),
              if (isPm) const Tab(text: 'Project Settings'),
              if (isPm) const Tab(text: 'Audit Viewer'),
              if (isPm) const Tab(text: 'DLQ Console'),
            ],
          ),
        ),
        body: TabBarView(
          children: [
            const _UserSettingsTab(),
            if (isPm) const _ProjectSettingsTab(),
            if (isPm) const _AuditViewerTab(),
            if (isPm) const _DlqConsoleTab(),
          ],
        ),
      ),
    );
  }
}

class _UserSettingsTab extends ConsumerWidget {
  const _UserSettingsTab();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final user = ref.watch(authControllerProvider).user;
    final themeMode = ref.watch(themeModeProvider);

    return ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Card(
          child: ListTile(
            leading: const Icon(Icons.person_outline),
            title: Text(user?.email ?? 'Unknown user'),
            subtitle: Text('Role: ${user?.globalRole ?? 'EMPLOYEE'}'),
          ),
        ),
        const SizedBox(height: 12),
        Card(
          child: SwitchListTile(
            secondary: const Icon(Icons.brightness_6_outlined),
            title: const Text('Dark Theme'),
            value: themeMode == ThemeMode.dark,
            onChanged: (_) => ref.read(themeModeProvider.notifier).toggle(),
          ),
        ),
        const SizedBox(height: 12),
        const _NotificationSettingsCard(),
        const SizedBox(height: 12),
        Card(
          child: ListTile(
            key: const Key('settings_change_password_tile'),
            leading: const Icon(Icons.password_outlined),
            title: const Text('Change Password'),
            subtitle: const Text(
              'Update your password and sign out active sessions.',
            ),
            trailing: const Icon(Icons.chevron_right),
            onTap: () => _showChangePasswordDialog(context, ref),
          ),
        ),
        const SizedBox(height: 12),
        Card(
          child: ListTile(
            key: const Key('settings_logout_all_tile'),
            leading: const Icon(Icons.logout),
            title: const Text('Sign Out Everywhere'),
            subtitle: const Text(
              'Revoke all refresh tokens across all devices.',
            ),
            onTap: () => _confirmLogoutAll(context, ref),
          ),
        ),
      ],
    );
  }

  Future<void> _showChangePasswordDialog(
    BuildContext context,
    WidgetRef ref,
  ) async {
    final currentCtrl = TextEditingController();
    final nextCtrl = TextEditingController();
    String? error;
    var saving = false;

    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setState) => AlertDialog(
          title: const Text('Change Password'),
          content: SizedBox(
            width: 360,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (error != null) ...[
                  Text(
                    error!,
                    style: TextStyle(color: Theme.of(ctx).colorScheme.error),
                  ),
                  const SizedBox(height: 8),
                ],
                TextField(
                  key: const Key('change_pw_current_field'),
                  controller: currentCtrl,
                  obscureText: true,
                  decoration: const InputDecoration(
                    labelText: 'Current password',
                  ),
                ),
                const SizedBox(height: 12),
                TextField(
                  key: const Key('change_pw_new_field'),
                  controller: nextCtrl,
                  obscureText: true,
                  decoration: const InputDecoration(
                    labelText: 'New password (min 8 chars)',
                  ),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: saving ? null : () => Navigator.of(ctx).pop(),
              child: const Text('Cancel'),
            ),
            FilledButton(
              key: const Key('change_pw_submit_btn'),
              onPressed: saving
                  ? null
                  : () async {
                      if (nextCtrl.text.length < 8) {
                        setState(
                          () => error =
                              'New password must be at least 8 characters.',
                        );
                        return;
                      }
                      setState(() {
                        saving = true;
                        error = null;
                      });
                      try {
                        final msg = await ref
                            .read(authApiProvider)
                            .changePassword(
                              currentPassword: currentCtrl.text,
                              newPassword: nextCtrl.text,
                            );
                        if (ctx.mounted) Navigator.of(ctx).pop();
                        if (context.mounted) {
                          ScaffoldMessenger.of(context)
                              .showSnackBar(SnackBar(content: Text(msg)));
                        }
                        await ref
                            .read(authControllerProvider.notifier)
                            .logout();
                      } on ApiException catch (e) {
                        setState(() {
                          saving = false;
                          error = e.detail;
                        });
                      } catch (e) {
                        setState(() {
                          saving = false;
                          error = e.toString();
                        });
                      }
                    },
              child: const Text('Update'),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _confirmLogoutAll(BuildContext context, WidgetRef ref) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Sign Out Everywhere'),
        content: const Text(
          'This will revoke all active sessions on all devices. Continue?',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            key: const Key('logout_all_confirm_btn'),
            onPressed: () => Navigator.of(ctx).pop(true),
            child: const Text('Sign Out Everywhere'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      await ref.read(authApiProvider).logoutAll();
      await ref.read(authControllerProvider.notifier).logout();
    } on ApiException catch (e) {
      if (context.mounted) {
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text(e.detail)));
      }
    }
  }
}

/// Steps the user must take in this system to allow alerts.
String _allowAlertsHint() {
  switch (defaultTargetPlatform) {
    case TargetPlatform.macOS:
      return 'Open System Settings, go to Notifications, select ProManage '
          'and allow alerts. Then press "Ask again".';
    case TargetPlatform.windows:
      return 'Open Settings, go to System, then Notifications, and turn on '
          'notifications for ProManage. Then press "Ask again".';
    case TargetPlatform.linux:
      return 'Open your system notification settings and allow alerts for '
          'ProManage. Then press "Ask again".';
    case TargetPlatform.android:
      return 'Open Settings, go to Apps, then ProManage, then Notifications, '
          'and allow alerts. Then press "Ask again".';
    case TargetPlatform.iOS:
    case TargetPlatform.fuchsia:
      return 'Open Settings, go to Notifications, select ProManage and allow '
          'alerts. Then press "Ask again".';
  }
}

/// Switch for desktop alerts, plus the operating system permission state.
class _NotificationSettingsCard extends ConsumerStatefulWidget {
  const _NotificationSettingsCard();

  @override
  ConsumerState<_NotificationSettingsCard> createState() =>
      _NotificationSettingsCardState();
}

class _NotificationSettingsCardState
    extends ConsumerState<_NotificationSettingsCard> {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      ref.read(notificationPermissionProvider.notifier).refreshPermission();
    });
  }

  @override
  Widget build(BuildContext context) {
    final alerts = ref.watch(notificationPermissionProvider);
    final permissions = ref.read(notificationPermissionProvider.notifier);
    final blocked =
        alerts.enabled && alerts.permissionChecked && !alerts.granted;

    return Card(
      child: Column(
        children: [
          SwitchListTile(
            key: const Key('settings_alerts_switch'),
            secondary: const Icon(Icons.notifications_active_outlined),
            title: const Text('Desktop alerts'),
            subtitle: Text(
              !alerts.enabled
                  ? 'Alerts are off on this device.'
                  : blocked
                  ? 'This device blocks alerts for ProManage.'
                  : 'ProManage shows alerts on this device.',
            ),
            value: alerts.enabled,
            onChanged: alerts.busy ? null : permissions.setEnabled,
          ),
          if (blocked)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      _allowAlertsHint(),
                      key: const Key('settings_alerts_blocked_text'),
                      style: Theme.of(context).textTheme.bodySmall,
                    ),
                  ),
                  TextButton(
                    key: const Key('settings_alerts_permission_button'),
                    onPressed: () => permissions.request(),
                    child: const Text('Ask again'),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

class _ProjectSettingsTab extends ConsumerStatefulWidget {
  const _ProjectSettingsTab();

  @override
  ConsumerState<_ProjectSettingsTab> createState() =>
      _ProjectSettingsTabState();
}

class _ProjectSettingsTabState extends ConsumerState<_ProjectSettingsTab> {
  final _formKey = GlobalKey<FormState>();
  final _nameCtrl = TextEditingController();
  final _descCtrl = TextEditingController();
  String? _loadedProjectId;
  bool _saving = false;
  String? _error;
  String? _success;

  @override
  void dispose() {
    _nameCtrl.dispose();
    _descCtrl.dispose();
    super.dispose();
  }

  void _syncFrom(ProjectSummary project) {
    if (_loadedProjectId == project.id) return;
    _loadedProjectId = project.id;
    _nameCtrl.text = project.name;
    _descCtrl.text = project.description ?? '';
  }

  Future<void> _save() async {
    if (!(_formKey.currentState?.validate() ?? false)) return;
    setState(() {
      _saving = true;
      _error = null;
      _success = null;
    });
    final description = _descCtrl.text.trim();
    try {
      await ref
          .read(currentProjectProvider.notifier)
          .updateProject(
            name: _nameCtrl.text.trim(),
            description: description,
            clearDescription: description.isEmpty,
          );
      ref.invalidate(dashboardSummaryProvider);
      if (mounted) {
        setState(() => _success = 'Project settings saved.');
      }
    } on ApiException catch (e) {
      if (mounted) {
        setState(() => _error = e.displayMessage);
      }
    } catch (_) {
      if (mounted) {
        setState(() => _error = 'Could not save project settings.');
      }
    } finally {
      if (mounted) {
        setState(() => _saving = false);
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final projectAsync = ref.watch(currentProjectProvider);

    return projectAsync.when(
      loading: () => const LoadingStateView(message: 'Loading project...'),
      error: (err, _) => ErrorStateView(
        message: err is ApiException ? err.displayMessage : err.toString(),
        onRetry: () => ref.read(currentProjectProvider.notifier).reload(),
      ),
      data: (project) {
        if (project == null) {
          return const EmptyStateView(
            icon: Icons.folder_off_outlined,
            title: 'No project yet',
            subtitle: 'Create the project from the Projects screen first.',
          );
        }
        _syncFrom(project);
        return Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 880),
            child: ListView(
              padding: const EdgeInsets.all(20),
              children: [
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(20),
                    child: Form(
                      key: _formKey,
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        children: [
                          Text(
                            'Project Settings',
                            style: Theme.of(context).textTheme.titleMedium,
                          ),
                          const SizedBox(height: 4),
                          Text(
                            'Slug: ${project.slug} (cannot be changed)',
                            style: Theme.of(context).textTheme.bodySmall,
                          ),
                          const SizedBox(height: 16),
                          if (_error != null) ...[
                            InlineErrorBanner(message: _error!),
                            const SizedBox(height: 12),
                          ],
                          if (_success != null) ...[
                            Container(
                              key: const Key('project_settings_success'),
                              padding: const EdgeInsets.all(12),
                              decoration: BoxDecoration(
                                color: Theme.of(context)
                                    .colorScheme
                                    .primaryContainer,
                                borderRadius: BorderRadius.circular(8),
                              ),
                              child: Text(_success!),
                            ),
                            const SizedBox(height: 12),
                          ],
                          TextFormField(
                            key: const Key('project_settings_name_field'),
                            controller: _nameCtrl,
                            decoration: const InputDecoration(
                              labelText: 'Project Name',
                            ),
                            validator: (v) {
                              final value = v?.trim() ?? '';
                              if (value.isEmpty) {
                                return 'Project name is required';
                              }
                              if (value.length > 150) {
                                return 'Project name must be 1 to 150 characters';
                              }
                              return null;
                            },
                          ),
                          const SizedBox(height: 12),
                          TextFormField(
                            key: const Key(
                              'project_settings_description_field',
                            ),
                            controller: _descCtrl,
                            maxLines: 3,
                            maxLength: 2000,
                            decoration: const InputDecoration(
                              labelText: 'Description (optional)',
                            ),
                          ),
                          const SizedBox(height: 8),
                          Align(
                            alignment: Alignment.centerRight,
                            child: FilledButton(
                              key: const Key('project_settings_save_button'),
                              onPressed: _saving ? null : _save,
                              child: _saving
                                  ? const SizedBox(
                                      height: 18,
                                      width: 18,
                                      child: CircularProgressIndicator(
                                        strokeWidth: 2,
                                      ),
                                    )
                                  : const Text('Save Changes'),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 12),
                Card(
                  child: ListTile(
                    leading: const Icon(Icons.account_tree_outlined),
                    title: const Text('PM Ownership & Hierarchy'),
                    subtitle: const Text(
                      'Manage project teams and atomic PM transfer.',
                    ),
                    trailing: OutlinedButton(
                      onPressed: () => context.go('/hierarchy'),
                      child: const Text('Open Hierarchy'),
                    ),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

class _AuditViewerTab extends ConsumerStatefulWidget {
  const _AuditViewerTab();

  @override
  ConsumerState<_AuditViewerTab> createState() => _AuditViewerTabState();
}

class _AuditViewerTabState extends ConsumerState<_AuditViewerTab> {
  final TextEditingController _actionCtrl = TextEditingController();
  final TextEditingController _targetCtrl = TextEditingController();
  final TextEditingController _actorEmailCtrl = TextEditingController();
  final TextEditingController _targetIdCtrl = TextEditingController();
  int _page = 0;
  AuditLogPage? _data;
  bool _loading = true;
  String? _error;

  @override
  void initState() {
    super.initState();
    Future.microtask(_load);
  }

  @override
  void dispose() {
    _actionCtrl.dispose();
    _targetCtrl.dispose();
    _actorEmailCtrl.dispose();
    _targetIdCtrl.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final res = await ref
          .read(adminApiProvider)
          .listAuditLogs(
            action: _actionCtrl.text.trim(),
            targetType: _targetCtrl.text.trim(),
            targetId: _targetIdCtrl.text.trim(),
            actorEmail: _actorEmailCtrl.text.trim(),
            page: _page,
          );
      if (mounted) {
        setState(() {
          _data = res;
          _loading = false;
        });
      }
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _error = e.displayMessage;
          _loading = false;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _error = 'Could not load the audit log. $e';
          _loading = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.all(16),
          child: Wrap(
            spacing: 8,
            runSpacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              SizedBox(
                width: 170,
                child: TextField(
                  controller: _actionCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Action filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              SizedBox(
                width: 170,
                child: TextField(
                  controller: _targetCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Target type filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              SizedBox(
                width: 190,
                child: TextField(
                  key: const Key('audit_actor_email_filter'),
                  controller: _actorEmailCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Actor email filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              SizedBox(
                width: 190,
                child: TextField(
                  key: const Key('audit_target_id_filter'),
                  controller: _targetIdCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Target ID filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              FilledButton(
                onPressed: () {
                  _page = 0;
                  _load();
                },
                child: const Text('Apply'),
              ),
            ],
          ),
        ),
        Expanded(
          child: _loading
              ? const LoadingStateView(message: 'Loading audit logs...')
              : _error != null
              ? ErrorStateView(message: _error!, onRetry: _load)
              : (_data == null || _data!.items.isEmpty)
              ? const EmptyStateView(
                  icon: Icons.history,
                  title: 'No audit logs',
                  subtitle: 'No audit entries match the current filter.',
                )
              : Column(
                  children: [
                    Expanded(
                      child: ListView.separated(
                        padding: const EdgeInsets.symmetric(horizontal: 16),
                        itemCount: _data!.items.length,
                        separatorBuilder: (_, _) => const SizedBox(height: 6),
                        itemBuilder: (context, i) {
                          final entry = _data!.items[i];
                          return Card(
                            child: ListTile(
                              title: Text(
                                '${entry.action} (${entry.targetType})',
                              ),
                              subtitle: Text(
                                '${entry.actorEmail ?? 'system'} • ${entry.targetId}'
                                '${entry.metadata.isNotEmpty ? ' • ${entry.metadata}' : ''}',
                                maxLines: 2,
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                          );
                        },
                      ),
                    ),
                    Padding(
                      padding: const EdgeInsets.all(12),
                      child: Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          TextButton(
                            onPressed: _page > 0
                                ? () {
                                    _page--;
                                    _load();
                                  }
                                : null,
                            child: const Text('Previous'),
                          ),
                          Text(
                            'Page ${_page + 1} of ${_data!.totalPages == 0 ? 1 : _data!.totalPages}',
                          ),
                          TextButton(
                            onPressed: _page + 1 < _data!.totalPages
                                ? () {
                                    _page++;
                                    _load();
                                  }
                                : null,
                            child: const Text('Next'),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
        ),
      ],
    );
  }
}

class _DlqConsoleTab extends ConsumerStatefulWidget {
  const _DlqConsoleTab();

  @override
  ConsumerState<_DlqConsoleTab> createState() => _DlqConsoleTabState();
}

class _DlqConsoleTabState extends ConsumerState<_DlqConsoleTab> {
  DlqSummary? _summary;
  List<DeadOutboxEntry> _items = const [];
  bool _loading = true;
  String? _error;
  String? _actionError;

  @override
  void initState() {
    super.initState();
    Future.microtask(_load);
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final api = ref.read(adminApiProvider);
      final summary = await api.getDlqSummary();
      final items = await api.listDeadOutbox();
      if (mounted) {
        setState(() {
          _summary = summary;
          _items = items;
          _loading = false;
        });
      }
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _error = e.displayMessage;
          _loading = false;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _error = 'Could not load the DLQ console. $e';
          _loading = false;
        });
      }
    }
  }

  Future<void> _confirmAndRetry(DeadOutboxEntry entry) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Retry DEAD Outbox Event'),
        content: Text(
          'Retry ${entry.eventType} (${entry.aggregateType}/${entry.aggregateId})? '
          'Consumers remain idempotent.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(ctx).pop(true),
            child: const Text('Retry'),
          ),
        ],
      ),
    );
    if (confirmed == true) {
      setState(() => _actionError = null);
      try {
        await ref.read(adminApiProvider).retryDeadEvent(entry.id);
        await _load();
      } on ApiException catch (e) {
        if (mounted) {
          setState(() => _actionError = e.detail);
        }
      } catch (e) {
        if (mounted) {
          setState(() => _actionError = e.toString());
        }
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const LoadingStateView(message: 'Loading DLQ console...');
    }
    if (_error != null) {
      return ErrorStateView(message: _error!, onRetry: _load);
    }
    return Column(
      children: [
        if (_actionError != null)
          MaterialBanner(
            backgroundColor: Theme.of(context).colorScheme.errorContainer,
            content: Text(_actionError!),
            actions: [
              TextButton(
                onPressed: () => setState(() => _actionError = null),
                child: const Text('Dismiss'),
              ),
            ],
          ),
        if (_summary != null)
          Padding(
            padding: const EdgeInsets.all(16),
            child: Card(
              child: ListTile(
                leading: const Icon(Icons.warning_amber_outlined),
                title: Text(
                  'Postgres DEAD: ${_summary!.deadPostgresCount} • '
                  'Redis DLQ (${_summary!.dlqStreamKey}): ${_summary!.dlqStreamLength}',
                ),
                subtitle: Text(_summary!.dlqStreamNote ?? ''),
                trailing: IconButton(
                  tooltip: 'Refresh DLQ',
                  icon: const Icon(Icons.refresh),
                  onPressed: _load,
                ),
              ),
            ),
          ),
        Expanded(
          child: _items.isEmpty
              ? const EmptyStateView(
                  icon: Icons.check_circle_outline,
                  title: 'No DEAD outbox events',
                  subtitle: 'All outbox events have been processed.',
                )
              : ListView.separated(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  itemCount: _items.length,
                  separatorBuilder: (_, _) => const SizedBox(height: 8),
                  itemBuilder: (context, i) {
                    final item = _items[i];
                    return Card(
                      child: ListTile(
                        title: Text(
                          '${item.eventType} (${item.attempts}/${item.maxAttempts})',
                        ),
                        subtitle: Text(item.lastError ?? 'No error message'),
                        trailing: OutlinedButton(
                          onPressed: () => _confirmAndRetry(item),
                          child: const Text('Retry'),
                        ),
                      ),
                    );
                  },
                ),
        ),
      ],
    );
  }
}
