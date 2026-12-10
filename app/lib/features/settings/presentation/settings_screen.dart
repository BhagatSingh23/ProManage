import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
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
      ],
    );
  }
}

class _ProjectSettingsTab extends StatelessWidget {
  const _ProjectSettingsTab();

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Card(
          child: ListTile(
            leading: const Icon(Icons.account_tree_outlined),
            title: const Text('PM Ownership & Hierarchy'),
            subtitle: const Text('Manage project teams and atomic PM transfer.'),
            trailing: OutlinedButton(
              onPressed: () => context.go('/hierarchy'),
              child: const Text('Open Hierarchy'),
            ),
          ),
        ),
      ],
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
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final res = await ref.read(adminApiProvider).listAuditLogs(
            action: _actionCtrl.text.trim(),
            targetType: _targetCtrl.text.trim(),
            page: _page,
          );
      if (mounted) {
        setState(() {
          _data = res;
          _loading = false;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _error = e.toString();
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
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _actionCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Action filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: TextField(
                  controller: _targetCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Target type filter',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                ),
              ),
              const SizedBox(width: 8),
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
                              title: Text('${entry.action} (${entry.targetType})'),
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
                          Text('Page ${_page + 1} of ${_data!.totalPages == 0 ? 1 : _data!.totalPages}'),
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
    } catch (e) {
      if (mounted) {
        setState(() {
          _error = e.toString();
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
                        title: Text('${item.eventType} (${item.attempts}/${item.maxAttempts})'),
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
