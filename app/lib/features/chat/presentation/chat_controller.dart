import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_api.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/notifications/presentation/notification_controller.dart';

class ChatRoomTimelineState {
  final List<ChatMessage> messages;
  final int lastContiguousSeq;
  final int syncedUpToSeq;
  final int lastReadSeq;
  final bool hasMore;
  final bool isLoading;
  final bool isLoadingMore;
  final String? errorMessage;
  final bool isNotFound;
  final Map<String, String> typingUsers; // userId -> fullName

  const ChatRoomTimelineState({
    this.messages = const [],
    this.lastContiguousSeq = 0,
    this.syncedUpToSeq = 0,
    this.lastReadSeq = 0,
    this.hasMore = false,
    this.isLoading = false,
    this.isLoadingMore = false,
    this.errorMessage,
    this.isNotFound = false,
    this.typingUsers = const {},
  });

  ChatRoomTimelineState copyWith({
    List<ChatMessage>? messages,
    int? lastContiguousSeq,
    int? syncedUpToSeq,
    int? lastReadSeq,
    bool? hasMore,
    bool? isLoading,
    bool? isLoadingMore,
    String? errorMessage,
    bool clearError = false,
    bool? isNotFound,
    Map<String, String>? typingUsers,
  }) {
    return ChatRoomTimelineState(
      messages: messages ?? this.messages,
      lastContiguousSeq: lastContiguousSeq ?? this.lastContiguousSeq,
      syncedUpToSeq: syncedUpToSeq ?? this.syncedUpToSeq,
      lastReadSeq: lastReadSeq ?? this.lastReadSeq,
      hasMore: hasMore ?? this.hasMore,
      isLoading: isLoading ?? this.isLoading,
      isLoadingMore: isLoadingMore ?? this.isLoadingMore,
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
      isNotFound: isNotFound ?? this.isNotFound,
      typingUsers: typingUsers ?? this.typingUsers,
    );
  }
}

/// Pure helpers for deduplicating by messageId, reconciling optimistic sends by
/// clientMessageId, sorting by seq, and applying the syncedUpToSeq gap rule.
List<ChatMessage> mergeAndSortMessages(
  List<ChatMessage> existing,
  List<ChatMessage> incoming,
) {
  final byMessageId = <String, ChatMessage>{};
  final byClientMsgId = <String, String>{}; // clientMessageId -> key in byMessageId

  for (final msg in existing) {
    byMessageId[msg.messageId] = msg;
    if (msg.clientMessageId != null) {
      byClientMsgId[msg.clientMessageId!] = msg.messageId;
    }
  }

  for (final msg in incoming) {
    // Reconcile optimistic placeholder if clientMessageId matches
    if (msg.clientMessageId != null) {
      final oldKey = byClientMsgId[msg.clientMessageId!];
      if (oldKey != null && oldKey != msg.messageId) {
        byMessageId.remove(oldKey);
      }
      byClientMsgId[msg.clientMessageId!] = msg.messageId;
    }
    byMessageId[msg.messageId] = msg;
  }

  final confirmed = <ChatMessage>[];
  final optimistic = <ChatMessage>[];
  for (final msg in byMessageId.values) {
    if (msg.isOptimistic) {
      optimistic.add(msg);
    } else {
      confirmed.add(msg);
    }
  }

  confirmed.sort((a, b) => a.seq.compareTo(b.seq));
  optimistic.sort((a, b) => a.createdAt.compareTo(b.createdAt));
  return [...confirmed, ...optimistic];
}

int computeLastContiguousSeq(
  List<ChatMessage> messages, {
  int syncedUpToSeq = 0,
}) {
  final seqs = <int>{};
  for (final m in messages) {
    if (!m.isOptimistic && m.seq > 0) {
      seqs.add(m.seq);
    }
  }
  var cursor = syncedUpToSeq;
  while (seqs.contains(cursor + 1)) {
    cursor++;
  }
  if (cursor == 0) {
    while (seqs.contains(cursor + 1)) {
      cursor++;
    }
  }
  return cursor;
}

bool shouldSyncForGap({
  required int incomingSeq,
  required int lastContiguousSeq,
  required int syncedUpToSeq,
}) {
  if (incomingSeq <= syncedUpToSeq) {
    return false;
  }
  return incomingSeq > lastContiguousSeq + 1;
}

class ChatRoomsState {
  final List<ChatRoomSummary> rooms;
  final bool isLoading;
  final bool isLoadingMoreRooms;
  final int roomsPage;
  final int roomsTotalCount;
  final bool roomsHasMore;
  final String? errorMessage;
  final WsConnectionStatus wsStatus;
  final String? wsStatusReason;
  final String? activeRoomId;
  final Map<String, ChatRoomTimelineState> timelines;

  const ChatRoomsState({
    this.rooms = const [],
    this.isLoading = false,
    this.isLoadingMoreRooms = false,
    this.roomsPage = 0,
    this.roomsTotalCount = 0,
    this.roomsHasMore = false,
    this.errorMessage,
    this.wsStatus = WsConnectionStatus.disconnected,
    this.wsStatusReason,
    this.activeRoomId,
    this.timelines = const {},
  });

  int get totalUnreadCount =>
      rooms.fold<int>(0, (sum, room) => sum + room.unreadCount);

  ChatRoomsState copyWith({
    List<ChatRoomSummary>? rooms,
    bool? isLoading,
    bool? isLoadingMoreRooms,
    int? roomsPage,
    int? roomsTotalCount,
    bool? roomsHasMore,
    String? errorMessage,
    bool clearError = false,
    WsConnectionStatus? wsStatus,
    String? wsStatusReason,
    String? activeRoomId,
    bool clearActiveRoom = false,
    Map<String, ChatRoomTimelineState>? timelines,
  }) {
    return ChatRoomsState(
      rooms: rooms ?? this.rooms,
      isLoading: isLoading ?? this.isLoading,
      isLoadingMoreRooms: isLoadingMoreRooms ?? this.isLoadingMoreRooms,
      roomsPage: roomsPage ?? this.roomsPage,
      roomsTotalCount: roomsTotalCount ?? this.roomsTotalCount,
      roomsHasMore: roomsHasMore ?? this.roomsHasMore,
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
      wsStatus: wsStatus ?? this.wsStatus,
      wsStatusReason: wsStatusReason ?? this.wsStatusReason,
      activeRoomId:
          clearActiveRoom ? null : (activeRoomId ?? this.activeRoomId),
      timelines: timelines ?? this.timelines,
    );
  }
}

class ChatController extends Notifier<ChatRoomsState> {
  StreamSubscription<ChatWsEvent>? _wsSub;
  final Map<String, Timer> _typingTimers = {};
  bool _initialized = false;
  String? _activeUserId;
  DateTime? _lastUnknownRoomRefresh;
  static const int _syncChunkSize = 20;
  static const Duration _unknownRoomRefreshThrottle = Duration(seconds: 30);

  @override
  ChatRoomsState build() {
    final auth = ref.watch(authControllerProvider);
    ref.onDispose(() {
      _wsSub?.cancel();
      _wsSub = null;
      for (final t in _typingTimers.values) {
        t.cancel();
      }
      _typingTimers.clear();
    });

    if (auth.status == AuthStatus.authenticated) {
      final userId = auth.user?.id;
      if (!_initialized || _activeUserId != userId) {
        _initialized = true;
        _activeUserId = userId;
        Future.microtask(() {
          loadRooms();
          _connectWs();
        });
        return const ChatRoomsState(isLoading: true);
      }
      // Same user after an auth state refresh: keep the loaded rooms and
      // listen for live events again (the rebuild dropped the old listener).
      _wsSub ??= _ws.events.listen(_onWsEvent);
      return state;
    }

    _initialized = false;
    _activeUserId = null;
    _wsSub?.cancel();
    _wsSub = null;
    _ws.disconnect();
    return const ChatRoomsState();
  }

  ChatApi get _api => ref.read(chatApiProvider);
  ChatWsClient get _ws => ref.read(chatWsClientProvider);

  void _connectWs() {
    _wsSub?.cancel();
    _wsSub = _ws.events.listen(_onWsEvent);
    _ws.connect();
  }

  void onAppResumed() {
    final auth = ref.read(authControllerProvider);
    if (auth.status != AuthStatus.authenticated) return;
    // The first connect is already scheduled right after sign-in.
    if (_wsSub == null) return;
    if (_ws.status == WsConnectionStatus.disconnected ||
        _ws.status == WsConnectionStatus.reconnecting) {
      _ws.connect();
    } else if (_ws.isConnected && state.activeRoomId != null) {
      final active = state.activeRoomId!;
      final t = state.timelines[active];
      _ws.syncRoom(active, afterSeq: t?.lastContiguousSeq ?? 0);
    }
  }

  Future<void> loadRooms() async {
    state = state.copyWith(isLoading: true, clearError: true);
    try {
      final page = await _api.listRoomsPage(page: 0, size: 50);
      state = state.copyWith(
        rooms: page.items,
        roomsPage: 0,
        roomsTotalCount: page.totalCount,
        roomsHasMore: page.hasMore,
        isLoading: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.detail);
    } catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.toString());
    }
  }

  Future<void> loadMoreRooms() async {
    if (state.isLoadingMoreRooms || !state.roomsHasMore) {
      return;
    }
    state = state.copyWith(isLoadingMoreRooms: true, clearError: true);
    try {
      final nextPage = state.roomsPage + 1;
      final page = await _api.listRoomsPage(page: nextPage, size: 50);
      final merged = [...state.rooms];
      final seen = merged.map((r) => r.id).toSet();
      for (final room in page.items) {
        if (seen.add(room.id)) {
          merged.add(room);
        }
      }
      state = state.copyWith(
        rooms: merged,
        roomsPage: nextPage,
        roomsTotalCount: page.totalCount,
        roomsHasMore: page.hasMore,
        isLoadingMoreRooms: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoadingMoreRooms: false, errorMessage: e.detail);
    } catch (e) {
      state = state.copyWith(
        isLoadingMoreRooms: false,
        errorMessage: e.toString(),
      );
    }
  }

  /// Syncs every room the user belongs to, 20 rooms per frame, so unread
  /// `message.new` frames arrive for rooms that are not open.
  Future<void> syncAllRooms() async {
    if (state.rooms.isEmpty) {
      await loadRooms();
    }
    if (!_ws.isConnected) return;
    final rooms = state.rooms;
    for (var i = 0; i < rooms.length; i += _syncChunkSize) {
      final chunk = rooms.skip(i).take(_syncChunkSize);
      _ws.syncRooms({for (final room in chunk) room.id: room.latestSeq});
    }
  }

  Future<void> _handleRoomAdded(String roomId) async {
    await loadRooms();
    final room = state.rooms.where((r) => r.id == roomId).firstOrNull;
    if (_ws.isConnected) {
      _ws.syncRoom(roomId, afterSeq: room?.latestSeq ?? 0);
    }
  }

  Future<void> openRoom(String roomId) async {
    _ws.focusRoom(roomId);
    final existing = state.timelines[roomId] ?? const ChatRoomTimelineState();
    state = state.copyWith(
      activeRoomId: roomId,
      timelines: {
        ...state.timelines,
        roomId: existing.copyWith(isLoading: true, clearError: true, isNotFound: false),
      },
    );

    try {
      final detail = await _api.getRoom(roomId);
      final page = await _api.listMessages(roomId, limit: 50);
      final merged = mergeAndSortMessages(existing.messages, page.items);
      final syncedSeq = page.latestSeq > existing.syncedUpToSeq
          ? page.latestSeq
          : existing.syncedUpToSeq;
      final contiguous = computeLastContiguousSeq(
        merged,
        syncedUpToSeq: syncedSeq,
      );

      final updatedTimeline = existing.copyWith(
        messages: merged,
        lastContiguousSeq: contiguous,
        syncedUpToSeq: syncedSeq,
        lastReadSeq: detail.lastReadSeq,
        hasMore: page.hasMore,
        isLoading: false,
        clearError: true,
        isNotFound: false,
      );

      state = state.copyWith(
        timelines: {...state.timelines, roomId: updatedTimeline},
      );

      if (_ws.isConnected) {
        _ws.syncRoom(roomId, afterSeq: contiguous);
      }
    } on ApiException catch (e) {
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          roomId: existing.copyWith(
            isLoading: false,
            errorMessage: e.detail,
            isNotFound: e.statusCode == 404,
          ),
        },
      );
    } catch (e) {
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          roomId: existing.copyWith(isLoading: false, errorMessage: e.toString()),
        },
      );
    }
  }

  void closeActiveRoom(String roomId) {
    if (state.activeRoomId == roomId) {
      _ws.focusRoom(null);
      state = state.copyWith(clearActiveRoom: true);
    }
  }

  Future<void> loadOlderMessages(String roomId) async {
    final timeline = state.timelines[roomId];
    if (timeline == null || timeline.isLoadingMore || !timeline.hasMore) {
      return;
    }
    final confirmed = timeline.messages.where((m) => !m.isOptimistic).toList();
    if (confirmed.isEmpty) return;
    final oldestSeq = confirmed.first.seq;

    state = state.copyWith(
      timelines: {
        ...state.timelines,
        roomId: timeline.copyWith(isLoadingMore: true),
      },
    );
    try {
      final page = await _api.listMessages(roomId, beforeSeq: oldestSeq, limit: 50);
      final merged = mergeAndSortMessages(timeline.messages, page.items);
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          roomId: timeline.copyWith(
            messages: merged,
            hasMore: page.hasMore,
            isLoadingMore: false,
          ),
        },
      );
    } catch (_) {
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          roomId: timeline.copyWith(isLoadingMore: false),
        },
      );
    }
  }

  Future<void> sendMessage(
    String roomId,
    String body, {
    String? existingClientMessageId,
    String? replyToMessageId,
  }) async {
    final trimmed = body.trim();
    if (trimmed.isEmpty) return;

    final user = ref.read(authControllerProvider).user;
    final clientMsgId = existingClientMessageId ?? generateUuidV4();
    final placeholder = ChatMessage(
      messageId: 'local-$clientMsgId',
      clientMessageId: clientMsgId,
      roomId: roomId,
      seq: 0,
      senderType: 'USER',
      senderUserId: user?.id,
      senderName: user?.email ?? 'Me',
      body: trimmed,
      createdAt: DateTime.now().toUtc(),
      isOptimistic: true,
      deliveryStatus: MessageDeliveryStatus.sending,
    );

    final timeline = state.timelines[roomId] ?? const ChatRoomTimelineState();
    final updatedMessages = mergeAndSortMessages(timeline.messages, [placeholder]);
    state = state.copyWith(
      timelines: {
        ...state.timelines,
        roomId: timeline.copyWith(messages: updatedMessages),
      },
    );

    if (_ws.isConnected) {
      _ws.sendMessage(
        roomId: roomId,
        body: trimmed,
        clientMessageId: clientMsgId,
        replyToMessageId: replyToMessageId,
      );
      return;
    }

    // Fallback to REST if WS is currently disconnected
    try {
      final saved = await _api.sendMessage(
        roomId,
        body: trimmed,
        clientMessageId: clientMsgId,
        replyToMessageId: replyToMessageId,
      );
      _applyConfirmedMessage(roomId, saved);
    } catch (_) {
      _markOptimisticFailed(roomId, clientMsgId);
    }
  }

  Future<void> retryMessage(String roomId, String clientMessageId) async {
    final timeline = state.timelines[roomId];
    if (timeline == null) return;
    final existing = timeline.messages.where(
      (m) => m.clientMessageId == clientMessageId,
    );
    if (existing.isEmpty) return;
    await sendMessage(
      roomId,
      existing.first.body,
      existingClientMessageId: clientMessageId,
    );
  }

  void sendTyping(String roomId, bool isTyping) {
    _ws.sendTyping(roomId, isTyping);
  }

  Future<void> markVisibleMessagesRead(
    String roomId,
    List<ChatMessage> visibleMessages,
  ) async {
    if (state.activeRoomId != roomId) return;
    final timeline = state.timelines[roomId];
    if (timeline == null) return;

    ChatMessage? maxVisible;
    for (final msg in visibleMessages) {
      if (msg.isOptimistic || msg.seq <= timeline.lastReadSeq) {
        continue;
      }
      if (maxVisible == null || msg.seq > maxVisible.seq) {
        maxVisible = msg;
      }
    }
    if (maxVisible == null) return;

    final updatedTimeline = timeline.copyWith(lastReadSeq: maxVisible.seq);
    final updatedRooms = [
      for (final r in state.rooms)
        if (r.id == roomId) r.copyWith(lastReadSeq: maxVisible.seq, unreadCount: 0) else r,
    ];
    state = state.copyWith(
      rooms: updatedRooms,
      timelines: {...state.timelines, roomId: updatedTimeline},
    );

    // The room is read to the end, so its chat notification is read too.
    final room = state.rooms.where((r) => r.id == roomId).firstOrNull;
    if (room != null && maxVisible.seq >= room.latestSeq) {
      unawaited(
        ref
            .read(notificationsControllerProvider.notifier)
            .markChatRoomRead(roomId),
      );
    }

    if (_ws.isConnected) {
      _ws.sendReadUpdate(roomId, maxVisible.messageId);
    } else {
      try {
        await _api.updateReadCursor(roomId, maxVisible.messageId);
      } catch (_) {
        // Non-fatal; next sync will reconcile
      }
    }
  }

  void _onWsEvent(ChatWsEvent event) {
    switch (event) {
      case WsStatusChangedEvent(:final status, :final reason):
        state = state.copyWith(wsStatus: status, wsStatusReason: reason);
      case WsAuthOkEvent():
        final active = state.activeRoomId;
        if (active != null) {
          final t = state.timelines[active];
          _ws.syncRoom(active, afterSeq: t?.lastContiguousSeq ?? 0);
        }
        syncAllRooms();
      case WsRoomAddedEvent(:final roomId):
        _handleRoomAdded(roomId);
      case WsMessageNewEvent(:final message):
        _applyConfirmedMessage(message.roomId, message);
      case WsMessageUpdatedEvent(:final message):
        _applyInPlaceMutation(message);
      case WsMessageDeletedEvent(:final message):
        _applyInPlaceMutation(message);
      case WsAckEvent(:final refId, :final roomId, :final lastReadSeq, :final unreadCount):
        _ws.consumePendingClientMessageId(refId);
        if (roomId != null && lastReadSeq != null) {
          final updatedRooms = [
            for (final r in state.rooms)
              if (r.id == roomId)
                r.copyWith(
                  lastReadSeq: lastReadSeq,
                  unreadCount: unreadCount ?? r.unreadCount,
                )
              else
                r,
          ];
          state = state.copyWith(rooms: updatedRooms);
        }
      case WsRoomSyncedEvent(:final roomId, :final syncedUpToSeq):
        final t = state.timelines[roomId];
        if (t != null) {
          final nextSynced = syncedUpToSeq > t.syncedUpToSeq
              ? syncedUpToSeq
              : t.syncedUpToSeq;
          final nextContig = computeLastContiguousSeq(
            t.messages,
            syncedUpToSeq: nextSynced,
          );
          state = state.copyWith(
            timelines: {
              ...state.timelines,
              roomId: t.copyWith(
                syncedUpToSeq: nextSynced,
                lastContiguousSeq: nextContig,
              ),
            },
          );
        }
      case WsHeartbeatEvent(:final latestSeqByRoom, :final knownRooms):
        final known = state.rooms.map((r) => r.id).toSet();
        for (final roomId in knownRooms) {
          if (known.contains(roomId)) continue;
          final now = DateTime.now();
          final last = _lastUnknownRoomRefresh;
          if (last != null && now.difference(last) < _unknownRoomRefreshThrottle) {
            break;
          }
          _lastUnknownRoomRefresh = now;
          _handleRoomAdded(roomId);
          break;
        }
        final active = state.activeRoomId;
        if (active != null) {
          final latest = latestSeqByRoom[active] ?? 0;
          final t = state.timelines[active];
          if (t != null && latest > t.lastContiguousSeq) {
            _ws.syncRoom(active, afterSeq: t.lastContiguousSeq);
          }
        }
      case WsTypingUpdateEvent(:final roomId, :final userId, :final fullName, :final isTyping):
        final currentUserId = ref.read(authControllerProvider).user?.id;
        if (userId == currentUserId) return;
        final t = state.timelines[roomId];
        if (t == null) return;
        final nextTyping = Map<String, String>.from(t.typingUsers);
        final key = '$roomId:$userId';
        _typingTimers[key]?.cancel();
        if (isTyping) {
          nextTyping[userId] = fullName;
          _typingTimers[key] = Timer(const Duration(seconds: 4), () {
            final latestT = state.timelines[roomId];
            if (latestT == null) return;
            final cleaned = Map<String, String>.from(latestT.typingUsers)
              ..remove(userId);
            state = state.copyWith(
              timelines: {
                ...state.timelines,
                roomId: latestT.copyWith(typingUsers: cleaned),
              },
            );
          });
        } else {
          nextTyping.remove(userId);
        }
        state = state.copyWith(
          timelines: {...state.timelines, roomId: t.copyWith(typingUsers: nextTyping)},
        );
      case WsReadReceiptEvent():
        break;
      case WsAccessRevokedEvent(:final roomId):
        if (roomId != null) {
          final updatedRooms = state.rooms.where((r) => r.id != roomId).toList();
          final t = state.timelines[roomId];
          state = state.copyWith(
            rooms: updatedRooms,
            timelines: {
              ...state.timelines,
              if (t != null)
                roomId: t.copyWith(
                  isNotFound: true,
                  errorMessage: 'Access to this chat room was revoked.',
                ),
            },
          );
        }
      case WsErrorEvent(:final refId, :final roomId):
        final failedClientMsgId = _ws.consumePendingClientMessageId(refId);
        if (failedClientMsgId != null && roomId != null) {
          _markOptimisticFailed(roomId, failedClientMsgId);
        }
    }
  }

  void _applyConfirmedMessage(String roomId, ChatMessage message) {
    final currentUserId = ref.read(authControllerProvider).user?.id;
    final t = state.timelines[roomId];
    if (t != null) {
      final needsSync = shouldSyncForGap(
        incomingSeq: message.seq,
        lastContiguousSeq: t.lastContiguousSeq,
        syncedUpToSeq: t.syncedUpToSeq,
      );
      final merged = mergeAndSortMessages(t.messages, [message]);
      final nextContig = computeLastContiguousSeq(
        merged,
        syncedUpToSeq: t.syncedUpToSeq,
      );
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          roomId: t.copyWith(
            messages: merged,
            lastContiguousSeq: nextContig,
          ),
        },
      );
      if (needsSync && _ws.isConnected) {
        _ws.syncRoom(roomId, afterSeq: t.lastContiguousSeq);
      }
    }

    final isFromOther =
        !message.isSystem && message.senderUserId != currentUserId;
    final isRoomOpen = state.activeRoomId == roomId;
    final updatedRooms = [
      for (final r in state.rooms)
        if (r.id == roomId)
          r.copyWith(
            lastMessage: message,
            latestSeq: message.seq > r.latestSeq ? message.seq : r.latestSeq,
            unreadCount: (isFromOther && !isRoomOpen)
                ? r.unreadCount + 1
                : r.unreadCount,
            updatedAt: message.createdAt,
          )
        else
          r,
    ];
    state = state.copyWith(rooms: updatedRooms);
  }

  static const int maxAttachmentBytes = 10 * 1024 * 1024;
  static const Set<String> allowedAttachmentMimeTypes = {
    'image/png',
    'image/jpeg',
    'image/webp',
    'application/pdf',
    'text/plain',
  };

  Future<ChatMessage> editMessage(
    String roomId,
    String messageId,
    String body, {
    int? expectedVersion,
  }) async {
    final updated = await _api.editMessage(
      roomId,
      messageId,
      body,
      expectedVersion: expectedVersion,
    );
    _applyInPlaceMutation(updated);
    return updated;
  }

  Future<ChatMessage> deleteMessage(String roomId, String messageId) async {
    final deleted = await _api.deleteMessage(roomId, messageId);
    _applyInPlaceMutation(deleted);
    return deleted;
  }

  Future<ChatMessagePage> searchMessages(
    String roomId,
    String query, {
    int? beforeSeq,
    int limit = 20,
  }) {
    return _api.searchMessages(roomId, query, beforeSeq: beforeSeq, limit: limit);
  }

  Future<ChatMessage> uploadAndSendAttachment(
    String roomId, {
    required String fileName,
    required String contentType,
    required List<int> bytes,
    String caption = '',
    void Function(double progress)? onProgress,
  }) async {
    final normalizedMime = contentType.split(';').first.trim().toLowerCase();
    if (!allowedAttachmentMimeTypes.contains(normalizedMime)) {
      throw const ApiException(
        statusCode: 400,
        title: 'Unsupported File Type',
        detail: 'Allowed types: PNG, JPEG, WebP, PDF, and plain text.',
      );
    }
    if (bytes.isEmpty || bytes.length > maxAttachmentBytes) {
      throw const ApiException(
        statusCode: 400,
        title: 'Invalid File Size',
        detail: 'Attachment must be between 1 byte and 10 MB.',
      );
    }
    final presigned = await _api.presignAttachment(
      roomId,
      fileName: fileName,
      contentType: normalizedMime,
      sizeBytes: bytes.length,
    );
    await _api.uploadBytesToPresignedUrl(
      presigned.uploadUrl,
      bytes,
      normalizedMime,
      onProgress: (sent, total) {
        if (onProgress != null && total > 0) {
          onProgress((sent / total).clamp(0.0, 1.0));
        }
      },
    );
    final clientMsgId = generateUuidV4();
    final sentMsg = await _api.sendMessage(
      roomId,
      body: caption.trim(),
      clientMessageId: clientMsgId,
      attachmentIds: [presigned.attachmentId],
    );
    _applyConfirmedMessage(roomId, sentMsg);
    return sentMsg;
  }

  void _applyInPlaceMutation(ChatMessage message) {
    final t = state.timelines[message.roomId];
    if (t != null) {
      final merged = mergeAndSortMessages(t.messages, [message]);
      state = state.copyWith(
        timelines: {
          ...state.timelines,
          message.roomId: t.copyWith(messages: merged),
        },
      );
    }
    final updatedRooms = [
      for (final r in state.rooms)
        if (r.id == message.roomId &&
            r.lastMessage?.messageId == message.messageId)
          r.copyWith(lastMessage: message)
        else
          r,
    ];
    state = state.copyWith(rooms: updatedRooms);
  }

  void _markOptimisticFailed(String roomId, String clientMessageId) {
    final t = state.timelines[roomId];
    if (t == null) return;
    final updated = [
      for (final m in t.messages)
        if (m.clientMessageId == clientMessageId)
          m.copyWith(deliveryStatus: MessageDeliveryStatus.failed)
        else
          m,
    ];
    state = state.copyWith(
      timelines: {...state.timelines, roomId: t.copyWith(messages: updated)},
    );
  }
}

final chatControllerProvider =
    NotifierProvider<ChatController, ChatRoomsState>(ChatController.new);
