import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/notifications/presentation/notification_controller.dart';

class NotificationsScreen extends ConsumerStatefulWidget {
  const NotificationsScreen({super.key});

  @override
  ConsumerState<NotificationsScreen> createState() =>
      _NotificationsScreenState();
}

class _NotificationsScreenState extends ConsumerState<NotificationsScreen> {
  @override
  void initState() {
    super.initState();
    Future.microtask(() {
      if (mounted) {
        ref.read(notificationsControllerProvider.notifier).load();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final state = ref.watch(notificationsControllerProvider);
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Notifications'),
        actions: [
          IconButton(
            tooltip: 'Refresh notifications',
            onPressed: () =>
                ref.read(notificationsControllerProvider.notifier).load(),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: Column(
        children: [
          // Kept in the body so the controls wrap on phone screens.
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
            child: Wrap(
              spacing: 8,
              runSpacing: 8,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                FilterChip(
                  label: const Text('Unread only'),
                  selected: state.unreadOnly,
                  onSelected: (v) => ref
                      .read(notificationsControllerProvider.notifier)
                      .setUnreadOnly(v),
                ),
                if (state.unreadCount > 0)
                  TextButton(
                    onPressed: () => ref
                        .read(notificationsControllerProvider.notifier)
                        .markAllRead(),
                    child: const Text('Mark all read'),
                  ),
              ],
            ),
          ),
          if (state.actionError != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 0),
              child: InlineErrorBanner(
                message: state.actionError!,
                onDismiss: () => ref
                    .read(notificationsControllerProvider.notifier)
                    .clearActionError(),
              ),
            ),
          Expanded(
            child: switch ((
              state.isLoading && state.items.isEmpty,
              state.errorMessage,
            )) {
              (true, _) => const LoadingStateView(
                message: 'Loading notifications...',
              ),
              (false, final String err) when state.items.isEmpty =>
                ErrorStateView(
                  message: err,
                  onRetry: () =>
                      ref.read(notificationsControllerProvider.notifier).load(),
                ),
              _ when state.items.isEmpty => const EmptyStateView(
                icon: Icons.notifications_none,
                title: 'No notifications',
                subtitle: 'Task assignments and updates will appear here.',
              ),
              _ => ListView.separated(
                padding: const EdgeInsets.all(16),
                itemCount: state.items.length + (state.hasMore ? 1 : 0),
                separatorBuilder: (_, _) => const SizedBox(height: 8),
                itemBuilder: (context, index) {
                  if (index >= state.items.length) {
                    return Center(
                      child: Padding(
                        padding: const EdgeInsets.symmetric(vertical: 8),
                        child: OutlinedButton(
                          key: const Key('notifications_load_more_button'),
                          onPressed: state.isLoadingMore
                              ? null
                              : () => ref
                                    .read(
                                      notificationsControllerProvider.notifier,
                                    )
                                    .loadMore(),
                          child: Text(
                            state.isLoadingMore
                                ? 'Loading...'
                                : 'Load more (${state.items.length} of ${state.totalElements})',
                          ),
                        ),
                      ),
                    );
                  }
                  final n = state.items[index];
                  return Card(
                    color: n.isUnread
                        ? theme.colorScheme.primaryContainer.withValues(
                            alpha: 0.25,
                          )
                        : null,
                    child: ListTile(
                      leading: Icon(
                        n.isUnread
                            ? Icons.notifications_active
                            : Icons.notifications_outlined,
                      ),
                      title: Text(
                        n.title,
                        style: TextStyle(
                          fontWeight: n.isUnread
                              ? FontWeight.w600
                              : FontWeight.normal,
                        ),
                      ),
                      subtitle: Text(n.body),
                      trailing: n.isUnread
                          ? TextButton(
                              onPressed: () => ref
                                  .read(
                                    notificationsControllerProvider.notifier,
                                  )
                                  .markRead(n.id),
                              child: const Text('Mark read'),
                            )
                          : null,
                      onTap: () {
                        if (n.isUnread) {
                          ref
                              .read(notificationsControllerProvider.notifier)
                              .markRead(n.id);
                        }
                        if (isSafeDeepLinkRoute(n.linkRoute)) {
                          context.go(n.linkRoute!);
                        }
                      },
                    ),
                  );
                },
              ),
            },
          ),
        ],
      ),
    );
  }
}
