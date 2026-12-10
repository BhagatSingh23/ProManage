import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/main.dart' as app;

Future<String> _fetchMailpitToken(String email) async {
  final dio = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8025'));
  for (var i = 0; i < 30; i++) {
    final res = await dio.get<Map<String, dynamic>>('/api/v1/messages');
    final msgs = res.data?['messages'] as List<dynamic>? ?? const [];
    for (final m in msgs) {
      final to = (m as Map<String, dynamic>)['To'] as List<dynamic>? ?? const [];
      if (to.any((t) => (t as Map<String, dynamic>)['Address'] == email)) {
        final detail = await dio.get<Map<String, dynamic>>(
          '/api/v1/message/${m['ID']}',
        );
        final text = detail.data?['Text'] as String? ?? '';
        final match = RegExp(r'([A-Za-z0-9_-]{20,})').firstMatch(text);
        if (match != null) {
          return match.group(1)!;
        }
      }
    }
    await Future<void>.delayed(const Duration(milliseconds: 500));
  }
  throw StateError('No Mailpit token found for $email');
}

Future<void> _pollUntil(
  WidgetTester tester,
  bool Function() condition, {
  Duration timeout = const Duration(seconds: 60),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 250));
    if (condition()) {
      return;
    }
  }
  throw StateError('Timed out waiting for observable UI condition');
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('live macOS chat: second user live send and backend restart catch-up', (
    tester,
  ) async {
    final api = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8080'));

    // Bootstrap PM + Project + Team + Second User
    final pmTok = await _fetchMailpitToken('pm@promanage.local');
    await api.post<void>(
      '/api/v1/auth/activate',
      data: {'token': pmTok, 'password': 'PmComposePass123!'},
    );
    final pmLogin = await api.post<Map<String, dynamic>>(
      '/api/v1/auth/login',
      data: {'email': 'pm@promanage.local', 'password': 'PmComposePass123!'},
    );
    final pmJwt = pmLogin.data!['accessToken'] as String;
    final pmAuth = Options(headers: {'Authorization': 'Bearer $pmJwt'});

    await api.post<void>(
      '/api/v1/projects',
      data: {'name': 'MacOS Chat', 'slug': 'macos-chat'},
      options: pmAuth,
    );

    final inv = await api.post<Map<String, dynamic>>(
      '/api/v1/users/invite',
      data: {
        'email': 'macpeer@promanage.local',
        'fullName': 'Mac Peer',
        'jobTitle': 'Engineer',
      },
      options: pmAuth,
    );
    final peerEmpId = inv.data!['employeeId'] as String;
    final peerTok = await _fetchMailpitToken('macpeer@promanage.local');
    await api.post<void>(
      '/api/v1/auth/activate',
      data: {'token': peerTok, 'password': 'EmpComposePass123!'},
    );
    final peerLogin = await api.post<Map<String, dynamic>>(
      '/api/v1/auth/login',
      data: {'email': 'macpeer@promanage.local', 'password': 'EmpComposePass123!'},
    );
    final peerJwt = peerLogin.data!['accessToken'] as String;
    final peerAuth = Options(headers: {'Authorization': 'Bearer $peerJwt'});

    final teamRes = await api.post<Map<String, dynamic>>(
      '/api/v1/teams',
      data: {'name': 'MacChatTeam', 'slug': 'mac-chat-team'},
      options: pmAuth,
    );
    await api.post<void>(
      '/api/v1/teams/${teamRes.data!['id']}/members',
      data: {'employeeId': peerEmpId, 'role': 'ENGINEER'},
      options: pmAuth,
    );

    String? roomId;
    for (var i = 0; i < 20; i++) {
      final rooms = await api.get<List<dynamic>>('/api/v1/chats', options: peerAuth);
      if (rooms.data != null && rooms.data!.isNotEmpty) {
        roomId = (rooms.data!.first as Map<String, dynamic>)['id'] as String;
        break;
      }
      await Future<void>.delayed(const Duration(milliseconds: 500));
    }
    expect(roomId, isNotNull);

    // Launch app and log in as PM
    app.main();
    await _pollUntil(
      tester,
      () => find.byType(TextFormField).evaluate().length >= 2,
    );

    await tester.enterText(find.byType(TextFormField).at(0), 'pm@promanage.local');
    await tester.enterText(find.byType(TextFormField).at(1), 'PmComposePass123!');
    await tester.tap(find.text('Sign In'));
    await tester.pumpAndSettle(const Duration(seconds: 3));

    // Navigate to Chats and wait for WS to be Live
    await tester.tap(find.byKey(const Key('nav_/chats')));
    await _pollUntil(tester, () => find.text('MacChatTeam').evaluate().isNotEmpty);
    await _pollUntil(tester, () => find.text('Live').evaluate().isNotEmpty);

    // Unread badge check: peer sends while PM is on /chats list
    await api.post<void>(
      '/api/v1/chats/$roomId/messages',
      data: {'body': 'Unread badge check'},
      options: peerAuth,
    );
    // No refresh action: the live socket must update the badge by itself.
    await _pollUntil(tester, () => find.text('1').evaluate().isNotEmpty);

    await tester.ensureVisible(find.text('MacChatTeam'));
    await tester.tap(find.text('MacChatTeam'));
    await tester.pumpAndSettle(const Duration(seconds: 2));
    await _pollUntil(
      tester,
      () => find.text('Unread badge check').evaluate().isNotEmpty,
    );

    // Second user sends while app is open (real-time delivery)
    await api.post<void>(
      '/api/v1/chats/$roomId/messages',
      data: {'body': 'Live from second user'},
      options: peerAuth,
    );
    await _pollUntil(
      tester,
      () => find.text('Live from second user').evaluate().isNotEmpty,
    );
    expect(find.text('Live from second user'), findsOneWidget);

    // Wait for external backend restart + catch-up message (triggered by test runner)
    await _pollUntil(
      tester,
      () => find.text('Catchup after backend restart').evaluate().isNotEmpty,
      timeout: const Duration(seconds: 75),
    );
    expect(find.text('Catchup after backend restart'), findsOneWidget);
    expect(find.text('Live from second user'), findsOneWidget);
    expect(find.text('Unread badge check'), findsOneWidget);
  });
}
