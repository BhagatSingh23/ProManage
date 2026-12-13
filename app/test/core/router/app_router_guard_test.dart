import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/app.dart';
import 'package:promanage_app/core/config/app_config.dart';
import 'package:promanage_app/core/router/app_router.dart';
import 'package:promanage_app/core/storage/token_storage.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/employees/data/employee_api.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/projects/data/project_api.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';
import 'package:promanage_app/features/teams/data/team_api.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

class _TestRefreshStorage implements RefreshTokenStorage {
  String? token;

  _TestRefreshStorage([this.token]);

  @override
  Future<void> clearRefreshToken() async => token = null;

  @override
  Future<String?> readRefreshToken() async => token;

  @override
  Future<void> writeRefreshToken(String value) async => token = value;
}

class _StubAuthApi implements AuthApi {
  final UserSummary user;
  bool failRefresh = false;

  _StubAuthApi(this.user);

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
    return AuthTokensResponse(
      accessToken: 'at-1',
      refreshToken: 'rt-2',
      tokenType: 'Bearer',
      expiresInSeconds: 900,
      user: user,
    );
  }

  @override
  Future<void> logout(String refreshToken) async {}

  @override
  Future<UserSummary> me() async => user;

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) async {
    if (failRefresh) throw Exception('invalid');
    return AuthTokensResponse(
      accessToken: 'at-refreshed',
      refreshToken: 'rt-refreshed',
      tokenType: 'Bearer',
      expiresInSeconds: 900,
      user: user,
    );
  }

  @override
  Future<String> requestPasswordReset(String email) async => 'ok';
}

class _StubProjectApi implements ProjectApi {
  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

  @override
  Future<ProjectSummary?> getCurrentProject() async => null;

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

class _StubEmployeeApi implements EmployeeApi {
  @override
  Future<EmployeeSummary> createAndInviteEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();

  @override
  Future<EmployeeSummary> createEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();

  @override
  Future<EmployeeDetail> getEmployee(String employeeId) =>
      throw UnimplementedError();

  @override
  Future<EmployeeDetail> getMyEmployee() => throw UnimplementedError();

  @override
  Future<void> inviteEmployee(String employeeId) => throw UnimplementedError();

  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) async => const PageResult(
    items: [],
    page: 0,
    size: 50,
    totalElements: 0,
    totalPages: 0,
  );

  @override
  Future<EmployeeSummary> markEmployeeLeft(String employeeId, {String? reason}) =>
      throw UnimplementedError();

  @override
  Future<void> reactivateUser(String userId) => throw UnimplementedError();

  @override
  Future<void> suspendUser(String userId, {String? reason}) =>
      throw UnimplementedError();

  @override
  Future<EmployeeSummary> updateEmployee(
    String employeeId, {
    String? fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();
}

class _StubTeamApi implements TeamApi {
  @override
  Future<TeamMember> addMember(
    String teamId, {
    required String employeeId,
    required String role,
  }) => throw UnimplementedError();

  @override
  Future<TeamDetail> archiveTeam(String teamId) => throw UnimplementedError();

  @override
  Future<void> deleteTeam(String teamId) => throw UnimplementedError();

  @override
  Future<TeamDetail> assignLead(
    String teamId, {
    required String employeeId,
    PreviousLeadRole previousLeadRole = PreviousLeadRole.senior,
  }) => throw UnimplementedError();

  @override
  Future<TeamDetail> createTeam({
    required String name,
    required String slug,
    String? description,
    String? leadEmployeeId,
  }) => throw UnimplementedError();

  @override
  Future<ProjectHierarchy> getHierarchy() async => const ProjectHierarchy(
    projectId: 'p1',
    projectName: 'Core',
    projectSlug: 'core',
    teams: [],
  );

  @override
  Future<TeamDetail> getTeam(String teamId) => throw UnimplementedError();

  @override
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
    int page = 0,
    int size = 50,
  }) async => const PageResult(
    items: [],
    page: 0,
    size: 50,
    totalElements: 0,
    totalPages: 0,
  );

  @override
  Future<void> removeMember(
    String teamId,
    String employeeId, {
    String? replacementEmployeeId,
  }) => throw UnimplementedError();

  @override
  Future<TeamDetail> transferMember({
    required String fromTeamId,
    required String toTeamId,
    required String employeeId,
    String toRole = 'ENGINEER',
    String? replacementLeadEmployeeId,
  }) => throw UnimplementedError();

  @override
  Future<TeamMember> updateMemberRole(
    String teamId,
    String employeeId, {
    required String role,
  }) => throw UnimplementedError();

  @override
  Future<TeamDetail> updateTeam(
    String teamId, {
    String? name,
    String? description,
  }) => throw UnimplementedError();
}

const _pmUser = UserSummary(
  id: 'pm-1',
  email: 'pm@promanage.local',
  fullName: 'Lead PM',
  globalRole: 'PM',
  status: 'ACTIVE',
);

ProviderScope _buildTestApp({
  required String initialLocation,
  String? storedRefreshToken,
}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      appConfigProvider.overrideWithValue(
        const AppConfig(apiBaseUrl: 'http://127.0.0.1:8080'),
      ),
      refreshTokenStorageProvider.overrideWithValue(
        _TestRefreshStorage(storedRefreshToken),
      ),
      authApiProvider.overrideWithValue(_StubAuthApi(_pmUser)),
      projectApiProvider.overrideWithValue(_StubProjectApi()),
      employeeApiProvider.overrideWithValue(_StubEmployeeApi()),
      teamApiProvider.overrideWithValue(_StubTeamApi()),
      appRouterProvider.overrideWith(
        (ref) => createAppRouter(ref, initialLocation: initialLocation),
      ),
    ],
    child: const ProManageApp(),
  );
}

void main() {
  group('GoRouter Auth Guard', () {
    testWidgets(
      'unauthenticated user visiting protected /projects is redirected to /login',
      (tester) async {
        await tester.pumpWidget(_buildTestApp(initialLocation: '/projects'));
        await tester.pumpAndSettle();

        expect(find.text('Sign in to ProManage'), findsOneWidget);
      },
    );

    testWidgets(
      'unauthenticated user can visit /activate and /reset-password',
      (tester) async {
        await tester.pumpWidget(_buildTestApp(initialLocation: '/activate'));
        await tester.pumpAndSettle();
        expect(find.text('Activate your ProManage account'), findsOneWidget);

        await tester.pumpWidget(
          _buildTestApp(initialLocation: '/reset-password'),
        );
        await tester.pumpAndSettle();
        expect(find.text('1. Request Reset Email'), findsOneWidget);
      },
    );

    testWidgets(
      'authenticated user visiting /login is redirected to /dashboard',
      (tester) async {
        await tester.pumpWidget(
          _buildTestApp(
            initialLocation: '/login',
            storedRefreshToken: 'valid-rt',
          ),
        );
        await tester.pumpAndSettle();

        expect(find.text('Welcome, Lead PM'), findsOneWidget);
      },
    );
  });

  group('Desktop Sidebar Navigation', () {
    testWidgets('every sidebar item is reachable and logout returns to /login', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(1280, 900);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);

      await tester.pumpWidget(
        _buildTestApp(
          initialLocation: '/dashboard',
          storedRefreshToken: 'valid-rt',
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('Welcome, Lead PM'), findsOneWidget);

      final expectedTitles = <String, String>{
        '/projects': 'Create Deployment Project',
        '/teams': 'All project teams',
        '/employees': 'Add Employee',
        '/tasks': 'Tasks',
        '/chats': 'Chats',
        '/github': 'GitHub Activity',
        '/notifications': 'Notifications',
        '/settings': 'Settings',
        '/dashboard': 'Welcome, Lead PM',
      };

      for (final entry in expectedTitles.entries) {
        final navTile = find.byKey(Key('nav_${entry.key}'));
        await tester.ensureVisible(navTile);
        await tester.tap(navTile);
        await tester.pumpAndSettle();
        expect(
          find.text(entry.value),
          findsWidgets,
          reason: 'Expected ${entry.value} when navigating to ${entry.key}',
        );
      }

      final logoutTile = find.byKey(const Key('nav_logout'));
      await tester.ensureVisible(logoutTile);
      await tester.tap(logoutTile);
      await tester.pumpAndSettle();

      expect(find.text('Sign in to ProManage'), findsOneWidget);
    });
  });
}
