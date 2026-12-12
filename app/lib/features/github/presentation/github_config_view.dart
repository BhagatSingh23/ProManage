import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/data/github_models.dart';
import 'package:promanage_app/features/github/presentation/github_controller.dart';
import 'package:promanage_app/features/github/presentation/github_mapping_editor.dart';

class GithubConfigView extends ConsumerStatefulWidget {
  const GithubConfigView({super.key});

  @override
  ConsumerState<GithubConfigView> createState() => _GithubConfigViewState();
}

class _GithubConfigViewState extends ConsumerState<GithubConfigView> {
  String? _selectedConnectionId;

  Future<void> _showSecretDialog(String secret) async {
    await showDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Webhook secret'),
        content: SizedBox(
          width: 460,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Copy this secret into GitHub now. It is shown only once.',
              ),
              const SizedBox(height: 12),
              SelectableText(
                secret,
                key: const Key('github_secret_value'),
                style: const TextStyle(fontFamily: 'monospace'),
              ),
            ],
          ),
        ),
        actions: [
          TextButton.icon(
            key: const Key('github_secret_copy'),
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: secret));
              if (dialogContext.mounted) {
                ScaffoldMessenger.of(dialogContext).showSnackBar(
                  const SnackBar(content: Text('Secret copied.')),
                );
              }
            },
            icon: const Icon(Icons.copy, size: 16),
            label: const Text('Copy'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text('Done'),
          ),
        ],
      ),
    );
  }

  Future<void> _createConnection() async {
    final formKey = GlobalKey<FormState>();
    final nameCtrl = TextEditingController();
    var notifyUnassigned = false;
    var submitting = false;
    String? error;

    await showDialog<void>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('New GitHub connection'),
          content: Form(
            key: formKey,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (error != null) InlineErrorBanner(message: error!),
                TextFormField(
                  key: const Key('github_connection_name'),
                  controller: nameCtrl,
                  decoration: const InputDecoration(labelText: 'Name'),
                  validator: (value) => (value == null || value.trim().isEmpty)
                      ? 'Name is required'
                      : null,
                ),
                SwitchListTile(
                  key: const Key('github_connection_notify'),
                  contentPadding: EdgeInsets.zero,
                  title: const Text('Store unmapped repository events'),
                  subtitle: const Text(
                    'Visible to the project manager in the Unassigned feed. Notifications arrive in Phase 5.',
                  ),
                  value: notifyUnassigned,
                  onChanged: (value) =>
                      setDialogState(() => notifyUnassigned = value),
                ),
              ],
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
              key: const Key('github_connection_create_submit'),
              onPressed: submitting
                  ? null
                  : () async {
                      if (!(formKey.currentState?.validate() ?? false)) return;
                      setDialogState(() {
                        submitting = true;
                        error = null;
                      });
                      try {
                        final created = await ref
                            .read(githubConnectionsProvider.notifier)
                            .create(
                              name: nameCtrl.text,
                              notifyUnassignedRepoEvents: notifyUnassigned,
                            );
                        if (dialogContext.mounted) {
                          Navigator.of(dialogContext).pop();
                        }
                        if (mounted) {
                          setState(() => _selectedConnectionId = created.connection.id);
                          await _showSecretDialog(created.secret);
                        }
                      } on ApiException catch (e) {
                        setDialogState(() {
                          submitting = false;
                          error = e.displayMessage;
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

  Future<void> _addRepository(String connectionId) async {
    final formKey = GlobalKey<FormState>();
    final idCtrl = TextEditingController();
    final nameCtrl = TextEditingController();
    var submitting = false;
    String? error;

    await showDialog<void>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Register repository'),
          content: Form(
            key: formKey,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (error != null) InlineErrorBanner(message: error!),
                TextFormField(
                  key: const Key('github_repo_id'),
                  controller: idCtrl,
                  decoration: const InputDecoration(
                    labelText: 'GitHub repository id',
                    hintText: '123456789',
                  ),
                  keyboardType: TextInputType.number,
                  validator: (value) {
                    final parsed = int.tryParse(value?.trim() ?? '');
                    if (parsed == null || parsed <= 0) {
                      return 'Numeric GitHub id is required';
                    }
                    return null;
                  },
                ),
                const SizedBox(height: 10),
                TextFormField(
                  key: const Key('github_repo_full_name'),
                  controller: nameCtrl,
                  decoration: const InputDecoration(
                    labelText: 'Full name',
                    hintText: 'acme/backend-api',
                  ),
                  validator: (value) {
                    final text = value?.trim() ?? '';
                    final pattern = RegExp(r'^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$');
                    if (!pattern.hasMatch(text)) {
                      return 'Use owner/repository';
                    }
                    return null;
                  },
                ),
              ],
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
              key: const Key('github_repo_create_submit'),
              onPressed: submitting
                  ? null
                  : () async {
                      if (!(formKey.currentState?.validate() ?? false)) return;
                      setDialogState(() {
                        submitting = true;
                        error = null;
                      });
                      try {
                        await ref
                            .read(githubApiProvider)
                            .addRepository(
                              connectionId,
                              githubRepoId: int.parse(idCtrl.text.trim()),
                              fullName: nameCtrl.text,
                            );
                        ref.invalidate(
                          githubRepositoriesProvider(connectionId),
                        );
                        if (dialogContext.mounted) {
                          Navigator.of(dialogContext).pop();
                        }
                      } on ApiException catch (e) {
                        setDialogState(() {
                          submitting = false;
                          error = e.displayMessage;
                        });
                      }
                    },
              child: const Text('Register'),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final connectionsAsync = ref.watch(githubConnectionsProvider);
    final theme = Theme.of(context);

    return connectionsAsync.when(
      loading: () => const LoadingStateView(message: 'Loading connections...'),
      error: (err, _) => ErrorStateView(
        message: err is ApiException ? err.displayMessage : err.toString(),
        onRetry: () => ref.read(githubConnectionsProvider.notifier).reload(),
      ),
      data: (connections) {
        final unreadable = connections
            .where((connection) => connection.secretUnreadable)
            .toList();
        return Column(
          children: [
            if (unreadable.isNotEmpty)
              Container(
                key: const Key('github_secret_unreadable_banner'),
                width: double.infinity,
                color: theme.colorScheme.errorContainer,
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Icon(
                      Icons.key_off,
                      color: theme.colorScheme.onErrorContainer,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        'GitHub secrets cannot be read: the encryption key does not match this '
                        'database. Webhooks are rejected for '
                        '${unreadable.map((c) => c.name).join(', ')}. '
                        'Rotate each secret to restore them.',
                        style: TextStyle(
                          color: theme.colorScheme.onErrorContainer,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      'Connections',
                      style: theme.textTheme.titleMedium,
                    ),
                  ),
                  FilledButton.icon(
                    key: const Key('github_connection_create'),
                    onPressed: _createConnection,
                    icon: const Icon(Icons.add, size: 18),
                    label: const Text('New connection'),
                  ),
                ],
              ),
            ),
            const Divider(height: 1),
            Expanded(
              child: connections.isEmpty
                  ? const EmptyStateView(
                      icon: Icons.link_off,
                      title: 'No GitHub connections',
                      subtitle:
                          'Create a connection, then copy its webhook URL and secret into GitHub.',
                    )
                  : ListView(
                      padding: const EdgeInsets.all(16),
                      children: [
                        for (final connection in connections)
                          _ConnectionCard(
                            connection: connection,
                            selected: connection.id == _selectedConnectionId,
                            onSelect: () => setState(
                              () => _selectedConnectionId =
                                  connection.id == _selectedConnectionId
                                  ? null
                                  : connection.id,
                            ),
                            onRotate: () async {
                              final messenger = ScaffoldMessenger.of(context);
                              try {
                                final secret = await ref
                                    .read(githubConnectionsProvider.notifier)
                                    .rotateSecret(connection.id);
                                if (mounted) await _showSecretDialog(secret);
                              } on ApiException catch (e) {
                                if (mounted) {
                                  messenger.showSnackBar(
                                    SnackBar(content: Text(e.displayMessage)),
                                  );
                                }
                              }
                            },
                            onToggleStatus: () async {
                              final messenger = ScaffoldMessenger.of(context);
                              try {
                                await ref
                                    .read(githubConnectionsProvider.notifier)
                                    .updateStatus(
                                      connection.id,
                                      connection.isActive
                                          ? 'DISABLED'
                                          : 'ACTIVE',
                                    );
                              } on ApiException catch (e) {
                                if (mounted) {
                                  messenger.showSnackBar(
                                    SnackBar(content: Text(e.displayMessage)),
                                  );
                                }
                              }
                            },
                            onDelete: () async {
                              final messenger = ScaffoldMessenger.of(context);
                              try {
                                await ref
                                    .read(githubConnectionsProvider.notifier)
                                    .delete(connection.id);
                              } on ApiException catch (e) {
                                if (mounted) {
                                  messenger.showSnackBar(
                                    SnackBar(content: Text(e.displayMessage)),
                                  );
                                }
                              }
                            },
                            onAddRepository: () => _addRepository(connection.id),
                          ),
                      ],
                    ),
            ),
          ],
        );
      },
    );
  }
}

class _ConnectionCard extends ConsumerWidget {
  final GithubConnection connection;
  final bool selected;
  final VoidCallback onSelect;
  final Future<void> Function() onRotate;
  final Future<void> Function() onToggleStatus;
  final Future<void> Function() onDelete;
  final VoidCallback onAddRepository;

  const _ConnectionCard({
    required this.connection,
    required this.selected,
    required this.onSelect,
    required this.onRotate,
    required this.onToggleStatus,
    required this.onDelete,
    required this.onAddRepository,
  });

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final theme = Theme.of(context);
    final repositoriesAsync = selected
        ? ref.watch(githubRepositoriesProvider(connection.id))
        : null;

    return Card(
      margin: const EdgeInsets.only(bottom: 12),
      child: Column(
        children: [
          ListTile(
            key: Key('github_connection_${connection.id}'),
            leading: Icon(
              connection.isActive ? Icons.link : Icons.link_off,
              color: connection.isActive
                  ? theme.colorScheme.primary
                  : theme.colorScheme.error,
            ),
            title: Text(connection.name),
            subtitle: Text(
              connection.secretUnreadable
                  ? '${connection.status} • secret unreadable • rotate the secret'
                  : '${connection.status} • ${connection.webhookPath}',
              overflow: TextOverflow.ellipsis,
            ),
            trailing: Icon(selected ? Icons.expand_less : Icons.expand_more),
            onTap: onSelect,
          ),
          if (selected)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Wrap(
                    spacing: 8,
                    runSpacing: 4,
                    children: [
                      OutlinedButton.icon(
                        key: const Key('github_connection_rotate'),
                        onPressed: onRotate,
                        icon: const Icon(Icons.key, size: 16),
                        label: const Text('Rotate secret'),
                      ),
                      OutlinedButton.icon(
                        key: const Key('github_connection_toggle'),
                        onPressed: onToggleStatus,
                        icon: Icon(
                          connection.isActive
                              ? Icons.pause_circle_outline
                              : Icons.play_circle_outline,
                          size: 16,
                        ),
                        label: Text(connection.isActive ? 'Disable' : 'Enable'),
                      ),
                      OutlinedButton.icon(
                        key: const Key('github_connection_delete'),
                        onPressed: onDelete,
                        icon: const Icon(Icons.delete_outline, size: 16),
                        label: const Text('Delete'),
                      ),
                      OutlinedButton.icon(
                        key: const Key('github_repository_add'),
                        onPressed: onAddRepository,
                        icon: const Icon(Icons.add, size: 16),
                        label: const Text('Register repository'),
                      ),
                    ],
                  ),
                  const SizedBox(height: 8),
                  repositoriesAsync!.when(
                    loading: () => const Padding(
                      padding: EdgeInsets.symmetric(vertical: 12),
                      child: LinearProgressIndicator(),
                    ),
                    error: (err, _) => Text(
                      err is ApiException ? err.displayMessage : err.toString(),
                      style: TextStyle(color: theme.colorScheme.error),
                    ),
                    data: (repositories) {
                      if (repositories.isEmpty) {
                        return Text(
                          'No repositories registered yet.',
                          style: theme.textTheme.bodySmall,
                        );
                      }
                      return Column(
                        children: [
                          for (final repository in repositories)
                            _RepositoryTile(
                              repository: repository,
                              onDelete: () async {
                                try {
                                  await ref
                                      .read(githubApiProvider)
                                      .deleteRepository(repository.id);
                                  ref.invalidate(
                                    githubRepositoriesProvider(connection.id),
                                  );
                                } on ApiException catch (e) {
                                  if (context.mounted) {
                                    ScaffoldMessenger.of(context).showSnackBar(
                                      SnackBar(
                                        content: Text(e.displayMessage),
                                      ),
                                    );
                                  }
                                }
                              },
                            ),
                        ],
                      );
                    },
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

class _RepositoryTile extends ConsumerWidget {
  final GithubRepository repository;
  final Future<void> Function() onDelete;

  const _RepositoryTile({required this.repository, required this.onDelete});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final mappingsAsync = ref.watch(githubMappingsProvider(repository.id));
    final theme = Theme.of(context);

    return Container(
      margin: const EdgeInsets.only(top: 8),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: theme.colorScheme.surfaceContainerLow,
        borderRadius: BorderRadius.circular(10),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  repository.fullName,
                  style: theme.textTheme.titleSmall,
                ),
              ),
              IconButton(
                tooltip: 'Remove repository',
                onPressed: onDelete,
                icon: const Icon(Icons.close, size: 18),
              ),
            ],
          ),
          Text(
            'id ${repository.githubRepoId}',
            style: theme.textTheme.labelSmall,
          ),
          const SizedBox(height: 6),
          mappingsAsync.when(
            loading: () => const LinearProgressIndicator(),
            error: (err, _) => Text(
              err is ApiException ? err.displayMessage : err.toString(),
              style: TextStyle(color: theme.colorScheme.error),
            ),
            data: (mappings) => Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                for (final mapping in mappings)
                  Padding(
                    padding: const EdgeInsets.symmetric(vertical: 4),
                    child: Row(
                      children: [
                        Expanded(
                          child: Text(
                            '${mapping.teamName ?? mapping.teamId}: '
                            '${mapping.eventTypes.isEmpty ? 'all events' : mapping.eventTypes.join(', ')}'
                            '${mapping.branchPatterns.isEmpty ? '' : ' • ${mapping.branchPatterns.join(', ')}'}'
                            '${mapping.labels.isEmpty ? '' : ' • labels ${mapping.labels.join(', ')}'}',
                            style: theme.textTheme.bodySmall,
                          ),
                        ),
                        TextButton(
                          onPressed: () => showGithubMappingEditor(
                            context,
                            ref,
                            repositoryId: repository.id,
                            existing: mapping,
                          ),
                          child: const Text('Edit'),
                        ),
                      ],
                    ),
                  ),
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton.icon(
                    key: Key('github_mapping_add_${repository.id}'),
                    onPressed: () => showGithubMappingEditor(
                      context,
                      ref,
                      repositoryId: repository.id,
                    ),
                    icon: const Icon(Icons.add, size: 16),
                    label: const Text('Add team mapping'),
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}
