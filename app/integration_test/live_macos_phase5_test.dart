import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/main.dart' as app;

Future<String> _fetchMailpitToken(String email) async {
  final dio = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8025'));
  for (var i = 0; i < 40; i++) {
    final res = await dio.get<Map<String, dynamic>>('/api/v1/messages');
    final msgs = res.data?['messages'] as List<dynamic>? ?? const [];
    for (final m in msgs) {
      final to = (m as Map<String, dynamic>)['To'] as List<dynamic>? ?? const [];
      if (to.any((t) => (t as Map<String, dynamic>)['Address'] == email)) {
        final detail = await dio.get<Map<String, dynamic>>('/api/v1/message/${m['ID']}');
        final text = detail.data?['Text'] as String? ?? '';
        final match = RegExp(r'([A-Za-z0-9_-]{20,})').firstMatch(text);
        if (match != null) return match.group(1)!;
      }
    }
    await Future<void>.delayed(const Duration(milliseconds: 500));
  }
  throw StateError('No Mailpit token found for $email');
}

Future<void> _pollUntil(
  WidgetTester tester,
  bool Function() condition, {
  Duration timeout = const Duration(seconds: 45),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 250));
    if (condition()) return;
  }
  throw StateError('Timed out waiting for observable UI condition');
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('live macOS Phase 5: UI task creation+assignment, assignee notification, audit, and DEAD DLQ retry', (
    tester,
  ) async {
    final api = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8080'));
    final pmTok = await _fetchMailpitToken('pm@promanage.local');
    await api.post<void>(
      '/api/v1/auth/activate',
      data: {'token': pmTok, 'password': 'PmComposePass123!'},
    );
    final pmLogin = await api.post<Map<String, dynamic>>(
      '/api/v1/auth/login',
      data: {'email': 'pm@promanage.local', 'password': 'PmComposePass123!'},
    );
    final pmAuth = Options(
      headers: {'Authorization': 'Bearer ${pmLogin.data!['accessToken']}'},
    );

    await api.post<void>(
      '/api/v1/projects',
      data: {'name': 'Phase5 MacOS', 'slug': 'phase5-macos'},
      options: pmAuth,
    );
    final teamRes = await api.post<Map<String, dynamic>>(
      '/api/v1/teams',
      data: {'name': 'Phase5Team', 'slug': 'phase5-team'},
      options: pmAuth,
    );
    final teamId = teamRes.data!['id'] as String;

    final inviteRes = await api.post<Map<String, dynamic>>(
      '/api/v1/users/invite',
      data: {
        'email': 'eng@promanage.local',
        'fullName': 'Eng Assignee',
        'jobTitle': 'Engineer',
      },
      options: pmAuth,
    );
    final engEmployeeId = inviteRes.data!['employeeId'] as String;
    final engTok = await _fetchMailpitToken('eng@promanage.local');
    await api.post<void>(
      '/api/v1/auth/activate',
      data: {'token': engTok, 'password': 'EngComposePass123!'},
    );
    await api.post<void>(
      '/api/v1/teams/$teamId/members',
      data: {'employeeId': engEmployeeId, 'role': 'ENGINEER'},
      options: pmAuth,
    );

    // 1. Sign in as PM and create + assign a task in the UI
    app.main();
    await _pollUntil(tester, () => find.byType(TextFormField).evaluate().length >= 2);
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(0), 'pm@promanage.local');
    await tester.enterText(find.byType(TextFormField).at(1), 'PmComposePass123!');
    await tester.tap(find.text('Sign In'));
    await _pollUntil(tester, () => find.byKey(const Key('nav_/tasks')).evaluate().isNotEmpty);

    await tester.ensureVisible(find.byKey(const Key('nav_/tasks')));
    await tester.tap(find.byKey(const Key('nav_/tasks')));
    await _pollUntil(tester, () => find.text('New Task').evaluate().isNotEmpty);

    await tester.tap(find.text('New Task'));
    await _pollUntil(tester, () => find.widgetWithText(TextField, 'Title').evaluate().isNotEmpty);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Backend'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Phase5Team').last);
    await tester.pumpAndSettle();
    await tester.enterText(find.widgetWithText(TextField, 'Title'), 'UI Created Task');
    await _pollUntil(tester, () => find.byKey(const Key('assignee-loaded')).evaluate().isNotEmpty);
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Unassigned'));
    await tester.tap(find.text('Unassigned'));
    await tester.pumpAndSettle();
    await _pollUntil(tester, () => find.text('Eng Assignee').evaluate().isNotEmpty);
    await tester.tap(find.text('Eng Assignee').last);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Create'));
    await _pollUntil(tester, () => find.text('UI Created Task').evaluate().isNotEmpty);

    // 2. Sign out and sign in as the assignee to verify the TASK_ASSIGNED notification
    await tester.ensureVisible(find.byKey(const Key('nav_logout')));
    await tester.tap(find.byKey(const Key('nav_logout')));
    await _pollUntil(tester, () => find.byType(TextFormField).evaluate().length >= 2);
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(0), 'eng@promanage.local');
    await tester.enterText(find.byType(TextFormField).at(1), 'EngComposePass123!');
    await tester.tap(find.text('Sign In'));
    await _pollUntil(tester, () => find.byKey(const Key('nav_/notifications')).evaluate().isNotEmpty);

    await tester.ensureVisible(find.byKey(const Key('nav_/notifications')));
    await tester.tap(find.byKey(const Key('nav_/notifications')));
    await _pollUntil(
      tester,
      () => find.text('Task assigned: UI Created Task').evaluate().isNotEmpty,
    );

    // 3. Sign back in as PM, check Audit Viewer for TASK_CREATED, insert a DEAD outbox row, and retry it in DLQ Console
    await tester.ensureVisible(find.byKey(const Key('nav_logout')));
    await tester.tap(find.byKey(const Key('nav_logout')));
    await _pollUntil(tester, () => find.byType(TextFormField).evaluate().length >= 2);
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(0), 'pm@promanage.local');
    await tester.enterText(find.byType(TextFormField).at(1), 'PmComposePass123!');
    await tester.tap(find.text('Sign In'));
    await _pollUntil(tester, () => find.byKey(const Key('nav_/tasks')).evaluate().isNotEmpty);

    await tester.scrollUntilVisible(
      find.byKey(const Key('nav_/settings')),
      100,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.byKey(const Key('nav_/settings')));
    await _pollUntil(tester, () => find.text('Audit Viewer').evaluate().isNotEmpty);
    await tester.ensureVisible(find.text('Audit Viewer'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Audit Viewer'));
    await _pollUntil(tester, () => find.textContaining('TASK_CREATED').evaluate().isNotEmpty);

    await tester.ensureVisible(find.text('DLQ Console'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('DLQ Console'));
    await _pollUntil(tester, () => find.textContaining('DEAD_LIVE_TEST').evaluate().isNotEmpty);
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Retry'));
    await tester.tap(find.text('Retry'));
    await _pollUntil(tester, () => find.text('Retry DEAD Outbox Event').evaluate().isNotEmpty);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Retry').last);
    await _pollUntil(tester, () => find.text('No DEAD outbox events').evaluate().isNotEmpty);
  });
}
