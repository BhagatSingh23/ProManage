import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:file_selector/file_selector.dart';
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
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);
  @override
  AuthState build() => initial;
}

class _FakeWsTransport implements ChatSocketTransport {
  final StreamController<String> _messages = StreamController<String>.broadcast();
  final Completer<void> _done = Completer<void>();

  @override
  Stream<String> get messages => _messages.stream;
  @override
  Future<void> get done => _done.future;
  @override
  int? get closeCode => null;
  @override
  void send(String text) {}
  @override
  Future<void> close([int? code, String? reason]) async {
    if (!_done.isCompleted) _done.complete();
  }
}

class _FakeChat3dApi extends Fake implements ChatApi {
  final List<ChatMessage> initialMessages;
  ApiException? editError;
  ApiException? uploadError;
  bool failSearch = false;
  List<ChatMessage> searchResults = const [];
  final List<String> uploadedKeys = [];

  _FakeChat3dApi({required this.initialMessages});

  @override
  Future<String> fetchWsTicket() async => 'ticket-3d';

  @override
  Future<ChatRoomsPage> listRoomsPage({int page = 0, int size = 50}) async {
    final items = await listRooms();
    return ChatRoomsPage(items: items, totalCount: items.length, hasMore: false);
  }

  @override
  Future<List<ChatRoomSummary>> listRooms() async => [
        ChatRoomSummary(
          id: 'r1',
          projectId: 'p1',
          teamId: 't1',
          roomType: ChatRoomType.team,
          name: 'Core Chat',
          status: ChatRoomStatus.active,
          memberCount: 2,
          latestSeq: initialMessages.length,
          lastReadSeq: 0,
          unreadCount: 0,
          updatedAt: DateTime.utc(2026, 12, 10),
        ),
      ];

  @override
  Future<ChatRoomDetail> getRoom(String roomId) async => ChatRoomDetail(
        id: roomId,
        projectId: 'p1',
        teamId: 't1',
        roomType: ChatRoomType.team,
        name: 'Core Chat',
        status: ChatRoomStatus.active,
        latestSeq: initialMessages.length,
        lastReadSeq: 0,
        unreadCount: 0,
        members: const [],
        createdAt: DateTime.utc(2026, 12, 10),
        updatedAt: DateTime.utc(2026, 12, 10),
      );

  @override
  Future<ChatMessagePage> listMessages(
    String roomId, {
    int? beforeSeq,
    int? afterSeq,
    int limit = 50,
  }) async =>
      ChatMessagePage(
        roomId: roomId,
        items: initialMessages,
        latestSeq: initialMessages.length,
        oldestSeq: initialMessages.isEmpty ? null : initialMessages.first.seq,
        newestSeq: initialMessages.isEmpty ? null : initialMessages.last.seq,
        hasMore: false,
      );

  @override
  Future<ChatMessage> editMessage(
    String roomId,
    String messageId,
    String body, {
    int? expectedVersion,
  }) async {
    if (editError != null) throw editError!;
    final orig = initialMessages.firstWhere((m) => m.messageId == messageId);
    return orig.copyWith(
      body: body,
      editedAt: DateTime.utc(2026, 12, 10, 12, 5),
      version: orig.version + 1,
    );
  }

  @override
  Future<ChatMessage> deleteMessage(String roomId, String messageId) async {
    final orig = initialMessages.firstWhere((m) => m.messageId == messageId);
    return orig.copyWith(
      body: 'Message deleted',
      attachments: const [],
      deletedAt: DateTime.utc(2026, 12, 10, 12, 10),
      version: orig.version + 1,
    );
  }

  @override
  Future<ChatMessagePage> searchMessages(
    String roomId,
    String query, {
    int? beforeSeq,
    int limit = 20,
  }) async {
    if (failSearch) {
      throw const ApiException(statusCode: 500, title: 'Error', detail: 'Search failed.');
    }
    return ChatMessagePage(
      roomId: roomId,
      items: searchResults,
      latestSeq: initialMessages.length,
      oldestSeq: searchResults.isEmpty ? null : searchResults.first.seq,
      newestSeq: searchResults.isEmpty ? null : searchResults.last.seq,
      hasMore: false,
    );
  }

  @override
  Future<PresignedUpload> presignAttachment(
    String roomId, {
    required String fileName,
    required String contentType,
    required int sizeBytes,
  }) async =>
      PresignedUpload(
        attachmentId: 'att-1',
        objectKey: 'chat/r1/u1/att-1',
        uploadUrl: 'http://127.0.0.1:9000/presigned-put',
        contentType: contentType,
        maxFileBytes: 10485760,
        expiresAt: DateTime.utc(2026, 12, 10, 13),
      );

  @override
  Future<void> uploadBytesToPresignedUrl(
    String uploadUrl,
    List<int> bytes,
    String contentType, {
    void Function(int sent, int total)? onProgress,
  }) async {
    if (uploadError != null) throw uploadError!;
    onProgress?.call(bytes.length, bytes.length);
    uploadedKeys.add(uploadUrl);
  }

  @override
  Future<ChatMessage> sendMessage(
    String roomId, {
    required String body,
    String? replyToMessageId,
    required String clientMessageId,
    List<String>? attachmentIds,
  }) async =>
      ChatMessage(
        messageId: 'm-att',
        clientMessageId: clientMessageId,
        roomId: roomId,
        seq: initialMessages.length + 1,
        senderType: 'USER',
        senderUserId: 'u1',
        senderName: 'User One',
        body: body,
        attachments: [
          for (final id in (attachmentIds ?? const <String>[]))
            ChatAttachment(
              attachmentId: id,
              fileName: 'spec.txt',
              contentType: 'text/plain',
              sizeBytes: 12,
              downloadUrl: 'http://127.0.0.1:9000/presigned-get',
            ),
        ],
        createdAt: DateTime.utc(2026, 12, 10, 12, 15),
      );
}

void main() {
  final msgMine = ChatMessage(
    messageId: 'm1',
    roomId: 'r1',
    seq: 1,
    senderType: 'USER',
    senderUserId: 'u1',
    senderName: 'User One',
    body: 'Hello world',
    createdAt: DateTime.utc(2026, 12, 10),
  );
  final msgOther = ChatMessage(
    messageId: 'm2',
    roomId: 'r1',
    seq: 2,
    senderType: 'USER',
    senderUserId: 'u2',
    senderName: 'User Two',
    body: 'Other user msg',
    createdAt: DateTime.utc(2026, 12, 10, 0, 1),
  );

  Widget buildRoom({
    required _FakeChat3dApi api,
    String userId = 'u1',
    String role = 'EMPLOYEE',
    Future<XFile?> Function()? pickFile,
    ChatWsClient? wsClient,
  }) {
    return ProviderScope(
      overrides: [
        authControllerProvider.overrideWith(
          () => _FakeAuth(
            AuthState(
              status: AuthStatus.authenticated,
              user: UserSummary(
                id: userId,
                email: '$userId@test.local',
                globalRole: role,
                status: 'ACTIVE',
              ),
            ),
          ),
        ),
        chatApiProvider.overrideWithValue(api),
        if (wsClient != null) chatWsClientProvider.overrideWithValue(wsClient),
        teamsListProvider.overrideWith((ref) async => <TeamSummary>[]),
      ],
      child: MaterialApp(
        home: ChatRoomScreen(roomId: 'r1', pickFileOverride: pickFile),
      ),
    );
  }

  testWidgets('Edit action is shown only for own message, edits in place, and shows 409 error', (tester) async {
    final api = _FakeChat3dApi(initialMessages: [msgMine, msgOther]);
    await tester.pumpWidget(buildRoom(api: api));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('edit_m1')), findsOneWidget);
    expect(find.byKey(const Key('edit_m2')), findsNothing);
    expect(find.byKey(const Key('delete_m1')), findsOneWidget);
    expect(find.byKey(const Key('delete_m2')), findsNothing);

    await tester.tap(find.byKey(const Key('edit_m1')));
    await tester.pumpAndSettle();
    await tester.enterText(find.widgetWithText(TextField, 'Message'), 'Hello edited');
    await tester.tap(find.text('Save'));
    await tester.pumpAndSettle();

    expect(find.text('Hello edited'), findsOneWidget);
    expect(find.text('(edited)'), findsOneWidget);

    // Failure case (409 conflict)
    api.editError = const ApiException(statusCode: 409, title: 'Conflict', detail: 'Concurrent edit');
    await tester.tap(find.byKey(const Key('edit_m1')));
    await tester.pumpAndSettle();
    await tester.enterText(find.widgetWithText(TextField, 'Message'), 'Second edit');
    await tester.tap(find.text('Save'));
    await tester.pumpAndSettle();
    expect(find.text('Concurrent edit'), findsOneWidget);
  });

  testWidgets('PM sees delete moderation on other messages and delete replaces with tombstone', (tester) async {
    final api = _FakeChat3dApi(initialMessages: [msgMine, msgOther]);
    await tester.pumpWidget(buildRoom(api: api, userId: 'pm', role: 'PM'));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('delete_m2')), findsOneWidget);
    await tester.tap(find.byKey(const Key('delete_m2')));
    await tester.pumpAndSettle();
    expect(find.text('Delete Message'), findsOneWidget);
    await tester.tap(find.text('Delete'));
    await tester.pumpAndSettle();

    expect(find.text('Message deleted'), findsOneWidget);
    expect(find.byKey(const Key('delete_m2')), findsNothing);
  });

  testWidgets('Search UI shows results, empty, and error states', (tester) async {
    final api = _FakeChat3dApi(initialMessages: [msgMine, msgOther])
      ..searchResults = [msgMine];
    await tester.pumpWidget(buildRoom(api: api));
    await tester.pumpAndSettle();

    await tester.tap(find.byIcon(Icons.search));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.widgetWithText(TextField, 'Search messages in this room...'),
      'Hello',
    );
    await tester.tap(find.text('Search'));
    await tester.pumpAndSettle();
    expect(find.text('User One • #1'), findsOneWidget);

    api.searchResults = const [];
    await tester.tap(find.text('Search'));
    await tester.pumpAndSettle();
    expect(find.text('No matching messages'), findsOneWidget);

    api.failSearch = true;
    await tester.tap(find.text('Search'));
    await tester.pumpAndSettle();
    expect(find.text('Search failed.'), findsOneWidget);
  });

  testWidgets('Attachment validation, upload retry, and association chip render cleanly', (tester) async {
    final api = _FakeChat3dApi(initialMessages: [msgMine])
      ..uploadError = const ApiException(statusCode: 503, title: 'Unavailable', detail: 'MinIO down');

    await tester.pumpWidget(
      buildRoom(
        api: api,
        pickFile: () async => XFile.fromData(
          Uint8List.fromList('hello minio!'.codeUnits),
          name: 'spec.txt',
          mimeType: 'text/plain',
        ),
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byIcon(Icons.attach_file));
    await tester.pumpAndSettle();
    expect(find.text('MinIO down'), findsOneWidget);

    api.uploadError = null;
    await tester.tap(find.text('Retry'));
    await tester.pumpAndSettle();
    expect(find.text('spec.txt (1 KB)'), findsOneWidget);
  });

  testWidgets('Unsupported attachment MIME type is rejected client-side before presign', (tester) async {
    final api = _FakeChat3dApi(initialMessages: [msgMine]);
    await tester.pumpWidget(
      buildRoom(
        api: api,
        pickFile: () async => XFile.fromData(
          Uint8List.fromList([1, 2, 3]),
          name: 'malware.exe',
          mimeType: 'application/x-msdownload',
        ),
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byIcon(Icons.attach_file));
    await tester.pumpAndSettle();
    expect(find.text('Allowed types: PNG, JPEG, WebP, PDF, and plain text.'), findsOneWidget);
  });

  test('WsMessageUpdatedEvent and WsMessageDeletedEvent update state in place preserving seq', () async {
    final api = _FakeChat3dApi(initialMessages: [msgMine, msgOther]);
    final transport = _FakeWsTransport();
    final wsClient = ChatWsClient(
      wsUri: 'ws://127.0.0.1:8080/ws/chat',
      fetchTicket: () async => 't',
      connector: (_) async => transport,
    );
    final container = ProviderContainer(
      overrides: [
        authControllerProvider.overrideWith(
          () => _FakeAuth(
            const AuthState(
              status: AuthStatus.authenticated,
              user: UserSummary(
                id: 'u1',
                email: 'u1@test.local',
                globalRole: 'EMPLOYEE',
                status: 'ACTIVE',
              ),
            ),
          ),
        ),
        chatApiProvider.overrideWithValue(api),
        chatWsClientProvider.overrideWithValue(wsClient),
      ],
    );
    addTearDown(container.dispose);

    final ctrl = container.read(chatControllerProvider.notifier);
    await wsClient.connect();
    await ctrl.openRoom('r1');
    expect(container.read(chatControllerProvider).timelines['r1']!.messages.length, 2);

    transport._messages.add(jsonEncode({
      'type': 'message.updated',
      'id': 'e1',
      'ts': '2026-12-10T12:20:00Z',
      'payload': {
        'messageId': 'm2',
        'roomId': 'r1',
        'seq': 2,
        'senderType': 'USER',
        'senderUserId': 'u2',
        'senderName': 'User Two',
        'body': 'Edited over WS',
        'createdAt': '2026-12-10T00:01:00Z',
        'editedAt': '2026-12-10T12:20:00Z',
        'version': 1,
      },
    }));
    await Future<void>.delayed(const Duration(milliseconds: 50));
    var msgs = container.read(chatControllerProvider).timelines['r1']!.messages;
    expect(msgs.length, 2);
    expect(msgs[1].body, 'Edited over WS');
    expect(msgs[1].isEdited, isTrue);

    transport._messages.add(jsonEncode({
      'type': 'message.deleted',
      'id': 'e2',
      'ts': '2026-12-10T12:21:00Z',
      'payload': {
        'messageId': 'm2',
        'roomId': 'r1',
        'seq': 2,
        'senderType': 'USER',
        'senderUserId': 'u2',
        'senderName': 'User Two',
        'body': 'Message deleted',
        'createdAt': '2026-12-10T00:01:00Z',
        'deletedAt': '2026-12-10T12:21:00Z',
        'version': 2,
      },
    }));
    await Future<void>.delayed(const Duration(milliseconds: 50));
    msgs = container.read(chatControllerProvider).timelines['r1']!.messages;
    expect(msgs[1].body, 'Message deleted');
    expect(msgs[1].isDeleted, isTrue);
    expect(msgs[1].seq, 2);
  });
}
