import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_api.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chats_screen.dart';
import 'package:promanage_app/features/settings/data/admin_api.dart';
import 'package:promanage_app/features/settings/presentation/settings_screen.dart';

class _TrackingAuthController extends AuthController {
  final AuthState initial;
  int logoutCalls = 0;

  _TrackingAuthController(this.initial);

  @override
  AuthState build() => initial;

  @override
  Future<void> logout() async {
    logoutCalls++;
    state = const AuthState(status: AuthStatus.unauthenticated);
  }
}

class _SpyAuthApi implements AuthApi {
  String? lastCurrentPw;
  String? lastNewPw;
  int logoutAllCalls = 0;

  @override
  Future<String> changePassword({
    required String currentPassword,
    required String newPassword,
  }) async {
    lastCurrentPw = currentPassword;
    lastNewPw = newPassword;
    return 'Password changed.';
  }

  @override
  Future<void> logoutAll() async {
    logoutAllCalls++;
  }

  @override
  Future<ActivationResponse> activate({
    required String token,
    required String password,
    String? fullName,
  }) => throw UnimplementedError();

  @override
  Future<String> confirmPasswordReset({
    required String token,
    required String newPassword,
  }) => throw UnimplementedError();

  @override
  Future<AuthTokensResponse> login({
    required String email,
    required String password,
  }) => throw UnimplementedError();

  @override
  Future<void> logout(String refreshToken) async {}

  @override
  Future<UserSummary> me() => throw UnimplementedError();

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) =>
      throw UnimplementedError();

  @override
  Future<String> requestPasswordReset(String email) =>
      throw UnimplementedError();
}

class _SpyAdminApi implements AdminApi {
  String? lastActorEmail;
  String? lastTargetId;

  @override
  Future<AuditLogPage> listAuditLogs({
    String? action,
    String? targetType,
    String? targetId,
    String? actorEmail,
    int page = 0,
    int size = 20,
  }) async {
    lastActorEmail = actorEmail;
    lastTargetId = targetId;
    return const AuditLogPage(
      items: [],
      page: 0,
      totalPages: 1,
      totalElements: 0,
    );
  }

  @override
  Future<DlqSummary> getDlqSummary() async =>
      const DlqSummary(
        deadPostgresCount: 0,
        dlqStreamLength: 0,
        dlqStreamKey: 'promanage:outbox:dlq',
      );

  @override
  Future<List<DeadOutboxEntry>> listDeadOutbox({int page = 0, int size = 25}) async =>
      const [];

  @override
  Future<void> retryDeadEvent(String eventId) async {}
}

class _FakeChatApi extends Fake implements ChatApi {
  @override
  Future<ChatRoomsPage> listRoomsPage({int page = 0, int size = 50}) async {
    return ChatRoomsPage(
      items: [
        ChatRoomSummary(
          id: 'r-lead',
          projectId: 'p1',
          roomType: ChatRoomType.leadership,
          name: 'Leadership',
          status: ChatRoomStatus.active,
          memberCount: 2,
          unreadCount: 2,
          latestSeq: 5,
          lastReadSeq: 3,
          updatedAt: DateTime.utc(2026, 12, 10),
        ),
        ChatRoomSummary(
          id: 'r-team',
          projectId: 'p1',
          teamId: 't1',
          roomType: ChatRoomType.team,
          name: 'Core Team',
          status: ChatRoomStatus.active,
          memberCount: 3,
          unreadCount: 0,
          latestSeq: 1,
          lastReadSeq: 1,
          updatedAt: DateTime.utc(2026, 12, 10),
        ),
      ],
      totalCount: 2,
      hasMore: false,
    );
  }
}

class _FakeWs extends Fake implements ChatWsClient {
  @override
  Stream<ChatWsEvent> get events => const Stream.empty();
  @override
  WsConnectionStatus get status => WsConnectionStatus.connected;
  @override
  Future<void> connect() async {}
  @override
  Future<void> disconnect({String? reason}) async {}
  @override
  void focusRoom(String? roomId) {}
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
    'User Settings Change Password submits and signs out',
    (tester) async {
      final authApi = _SpyAuthApi();
      final authCtrl = _TrackingAuthController(
        AuthState(status: AuthStatus.authenticated, user: _pmUser()),
      );
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(() => authCtrl),
            authApiProvider.overrideWithValue(authApi),
          ],
          child: const MaterialApp(home: SettingsScreen()),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const Key('settings_change_password_tile')));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const Key('change_pw_current_field')),
        'OldPass123!',
      );
      await tester.enterText(
        find.byKey(const Key('change_pw_new_field')),
        'NewPass123!',
      );
      await tester.tap(find.byKey(const Key('change_pw_submit_btn')));
      await tester.pumpAndSettle();

      expect(authApi.lastCurrentPw, 'OldPass123!');
      expect(authApi.lastNewPw, 'NewPass123!');
      expect(authCtrl.logoutCalls, 1);
    },
  );

  testWidgets(
    'User Settings Sign Out Everywhere revokes all sessions',
    (tester) async {
      final authApi = _SpyAuthApi();
      final authCtrl = _TrackingAuthController(
        AuthState(status: AuthStatus.authenticated, user: _pmUser()),
      );
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(() => authCtrl),
            authApiProvider.overrideWithValue(authApi),
          ],
          child: const MaterialApp(home: SettingsScreen()),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.byKey(const Key('settings_logout_all_tile')));
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('logout_all_confirm_btn')));
      await tester.pumpAndSettle();

      expect(authApi.logoutAllCalls, 1);
      expect(authCtrl.logoutCalls, 1);
    },
  );

  testWidgets(
    'Audit Viewer passes actorEmail and targetId filters',
    (tester) async {
      final adminApi = _SpyAdminApi();
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _TrackingAuthController(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            adminApiProvider.overrideWithValue(adminApi),
          ],
          child: const MaterialApp(home: SettingsScreen(initialTab: 2)),
        ),
      );
      await tester.pumpAndSettle();

      await tester.enterText(
        find.byKey(const Key('audit_actor_email_filter')),
        'alice@promanage.test',
      );
      await tester.enterText(
        find.byKey(const Key('audit_target_id_filter')),
        'task-123',
      );
      await tester.tap(find.text('Apply'));
      await tester.pumpAndSettle();

      expect(adminApi.lastActorEmail, 'alice@promanage.test');
      expect(adminApi.lastTargetId, 'task-123');
    },
  );

  testWidgets(
    'ChatsScreen renders Leadership room with shield icon and unread badge',
    (tester) async {
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _TrackingAuthController(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            chatApiProvider.overrideWithValue(_FakeChatApi()),
            chatWsClientProvider.overrideWithValue(_FakeWs()),
          ],
          child: const MaterialApp(home: ChatsScreen()),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('Leadership'), findsOneWidget);
      expect(find.byIcon(Icons.star_outline), findsOneWidget);
      expect(find.text('Core Team'), findsOneWidget);
      expect(find.text('2'), findsOneWidget);
    },
  );
}
