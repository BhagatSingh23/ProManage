import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_api.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';
import 'package:promanage_app/features/chat/presentation/chat_room_screen.dart';
import 'package:promanage_app/features/chat/presentation/chats_screen.dart';

class FakeTransport implements ChatSocketTransport {
  final StreamController<String> _incoming = StreamController<String>.broadcast();
  final Completer<void> _done = Completer<void>();
  final List<String> sentFrames = [];
  int? _closeCode;

  @override
  Stream<String> get messages => _incoming.stream;

  @override
  Future<void> get done => _done.future;

  @override
  int? get closeCode => _closeCode;

  @override
  void send(String text) => sentFrames.add(text);

  void emitServerFrame(Map<String, dynamic> frame) {
    _incoming.add(jsonEncode(frame));
  }

  void simulateServerClose(int code) {
    _closeCode = code;
    if (!_incoming.isClosed) _incoming.close();
    if (!_done.isCompleted) _done.complete();
  }

  @override
  Future<void> close([int? code, String? reason]) async {
    _closeCode = code;
    if (!_incoming.isClosed) await _incoming.close();
    if (!_done.isCompleted) _done.complete();
  }
}

class FakeAuthController extends AuthController {
  final AuthState initial;
  FakeAuthController(this.initial);

  @override
  AuthState build() => initial;
}

class MutableAuthController extends AuthController {
  final AuthState initial;
  MutableAuthController(this.initial);

  @override
  AuthState build() => initial;

  void emit(AuthState next) => state = next;
}

class FakeChatApi extends ChatApi {
  List<ChatRoomSummary> roomsToReturn;
  final ChatRoomDetail? detailToReturn;
  ChatMessagePage? pageToReturn;
  final ApiException? errorToThrow;
  final List<String> sentClientMessageIds = [];
  int ticketCalls = 0;
  int listRoomsCalls = 0;

  FakeChatApi({
    List<ChatRoomSummary> roomsToReturn = const [],
    this.detailToReturn,
    this.pageToReturn,
    this.errorToThrow,
  }) : roomsToReturn = List.of(roomsToReturn),
       super(Dio());

  @override
  Future<String> fetchWsTicket() async {
    ticketCalls++;
    return 'ticket-$ticketCalls';
  }

  @override
  Future<ChatRoomsPage> listRoomsPage({int page = 0, int size = 50}) async {
    final items = await listRooms();
    return ChatRoomsPage(items: items, totalCount: items.length, hasMore: false);
  }

  @override
  Future<List<ChatRoomSummary>> listRooms() async {
    listRoomsCalls++;
    if (errorToThrow != null) throw errorToThrow!;
    return roomsToReturn;
  }

  @override
  Future<ChatRoomDetail> getRoom(String roomId) async {
    if (errorToThrow != null) throw errorToThrow!;
    return detailToReturn!;
  }

  @override
  Future<ChatMessagePage> listMessages(
    String roomId, {
    int? beforeSeq,
    int? afterSeq,
    int limit = 50,
  }) async {
    if (errorToThrow != null) throw errorToThrow!;
    return pageToReturn!;
  }

  @override
  Future<ChatMessage> sendMessage(
    String roomId, {
    required String body,
    String? replyToMessageId,
    required String clientMessageId,
    List<String>? attachmentIds,
  }) async {
    sentClientMessageIds.add(clientMessageId);
    return ChatMessage(
      messageId: 'srv-$clientMessageId',
      clientMessageId: clientMessageId,
      roomId: roomId,
      seq: sentClientMessageIds.length,
      senderType: 'USER',
      senderUserId: 'u1',
      senderName: 'Alice',
      body: body,
      createdAt: DateTime.utc(2026, 12, 9, 10, 0),
    );
  }
}

void main() {
  group('ChatTimelineReducer & gap rules', () {
    test('dedupes by messageId, reconciles optimistic by clientMessageId, and sorts by seq', () {
      final t0 = DateTime.utc(2026, 12, 9, 10, 0);
      final existing = [
        ChatMessage(
          messageId: 'm2',
          roomId: 'r1',
          seq: 2,
          senderType: 'USER',
          body: 'second',
          createdAt: t0,
        ),
        ChatMessage(
          messageId: 'local-c1',
          clientMessageId: 'c1',
          roomId: 'r1',
          seq: 0,
          senderType: 'USER',
          body: 'optimistic',
          createdAt: t0,
          isOptimistic: true,
          deliveryStatus: MessageDeliveryStatus.sending,
        ),
      ];
      final incoming = [
        ChatMessage(
          messageId: 'm1',
          roomId: 'r1',
          seq: 1,
          senderType: 'USER',
          body: 'first',
          createdAt: t0,
        ),
        ChatMessage(
          messageId: 'm2',
          roomId: 'r1',
          seq: 2,
          senderType: 'USER',
          body: 'second',
          createdAt: t0,
        ),
        ChatMessage(
          messageId: 'm3',
          clientMessageId: 'c1',
          roomId: 'r1',
          seq: 3,
          senderType: 'USER',
          body: 'optimistic',
          createdAt: t0,
        ),
      ];

      final merged = mergeAndSortMessages(existing, incoming);
      expect(merged.map((m) => m.messageId).toList(), ['m1', 'm2', 'm3']);
      expect(merged.map((m) => m.seq).toList(), [1, 2, 3]);
      expect(merged.last.isOptimistic, isFalse);
    });

    test('gap rule treats holes <= syncedUpToSeq as permanent and syncs only above syncedUpToSeq', () {
      expect(
        shouldSyncForGap(incomingSeq: 4, lastContiguousSeq: 2, syncedUpToSeq: 5),
        isFalse,
      );
      expect(
        shouldSyncForGap(incomingSeq: 7, lastContiguousSeq: 5, syncedUpToSeq: 5),
        isTrue,
      );
      expect(
        shouldSyncForGap(incomingSeq: 6, lastContiguousSeq: 5, syncedUpToSeq: 5),
        isFalse,
      );
    });
  });

  group('ChatWsClient', () {
    test('fetches a fresh ticket on every connect and sends first-frame auth', () async {
      var ticketCalls = 0;
      final transports = <FakeTransport>[];
      final client = ChatWsClient(
        fetchTicket: () async => 't-${++ticketCalls}',
        wsUri: 'ws://127.0.0.1:8080/ws/chat',
        connector: (_) async {
          final t = FakeTransport();
          transports.add(t);
          return t;
        },
        random: Random(1),
      );

      await client.connect();
      expect(ticketCalls, 1);
      expect(transports.length, 1);
      final authFrame = jsonDecode(transports.first.sentFrames.first) as Map<String, dynamic>;
      expect(authFrame['type'], 'auth');
      expect((authFrame['payload'] as Map<String, dynamic>)['ticket'], 't-1');

      transports.first.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(Duration.zero);
      expect(client.status, WsConnectionStatus.connected);

      await client.disconnect();
      await client.connect();
      expect(ticketCalls, 2);
      final authFrame2 = jsonDecode(transports.last.sentFrames.first) as Map<String, dynamic>;
      expect((authFrame2['payload'] as Map<String, dynamic>)['ticket'], 't-2');
      await client.dispose();
    });

    test('computes exponential backoff with jitter within bounds', () {
      final d0 = computeBackoffWithJitter(0, random: Random(0));
      final d2 = computeBackoffWithJitter(2, random: Random(0));
      expect(d0.inMilliseconds, inInclusiveRange(375, 625));
      expect(d2.inMilliseconds, inInclusiveRange(1500, 2500));
    });

    test('stops retrying after auth rejection (401/4401) or revocation (4403)', () async {
      var ticketCalls = 0;
      final client401 = ChatWsClient(
        fetchTicket: () async {
          ticketCalls++;
          throw const ApiException(
            statusCode: 401,
            title: 'Unauthorized',
            detail: 'Unauthorized',
          );
        },
        wsUri: 'ws://127.0.0.1:8080/ws/chat',
      );
      await client401.connect();
      expect(client401.status, WsConnectionStatus.authRejected);
      expect(ticketCalls, 1);
      await client401.dispose();

      final t = FakeTransport();
      var connects = 0;
      final clientRevoked = ChatWsClient(
        fetchTicket: () async => 't',
        wsUri: 'ws://127.0.0.1:8080/ws/chat',
        connector: (_) async {
          connects++;
          return t;
        },
      );
      await clientRevoked.connect();
      t.simulateServerClose(4403);
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(clientRevoked.status, WsConnectionStatus.revoked);
      expect(connects, 1);
      await clientRevoked.dispose();
    });
  });

  group('ChatController optimistic retry & visible read marking', () {
    test('retry reuses the exact same clientMessageId', () async {
      final api = FakeChatApi(
        roomsToReturn: [
          ChatRoomSummary(
            id: 'r1',
            projectId: 'p1',
            roomType: ChatRoomType.team,
            name: 'Alpha',
            status: ChatRoomStatus.active,
            memberCount: 2,
            latestSeq: 0,
            lastReadSeq: 0,
            unreadCount: 0,
            updatedAt: DateTime.utc(2026, 12, 9),
          ),
        ],
      );
      final container = ProviderContainer(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuthController(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'a@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          chatApiProvider.overrideWithValue(api),
          chatWsClientProvider.overrideWithValue(
            ChatWsClient(
              fetchTicket: () async => 't',
              wsUri: 'ws://127.0.0.1:8080/ws/chat',
            ),
          ),
        ],
      );
      addTearDown(container.dispose);

      final notifier = container.read(chatControllerProvider.notifier);
      await notifier.sendMessage(
        'r1',
        'Hello',
        existingClientMessageId: 'fixed-cid-123',
      );
      await notifier.retryMessage('r1', 'fixed-cid-123');
      expect(api.sentClientMessageIds, ['fixed-cid-123', 'fixed-cid-123']);
    });

    test('reloads rooms after sign-out and sign-in as another user', () async {
      ChatRoomSummary room(String id, String name) => ChatRoomSummary(
        id: id,
        projectId: 'p1',
        roomType: ChatRoomType.team,
        name: name,
        status: ChatRoomStatus.active,
        memberCount: 2,
        latestSeq: 0,
        lastReadSeq: 0,
        unreadCount: 0,
        updatedAt: DateTime.utc(2026, 12, 9),
      );
      final api = FakeChatApi(roomsToReturn: [room('r-pm', 'Leadership')]);
      final auth = MutableAuthController(
        const AuthState(
          status: AuthStatus.authenticated,
          user: UserSummary(
            id: 'u-pm',
            email: 'pm@test.local',
            globalRole: 'PM',
            status: 'ACTIVE',
          ),
        ),
      );
      final container = ProviderContainer(
        overrides: [
          authControllerProvider.overrideWith(() => auth),
          chatApiProvider.overrideWithValue(api),
          chatWsClientProvider.overrideWithValue(
            ChatWsClient(
              fetchTicket: () async => 't',
              wsUri: 'ws://127.0.0.1:8080/ws/chat',
            ),
          ),
        ],
      );
      addTearDown(container.dispose);

      // The chat screen is open while the first user is signed in.
      final sub = container.listen(chatControllerProvider, (_, _) {});
      addTearDown(sub.close);
      await Future<void>.delayed(Duration.zero);
      expect(
        container.read(chatControllerProvider).rooms.single.name,
        'Leadership',
      );

      // Sign out: the login page closes the chat screen and its listener.
      sub.close();
      auth.emit(const AuthState.unauthenticated());
      await Future<void>.delayed(Duration.zero);

      api.roomsToReturn = [room('r-eng', 'Engineering')];
      auth.emit(
        const AuthState(
          status: AuthStatus.authenticated,
          user: UserSummary(
            id: 'u-emp',
            email: 'emp@test.local',
            globalRole: 'EMPLOYEE',
            status: 'ACTIVE',
          ),
        ),
      );
      await Future<void>.delayed(Duration.zero);
      // The new user opens the chat screen.
      final sub2 = container.listen(chatControllerProvider, (_, _) {});
      addTearDown(sub2.close);
      await Future<void>.delayed(Duration.zero);
      await Future<void>.delayed(Duration.zero);
      final state = container.read(chatControllerProvider);
      expect(state.isLoading, isFalse);
      expect(state.rooms.single.name, 'Engineering');
    });
  });

  group('ChatsScreen & ChatRoomScreen states', () {
    testWidgets('ChatsScreen renders empty, error, and active states', (tester) async {
      final emptyApi = FakeChatApi(roomsToReturn: const []);
      await tester.pumpWidget(
        ProviderScope(
          key: UniqueKey(),
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'a@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(emptyApi),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatsScreen()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('No chat rooms yet'), findsOneWidget);

      final activeApi = FakeChatApi(
        roomsToReturn: [
          ChatRoomSummary(
            id: 'r1',
            projectId: 'p1',
            roomType: ChatRoomType.team,
            name: 'Core Team',
            status: ChatRoomStatus.readOnly,
            memberCount: 3,
            latestSeq: 5,
            lastReadSeq: 3,
            unreadCount: 2,
            updatedAt: DateTime.utc(2026, 12, 9),
          ),
        ],
      );
      await tester.pumpWidget(
        ProviderScope(
          key: UniqueKey(),
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'a@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(activeApi),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatsScreen()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('Core Team'), findsOneWidget);
      expect(find.text('READ ONLY'), findsOneWidget);
      expect(find.text('2'), findsOneWidget);
    });

    testWidgets('ChatRoomScreen renders 404 error state and READ_ONLY banner', (tester) async {
      final errApi = FakeChatApi(
        errorToThrow: const ApiException(
          statusCode: 404,
          title: 'Not found',
          detail: 'Not found',
        ),
      );
      await tester.pumpWidget(
        ProviderScope(
          key: UniqueKey(),
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'a@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(errApi),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatRoomScreen(roomId: 'r-missing')),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('Not found'), findsOneWidget);
    });

    test('backoff caps at 30s base (+25% jitter) and stops retrying on access.revoked user_suspended', () async {
      final d20 = computeBackoffWithJitter(20, random: Random(0));
      expect(d20.inMilliseconds, inInclusiveRange(22500, 37500));

      final t = FakeTransport();
      var connects = 0;
      final client = ChatWsClient(
        fetchTicket: () async => 't',
        wsUri: 'ws://127.0.0.1:8080/ws/chat',
        connector: (_) async {
          connects++;
          return t;
        },
      );
      await client.connect();
      t.emitServerFrame({
        'type': 'access.revoked',
        'payload': {'roomId': 'r1', 'reason': 'user_suspended'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 30));
      expect(client.status, WsConnectionStatus.revoked);
      expect(connects, 1);
      await client.dispose();
    });

    test('read marking only moves forward and is ignored when the room is not active', () async {
      final t = FakeTransport();
      final api = FakeChatApi(
        roomsToReturn: [roomSummary()],
        detailToReturn: roomDetail(),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [message('m4', 4), message('m5', 5)],
          latestSeq: 5,
          hasMore: false,
        ),
      );
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      final notifier = container.read(chatControllerProvider.notifier);
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      await notifier.markVisibleMessagesRead('r1', [message('m5', 5)]);
      expect(container.read(chatControllerProvider).rooms.first.lastReadSeq, 2);

      await notifier.openRoom('r1');
      await notifier.markVisibleMessagesRead('r1', [message('m5', 5)]);
      expect(container.read(chatControllerProvider).timelines['r1']!.lastReadSeq, 5);

      await notifier.markVisibleMessagesRead('r1', [message('m4', 4)]);
      expect(container.read(chatControllerProvider).timelines['r1']!.lastReadSeq, 5);
    });

    test('unread increments for a room that is not open and not for the open room', () async {
      final t = FakeTransport();
      final api = FakeChatApi(
        roomsToReturn: [roomSummary()],
        detailToReturn: roomDetail(),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [message('m4', 4), message('m5', 5)],
          latestSeq: 5,
          hasMore: false,
        ),
      );
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      final notifier = container.read(chatControllerProvider.notifier);
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      t.emitServerFrame({
        'type': 'message.new',
        'payload': {
          'messageId': 'm6',
          'roomId': 'r1',
          'seq': 6,
          'senderType': 'USER',
          'senderUserId': 'u2',
          'body': 'unread msg',
          'createdAt': '2026-12-09T10:00:00Z',
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(container.read(chatControllerProvider).rooms.first.unreadCount, 1);

      await notifier.openRoom('r1');
      t.emitServerFrame({
        'type': 'message.new',
        'payload': {
          'messageId': 'm7',
          'roomId': 'r1',
          'seq': 7,
          'senderType': 'USER',
          'senderUserId': 'u2',
          'body': 'while open',
          'createdAt': '2026-12-09T10:01:00Z',
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(container.read(chatControllerProvider).rooms.first.unreadCount, 1);
    });

    test('loadOlderMessages prepends earlier pages in sequence order', () async {
      final t = FakeTransport();
      final api = FakeChatApi(
        roomsToReturn: [roomSummary()],
        detailToReturn: roomDetail(),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [message('m4', 4), message('m5', 5)],
          latestSeq: 5,
          hasMore: true,
        ),
      );
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      final notifier = container.read(chatControllerProvider.notifier);
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));

      await notifier.openRoom('r1');
      expect(container.read(chatControllerProvider).timelines['r1']!.hasMore, isTrue);

      api.pageToReturn = ChatMessagePage(
        roomId: 'r1',
        items: [message('m1', 1), message('m2', 2), message('m3', 3)],
        latestSeq: 5,
        hasMore: false,
      );
      await notifier.loadOlderMessages('r1');

      final timeline = container.read(chatControllerProvider).timelines['r1']!;
      expect(timeline.messages.map((m) => m.seq).toList(), [1, 2, 3, 4, 5]);
      expect(timeline.hasMore, isFalse);
    });

    test('app resume syncs the active room without reconnecting', () async {
      final t = FakeTransport();
      var connects = 0;
      final api = FakeChatApi(
        roomsToReturn: [roomSummary()],
        detailToReturn: roomDetail(),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [message('m4', 4), message('m5', 5)],
          latestSeq: 5,
          hasMore: false,
        ),
      );
      final container = buildChatContainer(
        api: api,
        transport: t,
        onConnect: () => connects++,
      );
      final notifier = container.read(chatControllerProvider.notifier);
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      await notifier.openRoom('r1');
      t.sentFrames.clear();

      final connectsBefore = connects;
      notifier.onAppResumed();
      expect(connects, connectsBefore);
      expect(t.sentFrames.any((frame) => frame.contains('"room.sync"')), isTrue);
    });

    test('logout disconnects the socket', () async {
      final t = FakeTransport();
      final api = FakeChatApi(roomsToReturn: [roomSummary()]);
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(container.read(chatWsClientProvider).status, WsConnectionStatus.connected);

      await container.read(chatWsClientProvider).disconnect();
      expect(container.read(chatWsClientProvider).status, WsConnectionStatus.disconnected);
    });

    test('a rejected ticket gets a fresh ticket when the client reconnects', () async {
      var connects = 0;
      final transports = <FakeTransport>[];
      final api = FakeChatApi(roomsToReturn: [roomSummary()]);
      final container = ProviderContainer(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuthController(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'a@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          chatApiProvider.overrideWithValue(api),
          wsConnectorProvider.overrideWithValue((_) async {
            connects++;
            final transport = FakeTransport();
            transports.add(transport);
            return transport;
          }),
        ],
      );
      addTearDown(container.dispose);
      final client = container.read(chatWsClientProvider);
      await client.connect();
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(api.ticketCalls, 1);

      transports.first.simulateServerClose(4401);
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(client.status, WsConnectionStatus.authRejected);

      await client.connect();
      await Future<void>.delayed(const Duration(milliseconds: 20));
      expect(api.ticketCalls, 2);
      expect(connects, 2);
      expect(client.status, isNot(WsConnectionStatus.authRejected));
    });

    testWidgets('ChatRoomScreen disables composer in READ_ONLY room, shows typing, and handles access.revoked', (tester) async {
      final t = FakeTransport();
      final roApi = FakeChatApi(
        roomsToReturn: [
          ChatRoomSummary(
            id: 'r-ro',
            projectId: 'p1',
            roomType: ChatRoomType.team,
            name: 'Archived Room',
            status: ChatRoomStatus.readOnly,
            memberCount: 2,
            latestSeq: 1,
            lastReadSeq: 1,
            unreadCount: 0,
            updatedAt: DateTime.utc(2026, 12, 9),
          ),
        ],
        detailToReturn: ChatRoomDetail(
          id: 'r-ro',
          projectId: 'p1',
          roomType: ChatRoomType.team,
          name: 'Archived Room',
          status: ChatRoomStatus.readOnly,
          latestSeq: 1,
          lastReadSeq: 1,
          unreadCount: 0,
          members: const [],
          createdAt: DateTime.utc(2026, 12, 9),
          updatedAt: DateTime.utc(2026, 12, 9),
        ),
        pageToReturn: ChatMessagePage(
          roomId: 'r-ro',
          items: [
            ChatMessage(
              messageId: 'm1',
              roomId: 'r-ro',
              seq: 1,
              senderType: 'USER',
              senderUserId: 'u2',
              senderName: 'Alice',
              body: 'Archived msg',
              createdAt: DateTime.utc(2026, 12, 9),
            ),
          ],
          latestSeq: 1,
          hasMore: false,
        ),
      );

      await tester.pumpWidget(
        ProviderScope(
          key: UniqueKey(),
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'a@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(roApi),
            wsConnectorProvider.overrideWithValue((_) async => t),
          ],
          child: const MaterialApp(home: ChatRoomScreen(roomId: 'r-ro')),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('This team is archived. Messages are read-only.'), findsOneWidget);
      expect(find.byType(TextField), findsNothing);
      expect(find.text('Send'), findsNothing);

      t.emitServerFrame({
        'type': 'typing.update',
        'payload': {
          'roomId': 'r-ro',
          'userId': 'u2',
          'fullName': 'Alice',
          'isTyping': true,
        },
      });
      await tester.pump(const Duration(milliseconds: 20));
      await tester.pump();
      expect(find.text('Alice typing...'), findsOneWidget);

      t.emitServerFrame({
        'type': 'access.revoked',
        'payload': {'roomId': 'r-ro', 'reason': 'membership_removed'},
      });
      await tester.pumpAndSettle();
      expect(find.text('Access to this chat room was revoked.'), findsOneWidget);
    });
  });

  group('Step A room discovery', () {
    test('auth.ok batch-syncs every room 20 per frame', () async {
      final t = FakeTransport();
      final api = FakeChatApi(
        roomsToReturn: [
          for (var i = 0; i < 25; i++)
            ChatRoomSummary(
              id: 'room-$i',
              projectId: 'p1',
              roomType: ChatRoomType.team,
              name: 'Room $i',
              status: ChatRoomStatus.active,
              memberCount: 2,
              latestSeq: 3,
              lastReadSeq: 0,
              unreadCount: 0,
              updatedAt: DateTime.utc(2026, 12, 9),
            ),
        ],
      );
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 50));

      final syncFrames = t.sentFrames
          .where((frame) => frame.contains('"rooms"'))
          .toList();
      expect(syncFrames.length, 2);
      expect('"roomId"'.allMatches(syncFrames.first).length, 20);
      expect('"roomId"'.allMatches(syncFrames.last).length, 5);
      expect(container.read(chatControllerProvider).rooms.length, 25);
    });

    test('room.added refetches the room list and syncs the new room', () async {
      final t = FakeTransport();
      final api = FakeChatApi(roomsToReturn: [roomSummary()]);
      final container = buildChatContainer(api: api, transport: t, onConnect: () {});
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.sentFrames.clear();

      api.roomsToReturn.add(roomSummary(id: 'r2', latestSeq: 0, lastReadSeq: 0));
      t.emitServerFrame({
        'type': 'room.added',
        'payload': {'roomId': 'r2', 'roomName': 'Beta'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 50));

      expect(container.read(chatControllerProvider).rooms.length, 2);
      expect(
        t.sentFrames.any(
          (frame) => frame.contains('"roomId":"r2"') && frame.contains('room.sync'),
        ),
        isTrue,
      );
    });

    test('heartbeat with an unknown room triggers one throttled refetch', () async {
      final t = FakeTransport();
      final api = FakeChatApi(roomsToReturn: [roomSummary()]);
      buildChatContainer(api: api, transport: t, onConnect: () {});
      await Future<void>.delayed(const Duration(milliseconds: 20));
      t.emitServerFrame({
        'type': 'auth.ok',
        'payload': {'userId': 'u1', 'sessionId': 's1'},
      });
      await Future<void>.delayed(const Duration(milliseconds: 20));
      final callsBefore = api.listRoomsCalls;

      t.emitServerFrame({
        'type': 'heartbeat',
        'payload': {
          'latestSeqByRoom': <String, int>{},
          'knownRooms': ['r-unknown'],
        },
      });
      t.emitServerFrame({
        'type': 'heartbeat',
        'payload': {
          'latestSeqByRoom': <String, int>{},
          'knownRooms': ['r-unknown'],
        },
      });
      await Future<void>.delayed(const Duration(milliseconds: 50));

      expect(api.listRoomsCalls, callsBefore + 1);
    });

    testWidgets('ChatsScreen has no manual refresh action', (tester) async {
      final api = FakeChatApi(roomsToReturn: [roomSummary()]);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'a@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(api),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatsScreen()),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.byTooltip('Refresh chats'), findsNothing);
      expect(find.byIcon(Icons.refresh), findsNothing);
    });

    testWidgets('ChatRoomScreen fits on a narrow phone screen', (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);
      final sentAt = DateTime.utc(2026, 12, 9);

      final api = FakeChatApi(
        roomsToReturn: [roomSummary()],
        detailToReturn: roomDetail(),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [
            ChatMessage(
              messageId: 'm1',
              roomId: 'r1',
              seq: 1,
              senderType: 'USER',
              senderUserId: 'u1',
              senderName: 'Aarav Mehta',
              body:
                  'A long message body that must wrap across several lines on '
                  'a narrow phone screen without any overflow problems.',
              createdAt: sentAt,
            ),
            ChatMessage(
              messageId: 'm2',
              roomId: 'r1',
              seq: 2,
              senderType: 'USER',
              senderUserId: 'u1',
              senderName:
                  'A Very Long Sender Display Name That Keeps Going On',
              body: 'Message with edit and delete buttons',
              createdAt: sentAt,
            ),
            ChatMessage(
              messageId: 'm3',
              roomId: 'r1',
              seq: 3,
              senderType: 'USER',
              senderUserId: 'u2',
              senderName: 'Meera Iyer',
              body: 'Deleted message',
              createdAt: sentAt,
              deletedAt: sentAt,
            ),
            ChatMessage(
              messageId: 'm4',
              roomId: 'r1',
              seq: 4,
              senderType: 'GITHUB',
              senderSnapshotName: 'octocat',
              body: 'octocat pushed 1 commit to main in acme/backend-api.',
              createdAt: sentAt,
              github: const ChatGithubMetadata(
                repoFullName: 'acme/backend-api',
                eventName: 'push',
                branch: 'main',
                url: 'https://github.com/acme/backend-api/tree/main',
                actorLogin: 'octocat',
                actorName: 'octocat',
              ),
            ),
            ChatMessage(
              messageId: 'm5',
              roomId: 'r1',
              seq: 5,
              senderType: 'USER',
              senderUserId: 'u1',
              senderName: 'Aarav Mehta',
              body: 'See the attached file.',
              createdAt: sentAt,
              attachments: const [
                ChatAttachment(
                  attachmentId: 'a1',
                  fileName:
                      'a very long attachment file name that should not break the layout.pdf',
                  contentType: 'application/pdf',
                  sizeBytes: 240347,
                  downloadUrl: 'https://example.test/cv.pdf',
                ),
              ],
            ),
          ],
          latestSeq: 5,
          oldestSeq: 1,
          newestSeq: 5,
          hasMore: false,
        ),
      );
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'aarav@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(api),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatRoomScreen(roomId: 'r1')),
        ),
      );
      await tester.pumpAndSettle();
      await tester.drag(find.byType(ListView).last, const Offset(0, -500));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      expect(find.textContaining('A long message body'), findsOneWidget);
    });

    testWidgets('ChatRoomScreen opens at the newest message', (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      final api = FakeChatApi(
        roomsToReturn: [roomSummary(latestSeq: 30)],
        detailToReturn: roomDetail(latestSeq: 30),
        pageToReturn: ChatMessagePage(
          roomId: 'r1',
          items: [
            for (var i = 1; i <= 30; i++) message('m$i', i),
          ],
          latestSeq: 30,
          hasMore: false,
        ),
      );
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => FakeAuthController(
                const AuthState(
                  status: AuthStatus.authenticated,
                  user: UserSummary(
                    id: 'u1',
                    email: 'aarav@test.local',
                    globalRole: 'EMPLOYEE',
                    status: 'ACTIVE',
                  ),
                ),
              ),
            ),
            chatApiProvider.overrideWithValue(api),
            wsConnectorProvider.overrideWithValue((_) async => FakeTransport()),
          ],
          child: const MaterialApp(home: ChatRoomScreen(roomId: 'r1')),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('msg 30'), findsOneWidget);
      expect(find.text('msg 1'), findsNothing);
    });
  });
}

  ChatRoomSummary roomSummary({
    String id = 'r1',
    int latestSeq = 5,
    int lastReadSeq = 2,
    int unread = 0,
  }) {
    return ChatRoomSummary(
      id: id,
      projectId: 'p1',
      roomType: ChatRoomType.team,
      name: 'Alpha',
      status: ChatRoomStatus.active,
      memberCount: 2,
      latestSeq: latestSeq,
      lastReadSeq: lastReadSeq,
      unreadCount: unread,
      updatedAt: DateTime.utc(2026, 12, 9),
    );
  }

  ChatRoomDetail roomDetail({String id = 'r1', int latestSeq = 5}) {
    return ChatRoomDetail(
      id: id,
      projectId: 'p1',
      roomType: ChatRoomType.team,
      name: 'Alpha',
      status: ChatRoomStatus.active,
      latestSeq: latestSeq,
      lastReadSeq: 2,
      unreadCount: 0,
      members: const [],
      createdAt: DateTime.utc(2026, 12, 9),
      updatedAt: DateTime.utc(2026, 12, 9),
    );
  }

  ChatMessage message(String id, int seq, {String room = 'r1', String? sender = 'u2', String body = ''}) {
    return ChatMessage(
      messageId: id,
      roomId: room,
      seq: seq,
      senderType: 'USER',
      senderUserId: sender,
      body: body.isEmpty ? 'msg $seq' : body,
      createdAt: DateTime.utc(2026, 12, 9),
    );
  }

  ProviderContainer buildChatContainer({
    required FakeChatApi api,
    required FakeTransport transport,
    required void Function() onConnect,
  }) {
    final container = ProviderContainer(
      overrides: [
        authControllerProvider.overrideWith(
          () => FakeAuthController(
            const AuthState(
              status: AuthStatus.authenticated,
              user: UserSummary(
                id: 'u1',
                email: 'a@test.local',
                globalRole: 'EMPLOYEE',
                status: 'ACTIVE',
              ),
            ),
          ),
        ),
        chatApiProvider.overrideWithValue(api),
        wsConnectorProvider.overrideWithValue((_) async {
          onConnect();
          return transport;
        }),
      ],
    );
    addTearDown(container.dispose);
    final keepAlive = container.listen(
      chatControllerProvider,
      (_, _) {},
      fireImmediately: true,
    );
    addTearDown(keepAlive.close);
    return container;
  }
