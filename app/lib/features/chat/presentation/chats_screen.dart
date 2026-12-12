import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';

class ChatsScreen extends ConsumerWidget {
  const ChatsScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final state = ref.watch(chatControllerProvider);
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Chats'),
        actions: [
          _WsStatusChip(status: state.wsStatus),
          const SizedBox(width: 8),
        ],
      ),
      body: switch ((state.isLoading && state.rooms.isEmpty, state.errorMessage)) {
        (true, _) => const LoadingStateView(message: 'Loading chat rooms...'),
        (false, final String err) when state.rooms.isEmpty => ErrorStateView(
          message: err,
          onRetry: () => ref.read(chatControllerProvider.notifier).loadRooms(),
        ),
        _ when state.rooms.isEmpty => const EmptyStateView(
          icon: Icons.chat_bubble_outline,
          title: 'No chat rooms yet',
          subtitle:
              'Team chats and the leadership room appear here once teams are created.',
        ),
        _ => RefreshIndicator(
          onRefresh: () => ref.read(chatControllerProvider.notifier).loadRooms(),
          child: ListView.separated(
            padding: const EdgeInsets.all(16),
            itemCount: state.rooms.length + (state.roomsHasMore ? 1 : 0),
            separatorBuilder: (_, _) => const SizedBox(height: 8),
            itemBuilder: (context, index) {
              if (index >= state.rooms.length) {
                return Center(
                  child: Padding(
                    padding: const EdgeInsets.symmetric(vertical: 8),
                    child: OutlinedButton(
                      key: const Key('chats_load_more_button'),
                      onPressed: state.isLoadingMoreRooms
                          ? null
                          : () => ref
                                .read(chatControllerProvider.notifier)
                                .loadMoreRooms(),
                      child: Text(
                        state.isLoadingMoreRooms
                            ? 'Loading...'
                            : 'Load more (${state.rooms.length} of ${state.roomsTotalCount})',
                      ),
                    ),
                  ),
                );
              }
              final room = state.rooms[index];
              final isLeadership = room.roomType == ChatRoomType.leadership;
              return Card(
                child: ListTile(
                  leading: CircleAvatar(
                    backgroundColor: isLeadership
                        ? theme.colorScheme.tertiaryContainer
                        : theme.colorScheme.primaryContainer,
                    child: Icon(
                      isLeadership ? Icons.star_outline : Icons.group_outlined,
                      color: isLeadership
                          ? theme.colorScheme.onTertiaryContainer
                          : theme.colorScheme.onPrimaryContainer,
                    ),
                  ),
                  title: Row(
                    children: [
                      Expanded(
                        child: Text(
                          room.name,
                          style: const TextStyle(fontWeight: FontWeight.w600),
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      if (room.isReadOnly)
                        Container(
                          margin: const EdgeInsets.only(left: 8),
                          padding: const EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 2,
                          ),
                          decoration: BoxDecoration(
                            color: theme.colorScheme.surfaceContainerHighest,
                            borderRadius: BorderRadius.circular(12),
                          ),
                          child: Text(
                            'READ ONLY',
                            style: theme.textTheme.labelSmall,
                          ),
                        ),
                    ],
                  ),
                  subtitle: Text(
                    room.lastMessage != null
                        ? '${room.lastMessage!.displaySender}: ${room.lastMessage!.body}'
                        : '${room.memberCount} members • No messages yet',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  trailing: room.unreadCount > 0
                      ? Badge(
                          label: Text('${room.unreadCount}'),
                          child: const Icon(Icons.chevron_right),
                        )
                      : const Icon(Icons.chevron_right),
                  onTap: () => context.go('/chats/${room.id}'),
                ),
              );
            },
          ),
        ),
      },
    );
  }
}

class _WsStatusChip extends StatelessWidget {
  final WsConnectionStatus status;

  const _WsStatusChip({required this.status});

  @override
  Widget build(BuildContext context) {
    final (label, color) = switch (status) {
      WsConnectionStatus.connected => ('Live', Colors.green),
      WsConnectionStatus.connecting ||
      WsConnectionStatus.reconnecting => ('Connecting', Colors.orange),
      WsConnectionStatus.authRejected ||
      WsConnectionStatus.revoked => ('Auth Stopped', Colors.red),
      WsConnectionStatus.disconnected => ('Offline', Colors.grey),
    };
    return Chip(
      avatar: Icon(Icons.circle, size: 10, color: color),
      label: Text(label),
      visualDensity: VisualDensity.compact,
    );
  }
}
