import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';
import 'package:promanage_app/features/chat/presentation/github_message_bubble.dart';

class ChatRoomScreen extends ConsumerStatefulWidget {
  final String roomId;

  const ChatRoomScreen({super.key, required this.roomId});

  @override
  ConsumerState<ChatRoomScreen> createState() => _ChatRoomScreenState();
}

class _ChatRoomScreenState extends ConsumerState<ChatRoomScreen> {
  final TextEditingController _composer = TextEditingController();
  final ScrollController _scrollController = ScrollController();
  late final ChatController _chatController;
  Timer? _typingDebounce;
  bool _isTypingSent = false;

  @override
  void initState() {
    super.initState();
    _chatController = ref.read(chatControllerProvider.notifier);
    Future.microtask(() {
      if (mounted) {
        _chatController.openRoom(widget.roomId);
      }
    });
  }

  @override
  void dispose() {
    _typingDebounce?.cancel();
    if (_isTypingSent) {
      _chatController.sendTyping(widget.roomId, false);
    }
    _chatController.closeActiveRoom(widget.roomId);
    _composer.dispose();
    _scrollController.dispose();
    super.dispose();
  }

  void _onComposerChanged(String value) {
    final notifier = ref.read(chatControllerProvider.notifier);
    if (value.trim().isNotEmpty && !_isTypingSent) {
      _isTypingSent = true;
      notifier.sendTyping(widget.roomId, true);
    }
    _typingDebounce?.cancel();
    _typingDebounce = Timer(const Duration(seconds: 2), () {
      if (_isTypingSent) {
        _isTypingSent = false;
        notifier.sendTyping(widget.roomId, false);
      }
    });
  }

  void _send() {
    final text = _composer.text.trim();
    if (text.isEmpty) return;
    _composer.clear();
    _typingDebounce?.cancel();
    if (_isTypingSent) {
      _isTypingSent = false;
      ref.read(chatControllerProvider.notifier).sendTyping(widget.roomId, false);
    }
    ref.read(chatControllerProvider.notifier).sendMessage(widget.roomId, text);
  }

  @override
  Widget build(BuildContext context) {
    final chatState = ref.watch(chatControllerProvider);
    final timeline =
        chatState.timelines[widget.roomId] ?? const ChatRoomTimelineState(isLoading: true);
    final room = chatState.rooms.where((r) => r.id == widget.roomId).firstOrNull;
    final currentUserId = ref.watch(authControllerProvider).user?.id;
    final theme = Theme.of(context);

    // Mark visible confirmed messages as read after frame renders
    if (!timeline.isLoading && !timeline.isNotFound && timeline.messages.isNotEmpty) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) {
          ref
              .read(chatControllerProvider.notifier)
              .markVisibleMessagesRead(widget.roomId, timeline.messages);
        }
      });
    }

    return Scaffold(
      appBar: AppBar(
        leading: IconButton(
          icon: const Icon(Icons.arrow_back),
          onPressed: () => context.go('/chats'),
        ),
        title: Text(room?.name ?? 'Chat Room'),
        actions: [
          if (room?.isReadOnly == true)
            const Padding(
              padding: EdgeInsets.only(right: 12),
              child: Chip(label: Text('READ ONLY')),
            ),
        ],
      ),
      body: Column(
        children: [
          if (chatState.wsStatus == WsConnectionStatus.reconnecting ||
              chatState.wsStatus == WsConnectionStatus.disconnected)
            MaterialBanner(
              content: const Text('Reconnecting to live chat...'),
              actions: [
                TextButton(
                  onPressed: () =>
                      ref.read(chatControllerProvider.notifier).openRoom(widget.roomId),
                  child: const Text('Sync'),
                ),
              ],
            )
          else if (chatState.wsStatus == WsConnectionStatus.authRejected ||
              chatState.wsStatus == WsConnectionStatus.revoked)
            MaterialBanner(
              backgroundColor: theme.colorScheme.errorContainer,
              content: Text(
                chatState.wsStatusReason ??
                    'Live chat connection stopped due to authorization or revocation.',
              ),
              actions: [
                TextButton(
                  onPressed: () => context.go('/chats'),
                  child: const Text('Back'),
                ),
              ],
            ),
          if (room?.isReadOnly == true)
            Container(
              width: double.infinity,
              color: theme.colorScheme.surfaceContainerHighest,
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
              child: const Text(
                'This team is archived. Messages are read-only.',
                textAlign: TextAlign.center,
              ),
            ),
          Expanded(
            child: switch ((
              timeline.isLoading && timeline.messages.isEmpty,
              timeline.isNotFound,
              timeline.errorMessage,
            )) {
              (true, _, _) => const LoadingStateView(message: 'Loading messages...'),
              (false, true, final String? err) => ErrorStateView(
                message: err ?? 'Chat room not found.',
                onRetry: () => context.go('/chats'),
              ),
              (false, false, final String err) when timeline.messages.isEmpty =>
                ErrorStateView(
                  message: err,
                  onRetry: () => ref
                      .read(chatControllerProvider.notifier)
                      .openRoom(widget.roomId),
                ),
              _ when timeline.messages.isEmpty => const EmptyStateView(
                icon: Icons.forum_outlined,
                title: 'No messages yet',
                subtitle: 'Send the first message to start the conversation.',
              ),
              _ => Column(
                children: [
                  if (timeline.hasMore)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 6),
                      child: TextButton(
                        onPressed: timeline.isLoadingMore
                            ? null
                            : () => ref
                                .read(chatControllerProvider.notifier)
                                .loadOlderMessages(widget.roomId),
                        child: Text(
                          timeline.isLoadingMore
                              ? 'Loading older...'
                              : 'Load older messages',
                        ),
                      ),
                    ),
                  Expanded(
                    child: ListView.builder(
                      controller: _scrollController,
                      padding: const EdgeInsets.all(16),
                      itemCount: timeline.messages.length,
                      itemBuilder: (context, index) {
                        final msg = timeline.messages[index];
                        if (msg.isSystem) {
                          return Padding(
                            padding: const EdgeInsets.symmetric(vertical: 6),
                            child: Center(
                              child: Container(
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 12,
                                  vertical: 4,
                                ),
                                decoration: BoxDecoration(
                                  color: theme.colorScheme.surfaceContainerHighest,
                                  borderRadius: BorderRadius.circular(12),
                                ),
                                child: Text(
                                  msg.body,
                                  style: theme.textTheme.bodySmall,
                                ),
                              ),
                            ),
                          );
                        }
                        if (msg.isGithub) {
                          return Align(
                            alignment: Alignment.centerLeft,
                            child: GithubMessageBubble(message: msg),
                          );
                        }
                        final isMine =
                            currentUserId != null &&
                            msg.senderUserId == currentUserId;
                        return Align(
                          alignment: isMine
                              ? Alignment.centerRight
                              : Alignment.centerLeft,
                          child: Container(
                            constraints: const BoxConstraints(maxWidth: 460),
                            margin: const EdgeInsets.symmetric(vertical: 4),
                            padding: const EdgeInsets.all(12),
                            decoration: BoxDecoration(
                              color: isMine
                                  ? theme.colorScheme.primaryContainer
                                  : theme.colorScheme.surfaceContainerHigh,
                              borderRadius: BorderRadius.circular(12),
                            ),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  msg.displaySender,
                                  style: theme.textTheme.labelSmall?.copyWith(
                                    fontWeight: FontWeight.w600,
                                  ),
                                ),
                                const SizedBox(height: 4),
                                Text(msg.body),
                                if (msg.isOptimistic) ...[
                                  const SizedBox(height: 4),
                                  Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      Text(
                                        msg.deliveryStatus ==
                                                MessageDeliveryStatus.failed
                                            ? 'Failed to send'
                                            : 'Sending...',
                                        style: theme.textTheme.labelSmall?.copyWith(
                                          color: msg.deliveryStatus ==
                                                  MessageDeliveryStatus.failed
                                              ? theme.colorScheme.error
                                              : null,
                                        ),
                                      ),
                                      if (msg.deliveryStatus ==
                                              MessageDeliveryStatus.failed &&
                                          msg.clientMessageId != null)
                                        TextButton(
                                          onPressed: () => ref
                                              .read(chatControllerProvider.notifier)
                                              .retryMessage(
                                                widget.roomId,
                                                msg.clientMessageId!,
                                              ),
                                          child: const Text('Retry'),
                                        ),
                                    ],
                                  ),
                                ],
                              ],
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                ],
              ),
            },
          ),
          if (timeline.typingUsers.isNotEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
              child: Align(
                alignment: Alignment.centerLeft,
                child: Text(
                  '${timeline.typingUsers.values.join(', ')} typing...',
                  style: theme.textTheme.bodySmall?.copyWith(
                    fontStyle: FontStyle.italic,
                  ),
                ),
              ),
            ),
          if (room?.isReadOnly != true && !timeline.isNotFound)
            SafeArea(
              top: false,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
                child: Row(
                  children: [
                    Expanded(
                      child: TextField(
                        controller: _composer,
                        onChanged: _onComposerChanged,
                        onSubmitted: (_) => _send(),
                        decoration: const InputDecoration(
                          hintText: 'Write a message...',
                          border: OutlineInputBorder(),
                          isDense: true,
                        ),
                      ),
                    ),
                    const SizedBox(width: 8),
                    FilledButton.icon(
                      onPressed: _send,
                      icon: const Icon(Icons.send, size: 18),
                      label: const Text('Send'),
                    ),
                  ],
                ),
              ),
            ),
        ],
      ),
    );
  }
}
