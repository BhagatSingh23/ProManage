import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/app.dart';
import 'package:promanage_app/core/storage/token_storage.dart';

/// Live phone check: sign in, reach every section from the bottom bar and the
/// "More" tab, switch alerts on, then sign out.
///
/// Run it against the Compose stack on an Android device or emulator:
/// `flutter test integration_test/live_android_flow_test.dart -d DEVICE_ID
///  --dart-define=LIVE_PM_PASSWORD=PASSWORD`
Future<void> _waitFor(
  WidgetTester tester,
  Finder finder, {
  Duration timeout = const Duration(seconds: 30),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 100));
    if (finder.evaluate().isNotEmpty) {
      for (var i = 0; i < 6; i++) {
        await tester.pump(const Duration(milliseconds: 80));
      }
      return;
    }
  }
  throw TestFailure('Timed out waiting for $finder');
}

Future<void> _openMore(WidgetTester tester, String routeKey) async {
  await tester.tap(find.byKey(const Key('mobile_more_tab')));
  final item = find.byKey(Key('more_$routeKey'));
  await _waitFor(tester, item);
  await tester.tap(item);
  await tester.pump(const Duration(milliseconds: 400));
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  const email = String.fromEnvironment(
    'LIVE_PM_EMAIL',
    defaultValue: 'pm@promanage.local',
  );
  const password = String.fromEnvironment('LIVE_PM_PASSWORD');

  testWidgets('live Android flow: login -> every section -> alerts -> logout', (
    tester,
  ) async {
    expect(
      password,
      isNotEmpty,
      reason: 'Pass LIVE_PM_PASSWORD via --dart-define',
    );

    await FileRefreshTokenStorage().clearRefreshToken();
    await SecureRefreshTokenStorage().clearRefreshToken();

    await tester.pumpWidget(const ProviderScope(child: ProManageApp()));
    await _waitFor(tester, find.text('Sign in to ProManage'));

    await tester.enterText(find.byKey(const Key('login_email_field')), email);
    await tester.enterText(
      find.byKey(const Key('login_password_field')),
      password,
    );
    await tester.tap(find.byKey(const Key('login_submit_button')));
    await _waitFor(tester, find.textContaining('Welcome,'));

    // The app asks about notifications after the first sign in.
    if (find
        .byKey(const Key('notification_permission_later_button'))
        .evaluate()
        .isNotEmpty) {
      await tester.tap(
        find.byKey(const Key('notification_permission_later_button')),
      );
      await tester.pump(const Duration(milliseconds: 400));
    }

    // 1) The four bottom-bar sections.
    await tester.tap(find.text('Projects').last);
    await _waitFor(tester, find.widgetWithText(AppBar, 'Projects'));

    await tester.tap(find.text('Chats').last);
    await _waitFor(tester, find.widgetWithText(AppBar, 'Chats'));

    await tester.tap(find.byKey(const Key('mobile_tab_/notifications')));
    await _waitFor(tester, find.widgetWithText(AppBar, 'Notifications'));

    // 2) The five sections behind the "More" tab.
    await _openMore(tester, '/teams');
    await _waitFor(tester, find.widgetWithText(AppBar, 'Teams'));

    await _openMore(tester, '/employees');
    await _waitFor(tester, find.widgetWithText(AppBar, 'Employees'));

    await _openMore(tester, '/tasks');
    await _waitFor(tester, find.widgetWithText(AppBar, 'Tasks'));

    await _openMore(tester, '/github');
    await _waitFor(tester, find.widgetWithText(AppBar, 'GitHub Activity'));

    // 3) Settings: the alerts switch must keep the user's choice.
    await _openMore(tester, '/settings');
    await _waitFor(tester, find.widgetWithText(AppBar, 'Settings'));
    final alertsSwitch = find.byKey(const Key('settings_alerts_switch'));
    await _waitFor(tester, alertsSwitch);
    final wasOn = tester.widget<SwitchListTile>(alertsSwitch).value;
    await tester.tap(alertsSwitch);
    await tester.pump(const Duration(seconds: 2));
    final isOn = tester.widget<SwitchListTile>(alertsSwitch).value;
    expect(isOn, !wasOn, reason: 'The alerts switch must change state');
    expect(
      find.text('Alerts are off on this device.').evaluate().isNotEmpty ||
          find
              .text('ProManage shows alerts on this device.')
              .evaluate()
              .isNotEmpty ||
          find
              .text('This device blocks alerts for ProManage.')
              .evaluate()
              .isNotEmpty,
      isTrue,
      reason: 'The alerts card must show a state text',
    );

    // 4) Sign out from the "More" tab.
    await tester.tap(find.byKey(const Key('mobile_more_tab')));
    await _waitFor(tester, find.byKey(const Key('more_logout')));
    await tester.tap(find.byKey(const Key('more_logout')));
    await _waitFor(tester, find.text('Sign in to ProManage'));
  });
}
