import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/core/widgets/app_shell.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/notifications/data/notification_api.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/notifications/presentation/notifications_screen.dart';
import 'package:promanage_app/features/settings/presentation/settings_screen.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);
  @override
  AuthState build() => initial;
}

class _FakeNotifApi extends Fake implements NotificationApi {
  @override
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  }) async {
    return const NotificationPage(
      items: [],
      unreadCount: 0,
      page: 0,
      totalPages: 0,
      totalElements: 0,
    );
  }
}

class _UnreadNotifApi extends Fake implements NotificationApi {
  @override
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  }) async {
    return NotificationPage(
      items: [
        AppNotification(
          id: 'n1',
          projectId: 'p1',
          kind: 'TASK_ASSIGNED',
          title: 'Task assigned: a long notification title that must wrap',
          body: 'A longer body text that needs several lines on a phone screen.',
          linkRoute: '/tasks/1',
          createdAt: DateTime.utc(2026, 12, 10),
        ),
      ],
      unreadCount: 1,
      page: 0,
      totalPages: 1,
      totalElements: 1,
    );
  }
}

UserSummary _pmUser() => const UserSummary(
  id: 'pm-1',
  email: 'pm@promanage.local',
  fullName: 'Lead PM',
  globalRole: 'PM',
  status: 'ACTIVE',
);

void main() {
  testWidgets(
    'AppShell at narrow width shows every section through the More tab',
    (tester) async {
      tester.view.physicalSize = const Size(380, 700);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            notificationApiProvider.overrideWithValue(_FakeNotifApi()),
          ],
          child: const MaterialApp(
            home: AppShell(
              currentLocation: '/settings',
              child: Text('Settings Body'),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final navBar = tester.widget<NavigationBar>(
        find.byKey(const Key('mobile_nav_bar')),
      );
      expect(navBar.destinations.length, 5);
      expect(navBar.selectedIndex, 4, reason: 'Settings lives in More');

      await tester.tap(find.byKey(const Key('mobile_more_tab')));
      await tester.pumpAndSettle();
      for (final route in [
        '/teams',
        '/employees',
        '/tasks',
        '/github',
        '/settings',
      ]) {
        expect(
          find.byKey(Key('more_$route')),
          findsOneWidget,
          reason: 'More tab must offer $route',
        );
      }
      expect(find.byKey(const Key('more_logout')), findsOneWidget);
    },
  );

  testWidgets(
    'AppShell at narrow width hides bottom-bar indicator on non-bar routes',
    (tester) async {
      tester.view.physicalSize = const Size(380, 700);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            notificationApiProvider.overrideWithValue(_FakeNotifApi()),
          ],
          child: const MaterialApp(
            home: AppShell(
              currentLocation: '/hierarchy',
              child: Text('Hierarchy Body'),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final navBar = tester.widget<NavigationBar>(
        find.byKey(const Key('mobile_nav_bar')),
      );
      expect(navBar.indicatorColor, Colors.transparent);

      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            notificationApiProvider.overrideWithValue(_FakeNotifApi()),
          ],
          child: const MaterialApp(
            home: AppShell(
              currentLocation: '/dashboard',
              child: Text('Dashboard Body'),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();

      final dashNavBar = tester.widget<NavigationBar>(
        find.byKey(const Key('mobile_nav_bar')),
      );
      expect(dashNavBar.indicatorColor, isNull);
    },
  );

  testWidgets(
    'NotificationsScreen renders without overflow in light and dark themes at 380x700',
    (tester) async {
      tester.view.physicalSize = const Size(360, 700);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              authControllerProvider.overrideWith(
                () => _FakeAuth(
                  AuthState(status: AuthStatus.authenticated, user: _pmUser()),
                ),
              ),
              notificationApiProvider.overrideWithValue(_UnreadNotifApi()),
            ],
            child: MaterialApp(
              theme: AppTheme.light(),
              darkTheme: AppTheme.dark(),
              themeMode: mode,
              home: const NotificationsScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      }
    },
  );

  testWidgets(
    'SettingsScreen renders without overflow in light and dark themes at 380x700',
    (tester) async {
      tester.view.physicalSize = const Size(380, 700);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              authControllerProvider.overrideWith(
                () => _FakeAuth(
                  AuthState(status: AuthStatus.authenticated, user: _pmUser()),
                ),
              ),
            ],
            child: MaterialApp(
              theme: AppTheme.light(),
              darkTheme: AppTheme.dark(),
              themeMode: mode,
              home: const SettingsScreen(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      }
    },
  );
}
