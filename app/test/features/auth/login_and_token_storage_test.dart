import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/app.dart';
import 'package:promanage_app/core/config/app_config.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/storage/token_storage.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/projects/data/project_api.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';

class _TrackingRefreshStorage implements RefreshTokenStorage {
  String? storedToken;

  @override
  Future<void> clearRefreshToken() async => storedToken = null;

  @override
  Future<String?> readRefreshToken() async => storedToken;

  @override
  Future<void> writeRefreshToken(String token) async => storedToken = token;
}

class _FakeAuthApi implements AuthApi {
  int loginCalls = 0;
  bool rejectLogin = false;

  static const _user = UserSummary(
    id: 'pm-1',
    email: 'pm@promanage.local',
    fullName: 'Lead PM',
    globalRole: 'PM',
    status: 'ACTIVE',
  );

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
  Future<String> changePassword({
    required String currentPassword,
    required String newPassword,
  }) async => 'Password changed';

  @override
  Future<void> logoutAll() async {}

  @override
  Future<AuthTokensResponse> login({
    required String email,
    required String password,
  }) async {
    loginCalls++;
    if (rejectLogin) {
      throw const ApiException(
        statusCode: 401,
        title: 'Authentication Failed',
        detail: 'Invalid email or password.',
      );
    }
    return const AuthTokensResponse(
      accessToken: 'memory-only-access-jwt',
      refreshToken: 'persisted-opaque-refresh',
      tokenType: 'Bearer',
      expiresInSeconds: 900,
      user: _user,
    );
  }

  @override
  Future<void> logout(String refreshToken) async {}

  @override
  Future<UserSummary> me() async => _user;

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) =>
      throw UnimplementedError();

  @override
  Future<String> requestPasswordReset(String email) async => 'ok';
}

class _FakeProjectApi implements ProjectApi {
  ProjectSummary? current;

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) async {
    final created = ProjectSummary(
      id: 'proj-1',
      name: name,
      slug: slug,
      description: description,
      pm: const ProjectPmSummary(
        userId: 'pm-1',
        email: 'pm@promanage.local',
        fullName: 'Lead PM',
      ),
      createdAt: DateTime.utc(2026, 12, 9),
    );
    current = created;
    return created;
  }

  @override
  Future<ProjectSummary?> getCurrentProject() async => current;

  @override
  Future<ProjectSummary> transferPm(String targetEmployeeId) =>
      throw UnimplementedError();

  @override
  Future<ProjectSummary> updateCurrentProject({
    String? name,
    String? description,
    bool clearDescription = false,
  }) => throw UnimplementedError();
}

void main() {
  testWidgets(
    'login validates input, shows RFC 7807 errors, stores tokens properly, and creates project',
    (tester) async {
      tester.view.physicalSize = const Size(1280, 900);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      final accessStore = InMemoryAccessTokenStore();
      final refreshStorage = _TrackingRefreshStorage();
      final authApi = _FakeAuthApi()..rejectLogin = true;
      final projectApi = _FakeProjectApi();

      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            appConfigProvider.overrideWithValue(
              const AppConfig(apiBaseUrl: 'http://127.0.0.1:8080'),
            ),
            accessTokenStoreProvider.overrideWithValue(accessStore),
            refreshTokenStorageProvider.overrideWithValue(refreshStorage),
            authApiProvider.overrideWithValue(authApi),
            projectApiProvider.overrideWithValue(projectApi),
          ],
          child: const ProManageApp(),
        ),
      );
      await tester.pumpAndSettle();

      // Validation error on empty submit
      await tester.tap(find.byKey(const Key('login_submit_button')));
      await tester.pumpAndSettle();
      expect(find.text('Enter a valid email address'), findsOneWidget);
      expect(authApi.loginCalls, 0);

      // Failed login displays RFC 7807 error banner
      await tester.enterText(
        find.byKey(const Key('login_email_field')),
        'pm@promanage.local',
      );
      await tester.enterText(
        find.byKey(const Key('login_password_field')),
        'wrong-pass',
      );
      await tester.tap(find.byKey(const Key('login_submit_button')));
      await tester.pumpAndSettle();
      expect(find.byKey(const Key('login_error_banner')), findsOneWidget);
      expect(find.text('Invalid email or password.'), findsOneWidget);
      expect(accessStore.accessToken, isNull);
      expect(refreshStorage.storedToken, isNull);

      // Successful login keeps access token in memory and refresh token in storage
      authApi.rejectLogin = false;
      await tester.enterText(
        find.byKey(const Key('login_password_field')),
        'CorrectPass123!',
      );
      await tester.tap(find.byKey(const Key('login_submit_button')));
      await tester.pumpAndSettle();

      expect(accessStore.accessToken, 'memory-only-access-jwt');
      expect(refreshStorage.storedToken, 'persisted-opaque-refresh');
      expect(find.text('Welcome, Lead PM'), findsOneWidget);
      expect(find.text('No Project Created Yet'), findsOneWidget);

      // Navigate from dashboard empty state to project creation and submit
      await tester.tap(
        find.byKey(const Key('dashboard_create_project_button')),
      );
      await tester.pumpAndSettle();
      expect(find.text('Create Deployment Project'), findsOneWidget);

      await tester.enterText(
        find.byKey(const Key('project_name_field')),
        'ProManage Core',
      );
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const Key('project_description_field')),
        'Main workspace',
      );
      await tester.tap(find.byKey(const Key('create_project_submit_button')));
      await tester.pumpAndSettle();

      expect(find.text('ProManage Core'), findsOneWidget);
      expect(find.text('Slug: promanage-core'), findsOneWidget);
    },
  );
}
