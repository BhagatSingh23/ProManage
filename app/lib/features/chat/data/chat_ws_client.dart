import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/config/app_config.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/chat/data/chat_api.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';

enum WsConnectionStatus {
  disconnected,
  connecting,
  connected,
  reconnecting,
  authRejected,
  revoked,
}

Duration computeBackoffWithJitter(int attempt, {Random? random}) {
  final rng = random ?? Random();
  final expMs = min(30000, 500 * (1 << min(attempt, 10)));
  final jitterFactor = 0.75 + (rng.nextDouble() * 0.5);
  return Duration(milliseconds: max(200, (expMs * jitterFactor).round()));
}

String buildChatWsUri(String apiBaseUrl) {
  final parsed = Uri.parse(apiBaseUrl);
  final wsScheme = parsed.scheme == 'https' ? 'wss' : 'ws';
  final basePath = parsed.path.endsWith('/')
      ? parsed.path.substring(0, parsed.path.length - 1)
      : parsed.path;
  return parsed.replace(scheme: wsScheme, path: '$basePath/ws/chat').toString();
}

abstract class ChatSocketTransport {
  Stream<String> get messages;
  Future<void> get done;
  int? get closeCode;
  void send(String text);
  Future<void> close([int? code, String? reason]);
}

class IoChatSocketTransport implements ChatSocketTransport {
  final WebSocket _socket;
  final StreamController<String> _messages = StreamController<String>.broadcast();
  final Completer<void> _done = Completer<void>();

  IoChatSocketTransport._(this._socket) {
    _socket.listen(
      (data) {
        if (data is String && !_messages.isClosed) {
          _messages.add(data);
        }
      },
      onError: (Object err, StackTrace st) {
        if (!_messages.isClosed) {
          _messages.addError(err, st);
        }
        if (!_done.isCompleted) {
          _done.complete();
        }
      },
      onDone: () {
        if (!_messages.isClosed) {
          _messages.close();
        }
        if (!_done.isCompleted) {
          _done.complete();
        }
      },
      cancelOnError: false,
    );
  }

  static Future<IoChatSocketTransport> connect(String uri) async {
    final socket = await WebSocket.connect(uri);
    return IoChatSocketTransport._(socket);
  }

  @override
  Stream<String> get messages => _messages.stream;

  @override
  Future<void> get done => _done.future;

  @override
  int? get closeCode => _socket.closeCode;

  @override
  void send(String text) {
    _socket.add(text);
  }

  @override
  Future<void> close([int? code, String? reason]) async {
    try {
      await _socket.close(code ?? WebSocketStatus.normalClosure, reason);
    } catch (_) {
      // Ignore close errors on already-closed sockets
    }
  }
}

sealed class ChatWsEvent {
  const ChatWsEvent();
}

class WsStatusChangedEvent extends ChatWsEvent {
  final WsConnectionStatus status;
  final String? reason;
  const WsStatusChangedEvent(this.status, [this.reason]);
}

class WsAuthOkEvent extends ChatWsEvent {
  final String userId;
  final String sessionId;
  const WsAuthOkEvent({required this.userId, required this.sessionId});
}

class WsMessageNewEvent extends ChatWsEvent {
  final ChatMessage message;
  const WsMessageNewEvent(this.message);
}

class WsMessageUpdatedEvent extends ChatWsEvent {
  final ChatMessage message;
  const WsMessageUpdatedEvent(this.message);
}

class WsMessageDeletedEvent extends ChatWsEvent {
  final ChatMessage message;
  const WsMessageDeletedEvent(this.message);
}

class WsAckEvent extends ChatWsEvent {
  final String? refId;
  final String? roomId;
  final String? messageId;
  final int? seq;
  final bool duplicate;
  final int? lastReadSeq;
  final int? unreadCount;

  const WsAckEvent({
    this.refId,
    this.roomId,
    this.messageId,
    this.seq,
    this.duplicate = false,
    this.lastReadSeq,
    this.unreadCount,
  });
}

class WsRoomSyncedEvent extends ChatWsEvent {
  final String roomId;
  final int syncedUpToSeq;
  const WsRoomSyncedEvent({required this.roomId, required this.syncedUpToSeq});
}

class WsTypingUpdateEvent extends ChatWsEvent {
  final String roomId;
  final String userId;
  final String fullName;
  final bool isTyping;
  const WsTypingUpdateEvent({
    required this.roomId,
    required this.userId,
    required this.fullName,
    required this.isTyping,
  });
}

class WsReadReceiptEvent extends ChatWsEvent {
  final String roomId;
  final String userId;
  final int lastReadSeq;
  const WsReadReceiptEvent({
    required this.roomId,
    required this.userId,
    required this.lastReadSeq,
  });
}

class WsHeartbeatEvent extends ChatWsEvent {
  final Map<String, int> latestSeqByRoom;
  final List<String> knownRooms;
  const WsHeartbeatEvent(this.latestSeqByRoom, {this.knownRooms = const []});
}

class WsRoomAddedEvent extends ChatWsEvent {
  final String roomId;
  final String? roomName;
  const WsRoomAddedEvent({required this.roomId, this.roomName});
}

class WsAccessRevokedEvent extends ChatWsEvent {
  final String? roomId;
  final String reason;
  const WsAccessRevokedEvent({this.roomId, required this.reason});
}

class WsErrorEvent extends ChatWsEvent {
  final String? refId;
  final String code;
  final int? status;
  final String? roomId;
  final String message;
  const WsErrorEvent({
    this.refId,
    required this.code,
    this.status,
    this.roomId,
    required this.message,
  });
}

typedef TransportConnector = Future<ChatSocketTransport> Function(String wsUri);

class ChatWsClient {
  final Future<String> Function() _fetchTicket;
  final String _wsUri;
  final TransportConnector _connector;
  final Random _random;
  final Map<String, String> _pendingSendClientMsgIds = {};

  final StreamController<ChatWsEvent> _events =
      StreamController<ChatWsEvent>.broadcast();

  ChatSocketTransport? _transport;
  StreamSubscription<String>? _sub;
  Timer? _reconnectTimer;
  WsConnectionStatus _status = WsConnectionStatus.disconnected;
  bool _disposed = false;
  bool _shouldReconnect = false;
  bool _terminalStop = false;
  int _reconnectAttempt = 0;

  ChatWsClient({
    required Future<String> Function() fetchTicket,
    required String wsUri,
    TransportConnector? connector,
    Random? random,
    // ignore: prefer_initializing_formals
  }) : _fetchTicket = fetchTicket,
       // ignore: prefer_initializing_formals
       _wsUri = wsUri,
       _connector = connector ?? IoChatSocketTransport.connect,
       _random = random ?? Random();

  Stream<ChatWsEvent> get events => _events.stream;
  WsConnectionStatus get status => _status;

  void _setStatus(WsConnectionStatus next, [String? reason]) {
    if (_status == next && reason == null) {
      return;
    }
    _status = next;
    if (!_events.isClosed) {
      _events.add(WsStatusChangedEvent(next, reason));
    }
  }

  Future<void> connect() async {
    if (_disposed) {
      return;
    }
    _reconnectTimer?.cancel();
    _shouldReconnect = true;
    _terminalStop = false;
    await _openConnection();
  }

  Future<void> _openConnection() async {
    if (_disposed || _terminalStop || !_shouldReconnect) {
      return;
    }
    _setStatus(
      _reconnectAttempt == 0
          ? WsConnectionStatus.connecting
          : WsConnectionStatus.reconnecting,
    );

    try {
      final ticket = await _fetchTicket();
      if (_disposed || _terminalStop || !_shouldReconnect) {
        return;
      }
      final transport = await _connector(_wsUri);
      if (_disposed || _terminalStop || !_shouldReconnect) {
        await transport.close();
        return;
      }
      _transport = transport;
      _sub = transport.messages.listen(
        _handleIncoming,
        onError: (_) => _handleDisconnect(transport.closeCode),
        onDone: () => _handleDisconnect(transport.closeCode),
      );
      _sendFrame('auth', {'ticket': ticket});
    } on ApiException catch (e) {
      if (e.statusCode == 401 || e.statusCode == 403) {
        _terminalStop = true;
        _shouldReconnect = false;
        _setStatus(WsConnectionStatus.authRejected, e.detail);
        return;
      }
      _scheduleReconnect();
    } catch (_) {
      _scheduleReconnect();
    }
  }

  void _handleIncoming(String raw) {
    try {
      final decoded = jsonDecode(raw) as Map<String, dynamic>;
      final type = decoded['type'] as String? ?? '';
      final payload = decoded['payload'] as Map<String, dynamic>? ?? const {};

      switch (type) {
        case 'auth.ok':
          _reconnectAttempt = 0;
          _setStatus(WsConnectionStatus.connected);
          _events.add(
            WsAuthOkEvent(
              userId: payload['userId'] as String? ?? '',
              sessionId: payload['sessionId'] as String? ?? '',
            ),
          );
        case 'message.new':
          _events.add(WsMessageNewEvent(ChatMessage.fromJson(payload)));
        case 'message.updated':
          _events.add(WsMessageUpdatedEvent(ChatMessage.fromJson(payload)));
        case 'message.deleted':
          _events.add(WsMessageDeletedEvent(ChatMessage.fromJson(payload)));
        case 'ack':
          final refId = payload['refId'] as String?;
          if (refId != null) {
            _pendingSendClientMsgIds.remove(refId);
          }
          _events.add(
            WsAckEvent(
              refId: refId,
              roomId: payload['roomId'] as String?,
              messageId: payload['messageId'] as String?,
              seq: (payload['seq'] as num?)?.toInt(),
              duplicate: payload['duplicate'] as bool? ?? false,
              lastReadSeq: (payload['lastReadSeq'] as num?)?.toInt(),
              unreadCount: (payload['unreadCount'] as num?)?.toInt(),
            ),
          );
        case 'room.synced':
          _events.add(
            WsRoomSyncedEvent(
              roomId: payload['roomId'] as String,
              syncedUpToSeq: (payload['syncedUpToSeq'] as num?)?.toInt() ?? 0,
            ),
          );
        case 'typing.update':
          _events.add(
            WsTypingUpdateEvent(
              roomId: payload['roomId'] as String,
              userId: payload['userId'] as String,
              fullName: payload['fullName'] as String? ?? 'Member',
              isTyping: payload['isTyping'] as bool? ?? false,
            ),
          );
        case 'read.receipt':
          _events.add(
            WsReadReceiptEvent(
              roomId: payload['roomId'] as String,
              userId: payload['userId'] as String,
              lastReadSeq: (payload['lastReadSeq'] as num?)?.toInt() ?? 0,
            ),
          );
        case 'heartbeat':
          final rawMap =
              payload['latestSeqByRoom'] as Map<String, dynamic>? ?? const {};
          final parsed = <String, int>{
            for (final entry in rawMap.entries)
              entry.key: (entry.value as num).toInt(),
          };
          final knownRooms = <String>[
            for (final id in payload['knownRooms'] as List<dynamic>? ?? const [])
              id.toString(),
          ];
          _events.add(WsHeartbeatEvent(parsed, knownRooms: knownRooms));
        case 'room.added':
          final roomId = payload['roomId'] as String?;
          if (roomId != null) {
            _events.add(
              WsRoomAddedEvent(
                roomId: roomId,
                roomName: payload['roomName'] as String?,
              ),
            );
          }
        case 'access.revoked':
          final reason = payload['reason'] as String? ?? 'access_revoked';
          _events.add(
            WsAccessRevokedEvent(
              roomId: payload['roomId'] as String?,
              reason: reason,
            ),
          );
          if (reason == 'user_suspended') {
            _terminalStop = true;
            _shouldReconnect = false;
            _setStatus(WsConnectionStatus.revoked, reason);
          }
        case 'error':
          final code = payload['code'] as String? ?? 'ERROR';
          final message = payload['message'] as String? ?? 'WebSocket error';
          final status = (payload['status'] as num?)?.toInt();
          final refId = payload['refId'] as String?;
          _events.add(
            WsErrorEvent(
              refId: refId,
              code: code,
              status: status,
              roomId: payload['roomId'] as String?,
              message: message,
            ),
          );
          if (code == 'UNAUTHORIZED' || code == 'ACCOUNT_SUSPENDED') {
            _terminalStop = true;
            _shouldReconnect = false;
            _setStatus(
              code == 'ACCOUNT_SUSPENDED'
                  ? WsConnectionStatus.revoked
                  : WsConnectionStatus.authRejected,
              message,
            );
          }
      }
    } catch (_) {
      // Ignore malformed server frames
    }
  }

  void _handleDisconnect(int? closeCode) {
    _sub?.cancel();
    _sub = null;
    _transport = null;
    if (_disposed) {
      return;
    }
    if (closeCode == 4401) {
      _terminalStop = true;
      _shouldReconnect = false;
      _setStatus(WsConnectionStatus.authRejected, 'Authentication rejected');
      return;
    }
    if (closeCode == 4403) {
      _terminalStop = true;
      _shouldReconnect = false;
      _setStatus(WsConnectionStatus.revoked, 'Access revoked');
      return;
    }
    if (_terminalStop || !_shouldReconnect) {
      if (!_terminalStop) {
        _setStatus(WsConnectionStatus.disconnected);
      }
      return;
    }
    _scheduleReconnect();
  }

  void _scheduleReconnect() {
    if (_disposed || _terminalStop || !_shouldReconnect) {
      return;
    }
    _reconnectTimer?.cancel();
    final delay = computeBackoffWithJitter(_reconnectAttempt, random: _random);
    _reconnectAttempt++;
    _setStatus(WsConnectionStatus.reconnecting);
    _reconnectTimer = Timer(delay, _openConnection);
  }

  String _sendFrame(String type, Map<String, dynamic> payload) {
    final id = generateUuidV4(_random);
    final envelope = jsonEncode({
      'type': type,
      'id': id,
      'ts': DateTime.now().toUtc().toIso8601String(),
      'payload': payload,
    });
    _transport?.send(envelope);
    return id;
  }

  bool get isConnected =>
      _status == WsConnectionStatus.connected && _transport != null;

  void syncRoom(String roomId, {int? afterSeq}) {
    if (!isConnected) return;
    _sendFrame('room.sync', {
      'roomId': roomId,
      'afterSeq': ?afterSeq,
    });
  }

  void focusRoom(String? roomId) {
    if (!isConnected) return;
    _sendFrame('room.focus', {
      'roomId': roomId,
    });
  }

  void syncRooms(Map<String, int> afterSeqByRoom) {
    if (!isConnected || afterSeqByRoom.isEmpty) return;
    _sendFrame('room.sync', {
      'rooms': [
        for (final e in afterSeqByRoom.entries)
          {'roomId': e.key, 'afterSeq': e.value},
      ],
    });
  }

  String? sendMessage({
    required String roomId,
    required String body,
    required String clientMessageId,
    String? replyToMessageId,
  }) {
    if (!isConnected) return null;
    final refId = _sendFrame('message.send', {
      'roomId': roomId,
      'body': body,
      'clientMessageId': clientMessageId,
      'replyToMessageId': ?replyToMessageId,
    });
    _pendingSendClientMsgIds[refId] = clientMessageId;
    return refId;
  }

  String? consumePendingClientMessageId(String? refId) {
    if (refId == null) return null;
    return _pendingSendClientMsgIds.remove(refId);
  }

  void sendTyping(String roomId, bool isTyping) {
    if (!isConnected) return;
    _sendFrame(isTyping ? 'typing.start' : 'typing.stop', {'roomId': roomId});
  }

  void sendReadUpdate(String roomId, String lastReadMessageId) {
    if (!isConnected) return;
    _sendFrame('read.update', {
      'roomId': roomId,
      'lastReadMessageId': lastReadMessageId,
    });
  }

  Future<void> disconnect() async {
    _shouldReconnect = false;
    _reconnectTimer?.cancel();
    await _sub?.cancel();
    _sub = null;
    await _transport?.close();
    _transport = null;
    if (!_terminalStop) {
      _setStatus(WsConnectionStatus.disconnected);
    }
  }

  Future<void> dispose() async {
    _disposed = true;
    await disconnect();
    await _events.close();
  }
}

final wsConnectorProvider = Provider<TransportConnector>((ref) {
  return IoChatSocketTransport.connect;
});

final chatWsClientProvider = Provider<ChatWsClient>((ref) {
  final api = ref.watch(chatApiProvider);
  final config = ref.watch(appConfigProvider);
  final connector = ref.watch(wsConnectorProvider);
  final client = ChatWsClient(
    fetchTicket: api.fetchWsTicket,
    wsUri: buildChatWsUri(config.apiBaseUrl),
    connector: connector,
  );
  ref.onDispose(() {
    client.dispose();
  });
  return client;
});
