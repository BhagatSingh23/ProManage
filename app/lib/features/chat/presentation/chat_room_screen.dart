import 'dart:async';

import 'package:file_selector/file_selector.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';
import 'package:promanage_app/features/chat/presentation/github_message_bubble.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class ChatRoomScreen extends ConsumerStatefulWidget {
  final String roomId;
  final Future<XFile?> Function()? pickFileOverride;

  const ChatRoomScreen({
    super.key,
    required this.roomId,
    this.pickFileOverride,
  });

  @override
  ConsumerState<ChatRoomScreen> createState() => _ChatRoomScreenState();
}

class _ChatRoomScreenState extends ConsumerState<ChatRoomScreen> {
  final TextEditingController _composer = TextEditingController();
  final TextEditingController _searchCtrl = TextEditingController();
  final ScrollController _scrollController = ScrollController();
  late final ChatController _chatController;
  Timer? _typingDebounce;
  Timer? _searchDebounce;
  bool _isTypingSent = false;

  String? _actionError;
  bool _showSearch = false;
  bool _searchLoading = false;
  String? _searchError;
  List<ChatMessage> _searchResults = const [];
  bool _searchHasMore = false;
  int? _searchOldestSeq;
  String? _highlightedMessageId;
  String? _lastRoomId;
  int _lastMessageCount = 0;

  bool _uploading = false;
  double _uploadProgress = 0;
  String? _uploadError;
  ({String fileName, String contentType, List<int> bytes})? _failedUpload;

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
    _searchDebounce?.cancel();
    if (_isTypingSent) {
      _chatController.sendTyping(widget.roomId, false);
    }
    _chatController.closeActiveRoom(widget.roomId);
    _composer.dispose();
    _searchCtrl.dispose();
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
      ref
          .read(chatControllerProvider.notifier)
          .sendTyping(widget.roomId, false);
    }
    ref.read(chatControllerProvider.notifier).sendMessage(widget.roomId, text);
  }

  void _onSearchChanged(String value) {
    _searchDebounce?.cancel();
    if (value.trim().isEmpty) {
      setState(() {
        _searchResults = const [];
        _searchError = null;
        _searchHasMore = false;
        _searchOldestSeq = null;
      });
      return;
    }
    _searchDebounce = Timer(const Duration(milliseconds: 300), () {
      _runSearch(loadMore: false);
    });
  }

  Future<void> _runSearch({required bool loadMore}) async {
    final q = _searchCtrl.text.trim();
    if (q.isEmpty) return;
    setState(() {
      _searchLoading = true;
      _searchError = null;
    });
    try {
      final page = await ref
          .read(chatControllerProvider.notifier)
          .searchMessages(
            widget.roomId,
            q,
            beforeSeq: loadMore ? _searchOldestSeq : null,
          );
      if (!mounted) return;
      setState(() {
        _searchResults = loadMore
            ? [..._searchResults, ...page.items]
            : page.items;
        _searchHasMore = page.hasMore;
        _searchOldestSeq = page.oldestSeq;
        _searchLoading = false;
      });
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _searchError = e.detail;
          _searchLoading = false;
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _searchError = e.toString();
          _searchLoading = false;
        });
      }
    }
  }

  Future<void> _editMessageDialog(ChatMessage msg) async {
    final updated = await showDialog<bool>(
      context: context,
      builder: (ctx) => _EditMessageDialog(
        initialBody: msg.body,
        onSave: (trimmed) => ref
            .read(chatControllerProvider.notifier)
            .editMessage(
              widget.roomId,
              msg.messageId,
              trimmed,
              expectedVersion: msg.version,
            ),
      ),
    );
    if (updated == true && mounted) {
      setState(() => _actionError = null);
    }
  }

  Future<void> _confirmDeleteMessage(ChatMessage msg) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Delete Message'),
        content: const Text(
          'This replaces the message with "Message deleted" and removes any attachments.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(ctx).pop(false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.of(ctx).pop(true),
            child: const Text('Delete'),
          ),
        ],
      ),
    );
    if (confirmed != true || !mounted) return;
    setState(() => _actionError = null);
    try {
      await ref
          .read(chatControllerProvider.notifier)
          .deleteMessage(widget.roomId, msg.messageId);
    } on ApiException catch (e) {
      if (mounted) setState(() => _actionError = e.detail);
    } catch (e) {
      if (mounted) setState(() => _actionError = e.toString());
    }
  }

  Future<void> _pickAndUploadAttachment() async {
    final XFile? file;
    try {
      file = widget.pickFileOverride != null
          ? await widget.pickFileOverride!()
          : await openFile(
              acceptedTypeGroups: const [
                XTypeGroup(
                  label: 'Attachments',
                  extensions: ['png', 'jpg', 'jpeg', 'webp', 'pdf', 'txt'],
                ),
              ],
            );
    } catch (e) {
      if (mounted) {
        setState(() => _uploadError = 'Could not open the file picker: $e');
      }
      return;
    }
    if (file == null || !mounted) return;

    final List<int> bytes;
    try {
      bytes = await file.readAsBytes();
    } catch (e) {
      if (mounted) {
        setState(
          () => _uploadError =
              'Could not read "${file!.name}". The app is not allowed to open '
              'that file: $e',
        );
      }
      return;
    }
    final contentType = file.mimeType ?? _inferMimeType(file.name);
    await _performUpload(
      fileName: file.name,
      contentType: contentType,
      bytes: bytes,
    );
  }

  Future<void> _performUpload({
    required String fileName,
    required String contentType,
    required List<int> bytes,
  }) async {
    setState(() {
      _uploading = true;
      _uploadProgress = 0;
      _uploadError = null;
      _failedUpload = null;
    });
    try {
      await ref
          .read(chatControllerProvider.notifier)
          .uploadAndSendAttachment(
            widget.roomId,
            fileName: fileName,
            contentType: contentType,
            bytes: bytes,
            caption: _composer.text.trim(),
            onProgress: (p) {
              if (mounted) setState(() => _uploadProgress = p);
            },
          );
      if (mounted) {
        _composer.clear();
        setState(() {
          _uploading = false;
          _uploadProgress = 0;
        });
      }
    } on ApiException catch (e) {
      if (mounted) {
        setState(() {
          _uploading = false;
          _uploadError = e.detail;
          _failedUpload = (
            fileName: fileName,
            contentType: contentType,
            bytes: bytes,
          );
        });
      }
    } catch (e) {
      if (mounted) {
        setState(() {
          _uploading = false;
          _uploadError = e.toString();
          _failedUpload = (
            fileName: fileName,
            contentType: contentType,
            bytes: bytes,
          );
        });
      }
    }
  }

  static String _inferMimeType(String fileName) {
    final lower = fileName.toLowerCase();
    if (lower.endsWith('.png')) return 'image/png';
    if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) return 'image/jpeg';
    if (lower.endsWith('.webp')) return 'image/webp';
    if (lower.endsWith('.pdf')) return 'application/pdf';
    if (lower.endsWith('.txt')) return 'text/plain';
    return 'application/octet-stream';
  }

  @override
  Widget build(BuildContext context) {
    final chatState = ref.watch(chatControllerProvider);
    final timeline =
        chatState.timelines[widget.roomId] ??
        const ChatRoomTimelineState(isLoading: true);
    final room = chatState.rooms
        .where((r) => r.id == widget.roomId)
        .firstOrNull;
    final authUser = ref.watch(authControllerProvider).user;
    final currentUserId = authUser?.id;
    final teams = ref.watch(teamsListProvider).value ?? const <TeamSummary>[];
    final team = room?.teamId == null
        ? null
        : teams.where((t) => t.id == room!.teamId).firstOrNull;
    final isModerator =
        authUser?.isPm == true ||
        (currentUserId != null && team?.lead?.userId == currentUserId);
    final theme = Theme.of(context);

    if (!timeline.isLoading && !timeline.isNotFound) {
      if (_lastRoomId != widget.roomId) {
        _lastRoomId = widget.roomId;
        _lastMessageCount = 0;
      }
      final count = timeline.messages.length;
      if (count != _lastMessageCount) {
        final isInitialFill = _lastMessageCount == 0;
        final grew = count > _lastMessageCount;
        _lastMessageCount = count;
        if (count > 0) {
          WidgetsBinding.instance.addPostFrameCallback((_) {
            if (!mounted || !_scrollController.hasClients) return;
            final position = _scrollController.position;
            if (isInitialFill) {
              // Open the room at the newest message.
              _scrollController.jumpTo(position.maxScrollExtent);
            } else if (grew &&
                position.maxScrollExtent - position.pixels < 240) {
              // Follow new messages when the user is near the bottom.
              _scrollController.animateTo(
                position.maxScrollExtent,
                duration: const Duration(milliseconds: 220),
                curve: Curves.easeOutCubic,
              );
            }
          });
        }
      }
    }

    if (!timeline.isLoading &&
        !timeline.isNotFound &&
        timeline.messages.isNotEmpty) {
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
          IconButton(
            tooltip: 'Search messages',
            icon: Icon(_showSearch ? Icons.search_off : Icons.search),
            onPressed: () {
              setState(() {
                _showSearch = !_showSearch;
                if (!_showSearch) {
                  _searchCtrl.clear();
                  _searchResults = const [];
                  _searchError = null;
                }
              });
            },
          ),
          if (room?.isReadOnly == true)
            const Padding(
              padding: EdgeInsets.only(right: 12),
              child: Chip(label: Text('READ ONLY')),
            ),
        ],
      ),
      body: Column(
        children: [
          if (_actionError != null)
            MaterialBanner(
              backgroundColor: theme.colorScheme.errorContainer,
              content: Text(_actionError!),
              actions: [
                TextButton(
                  onPressed: () => setState(() => _actionError = null),
                  child: const Text('Dismiss'),
                ),
              ],
            ),
          if (_showSearch)
            _SearchPanel(
              controller: _searchCtrl,
              loading: _searchLoading,
              error: _searchError,
              results: _searchResults,
              hasMore: _searchHasMore,
              onChanged: _onSearchChanged,
              onSubmit: () => _runSearch(loadMore: false),
              onLoadMore: () => _runSearch(loadMore: true),
              onClear: () {
                _searchCtrl.clear();
                setState(() {
                  _searchResults = const [];
                  _searchError = null;
                  _searchHasMore = false;
                });
              },
              onSelectResult: (msg) {
                setState(() {
                  _highlightedMessageId = msg.messageId;
                  _showSearch = false;
                });
                final idx = timeline.messages.indexWhere(
                  (m) => m.messageId == msg.messageId,
                );
                if (idx >= 0 && _scrollController.hasClients) {
                  _scrollController.animateTo(
                    (idx * 72.0).clamp(
                      0.0,
                      _scrollController.position.maxScrollExtent,
                    ),
                    duration: const Duration(milliseconds: 250),
                    curve: Curves.easeOut,
                  );
                }
              },
            ),
          if (chatState.wsStatus == WsConnectionStatus.reconnecting ||
              chatState.wsStatus == WsConnectionStatus.disconnected)
            MaterialBanner(
              content: const Text('Reconnecting to live chat...'),
              actions: [
                TextButton(
                  onPressed: () => ref
                      .read(chatControllerProvider.notifier)
                      .openRoom(widget.roomId),
                  child: const Text('Sync'),
                ),
              ],
            )
          else if (chatState.wsStatus == WsConnectionStatus.authRejected ||
              chatState.wsStatus == WsConnectionStatus.revoked)
            MaterialBanner(
              backgroundColor: theme.colorScheme.errorContainer,
              content: Text(
                chatState.wsStatusReason ?? 'Live chat connection stopped due to authorization or revocation.',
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
              (true, _, _) => const LoadingStateView(
                message: 'Loading messages...',
              ),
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
                                  color:
                                      theme.colorScheme.surfaceContainerHighest,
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
                        final canEdit =
                            isMine &&
                            !msg.isOptimistic &&
                            !msg.isDeleted &&
                            room?.isReadOnly != true;
                        final canDelete =
                            (isMine || isModerator) &&
                            !msg.isOptimistic &&
                            !msg.isDeleted &&
                            room?.isReadOnly != true;
                        final isHighlighted =
                            _highlightedMessageId == msg.messageId;
                        return Align(
                          alignment: isMine
                              ? Alignment.centerRight
                              : Alignment.centerLeft,
                          child: Container(
                            constraints: const BoxConstraints(maxWidth: 460),
                            margin: const EdgeInsets.symmetric(vertical: 4),
                            padding: const EdgeInsets.all(12),
                            decoration: BoxDecoration(
                              color: isHighlighted
                                  ? theme.colorScheme.tertiaryContainer
                                  : isMine
                                  ? theme.colorScheme.primaryContainer
                                  : theme.colorScheme.surfaceContainerHigh,
                              borderRadius: BorderRadius.circular(12),
                            ),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Flexible(
                                      child: Text(
                                        msg.displaySender,
                                        maxLines: 1,
                                        overflow: TextOverflow.ellipsis,
                                        style: theme.textTheme.labelSmall
                                            ?.copyWith(
                                              fontWeight: FontWeight.w600,
                                            ),
                                      ),
                                    ),
                                    if (msg.isEdited) ...[
                                      const SizedBox(width: 6),
                                      Text(
                                        '(edited)',
                                        style: theme.textTheme.labelSmall
                                            ?.copyWith(
                                              fontStyle: FontStyle.italic,
                                            ),
                                      ),
                                    ],
                                    if (canEdit)
                                      IconButton(
                                        key: Key('edit_${msg.messageId}'),
                                        tooltip: 'Edit message',
                                        iconSize: 16,
                                        visualDensity: VisualDensity.compact,
                                        onPressed: () =>
                                            _editMessageDialog(msg),
                                        icon: const Icon(Icons.edit_outlined),
                                      ),
                                    if (canDelete)
                                      IconButton(
                                        key: Key('delete_${msg.messageId}'),
                                        tooltip: 'Delete message',
                                        iconSize: 16,
                                        visualDensity: VisualDensity.compact,
                                        onPressed: () =>
                                            _confirmDeleteMessage(msg),
                                        icon: const Icon(Icons.delete_outline),
                                      ),
                                  ],
                                ),
                                const SizedBox(height: 4),
                                if (msg.isDeleted)
                                  Text(
                                    'Message deleted',
                                    style: theme.textTheme.bodyMedium?.copyWith(
                                      fontStyle: FontStyle.italic,
                                      color: theme.colorScheme.onSurfaceVariant,
                                    ),
                                  )
                                else ...[
                                  if (msg.body.isNotEmpty) Text(msg.body),
                                  for (final att in msg.attachments)
                                    _AttachmentItemView(attachment: att),
                                ],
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
                                        style: theme.textTheme.labelSmall
                                            ?.copyWith(
                                              color:
                                                  msg.deliveryStatus ==
                                                      MessageDeliveryStatus
                                                          .failed
                                                  ? theme.colorScheme.error
                                                  : null,
                                            ),
                                      ),
                                      if (msg.deliveryStatus ==
                                              MessageDeliveryStatus.failed &&
                                          msg.clientMessageId != null)
                                        TextButton(
                                          onPressed: () => ref
                                              .read(
                                                chatControllerProvider.notifier,
                                              )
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
          if (_uploading)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Uploading attachment (${(_uploadProgress * 100).round()}%)...',
                  ),
                  const SizedBox(height: 4),
                  LinearProgressIndicator(
                    value: _uploadProgress > 0 ? _uploadProgress : null,
                  ),
                ],
              ),
            ),
          if (_uploadError != null)
            MaterialBanner(
              backgroundColor: theme.colorScheme.errorContainer,
              content: Text(_uploadError!),
              actions: [
                if (_failedUpload != null)
                  TextButton(
                    onPressed: () => _performUpload(
                      fileName: _failedUpload!.fileName,
                      contentType: _failedUpload!.contentType,
                      bytes: _failedUpload!.bytes,
                    ),
                    child: const Text('Retry'),
                  ),
                TextButton(
                  onPressed: () => setState(() {
                    _uploadError = null;
                    _failedUpload = null;
                  }),
                  child: const Text('Dismiss'),
                ),
              ],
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
                    IconButton(
                      tooltip: 'Attach file',
                      onPressed: _uploading ? null : _pickAndUploadAttachment,
                      icon: const Icon(Icons.attach_file),
                    ),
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

class _EditMessageDialog extends StatefulWidget {
  final String initialBody;
  final Future<void> Function(String body) onSave;

  const _EditMessageDialog({required this.initialBody, required this.onSave});

  @override
  State<_EditMessageDialog> createState() => _EditMessageDialogState();
}

class _EditMessageDialogState extends State<_EditMessageDialog> {
  late final TextEditingController _ctrl = TextEditingController(
    text: widget.initialBody,
  );
  bool _submitting = false;
  String? _error;

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Edit Message'),
      content: SizedBox(
        width: 380,
        child: TextField(
          controller: _ctrl,
          maxLines: 4,
          minLines: 1,
          decoration: InputDecoration(labelText: 'Message', errorText: _error),
        ),
      ),
      actions: [
        TextButton(
          onPressed: _submitting
              ? null
              : () => Navigator.of(context).pop(false),
          child: const Text('Cancel'),
        ),
        FilledButton(
          onPressed: _submitting
              ? null
              : () async {
                  final trimmed = _ctrl.text.trim();
                  if (trimmed.isEmpty) {
                    setState(() => _error = 'Message cannot be empty.');
                    return;
                  }
                  setState(() {
                    _submitting = true;
                    _error = null;
                  });
                  try {
                    await widget.onSave(trimmed);
                    if (context.mounted) Navigator.of(context).pop(true);
                  } on ApiException catch (e) {
                    if (mounted) {
                      setState(() {
                        _submitting = false;
                        _error = e.detail;
                      });
                    }
                  } catch (e) {
                    if (mounted) {
                      setState(() {
                        _submitting = false;
                        _error = e.toString();
                      });
                    }
                  }
                },
          child: const Text('Save'),
        ),
      ],
    );
  }
}

class _SearchPanel extends StatelessWidget {
  final TextEditingController controller;
  final bool loading;
  final String? error;
  final List<ChatMessage> results;
  final bool hasMore;
  final ValueChanged<String> onChanged;
  final VoidCallback onSubmit;
  final VoidCallback onLoadMore;
  final VoidCallback onClear;
  final ValueChanged<ChatMessage> onSelectResult;

  const _SearchPanel({
    required this.controller,
    required this.loading,
    required this.error,
    required this.results,
    required this.hasMore,
    required this.onChanged,
    required this.onSubmit,
    required this.onLoadMore,
    required this.onClear,
    required this.onSelectResult,
  });

  @override
  Widget build(BuildContext context) {
    return Material(
      color: Theme.of(context).colorScheme.surfaceContainerLow,
      child: Container(
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(
          border: Border(
            bottom: BorderSide(color: Theme.of(context).dividerColor),
          ),
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Expanded(
                  child: TextField(
                    controller: controller,
                    onChanged: onChanged,
                    onSubmitted: (_) => onSubmit(),
                    decoration: InputDecoration(
                      hintText: 'Search messages in this room...',
                      isDense: true,
                      border: const OutlineInputBorder(),
                      suffixIcon: IconButton(
                        tooltip: 'Clear search',
                        icon: const Icon(Icons.close),
                        onPressed: onClear,
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                FilledButton(onPressed: onSubmit, child: const Text('Search')),
              ],
            ),
            if (loading)
              const Padding(
                padding: EdgeInsets.all(8),
                child: LinearProgressIndicator(),
              ),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  error!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              )
            else if (!loading &&
                controller.text.trim().isNotEmpty &&
                results.isEmpty)
              const Padding(
                padding: EdgeInsets.only(top: 8),
                child: Text('No matching messages'),
              )
            else if (results.isNotEmpty)
              ConstrainedBox(
                constraints: const BoxConstraints(maxHeight: 180),
                child: ListView(
                  shrinkWrap: true,
                  children: [
                    for (final r in results)
                      ListTile(
                        dense: true,
                        title: Text(
                          r.body,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        subtitle: Text('${r.displaySender} • #${r.seq}'),
                        onTap: () => onSelectResult(r),
                      ),
                    if (hasMore)
                      TextButton(
                        onPressed: onLoadMore,
                        child: const Text('Load more results'),
                      ),
                  ],
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _AttachmentItemView extends StatelessWidget {
  final ChatAttachment attachment;

  const _AttachmentItemView({required this.attachment});

  @override
  Widget build(BuildContext context) {
    final kb = (attachment.sizeBytes / 1024).ceil();
    return Padding(
      padding: const EdgeInsets.only(top: 6),
      child: LayoutBuilder(
        builder: (context, constraints) => Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (attachment.isImage && attachment.downloadUrl != null)
              ClipRRect(
                borderRadius: BorderRadius.circular(8),
                child: Image.network(
                  attachment.downloadUrl!,
                  width: 220,
                  height: 140,
                  fit: BoxFit.cover,
                  errorBuilder: (_, _, _) => const SizedBox.shrink(),
                ),
              ),
            ConstrainedBox(
              constraints: BoxConstraints(maxWidth: constraints.maxWidth),
              child: ActionChip(
                avatar: Icon(
                  attachment.isImage
                      ? Icons.image_outlined
                      : Icons.insert_drive_file_outlined,
                  size: 16,
                ),
                label: Text(
                  '${attachment.fileName} ($kb KB)',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
                onPressed: attachment.downloadUrl == null
                    ? null
                    : () async {
                        await Clipboard.setData(
                          ClipboardData(text: attachment.downloadUrl!),
                        );
                        if (context.mounted) {
                          ScaffoldMessenger.of(context).showSnackBar(
                            const SnackBar(
                              content: Text(
                                'Download link copied to clipboard.',
                              ),
                            ),
                          );
                        }
                      },
              ),
            ),
          ],
        ),
      ),
    );
  }
}
