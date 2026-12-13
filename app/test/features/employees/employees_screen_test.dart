import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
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
import 'package:promanage_app/app.dart';

class _MemStorage implements RefreshTokenStorage {
  String? _token = 'rt';

  @override
  Future<void> clearRefreshToken() async => _token = null;

  @override
  Future<String?> readRefreshToken() async => _token;

  @override
  Future<void> writeRefreshToken(String token) async => _token = token;
}

class _FakeAuthApi implements AuthApi {
  final UserSummary user;
  _FakeAuthApi(this.user);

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
  }) => throw UnimplementedError();

  @override
  Future<void> logout(String refreshToken) async {}

  @override
  Future<UserSummary> me() async => user;

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) async =>
      AuthTokensResponse(
        accessToken: 'at',
        refreshToken: 'rt',
        tokenType: 'Bearer',
        expiresInSeconds: 900,
        user: user,
      );

  @override
  Future<String> requestPasswordReset(String email) => throw UnimplementedError();
}

class _FakeProjectApi implements ProjectApi {
  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

  @override
  Future<ProjectSummary?> getCurrentProject() async => ProjectSummary(
    id: 'p1',
    name: 'Core',
    slug: 'core',
    createdAt: DateTime.utc(2026, 12, 9),
  );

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

class _FakeEmployeeApi implements EmployeeApi {
  Future<PageResult<EmployeeSummary>> Function()? onList;
  Future<EmployeeDetail> Function(String id)? onGet;
  Future<EmployeeDetail> Function()? onGetMe;
  Future<void> Function(String userId)? onSuspend;
  int inviteCalls = 0;

  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) {
    if (onList != null) return onList!();
    return Future.value(
      const PageResult(
        items: [],
        page: 0,
        size: 50,
        totalElements: 0,
        totalPages: 0,
      ),
    );
  }

  @override
  Future<EmployeeDetail> getMyEmployee() {
    if (onGetMe != null) return onGetMe!();
    return Future.value(
      EmployeeDetail(
        id: 'emp-self',
        projectId: 'p1',
        userId: 'u-emp',
        email: 'dev@promanage.local',
        fullName: 'Dev Self',
        jobTitle: 'Engineer',
        department: 'Backend',
        githubUsername: 'dev-self',
        status: 'ACTIVE',
        createdAt: DateTime.utc(2026, 12, 9),
        teams: const [
          EmployeeTeamAssignment(
            teamId: 't1',
            teamName: 'Backend',
            teamSlug: 'backend',
            role: 'SENIOR',
          ),
        ],
      ),
    );
  }

  @override
  Future<EmployeeDetail> getEmployee(String employeeId) {
    if (onGet != null) return onGet!(employeeId);
    return Future.value(
      EmployeeDetail(
        id: employeeId,
        projectId: 'p1',
        userId: 'u-lead',
        email: 'lead@promanage.local',
        fullName: 'Lead User',
        jobTitle: 'Tech Lead',
        department: 'Backend',
        githubUsername: 'lead-gh',
        status: 'ACTIVE',
        createdAt: DateTime.utc(2026, 12, 9),
        teams: const [
          EmployeeTeamAssignment(
            teamId: 't1',
            teamName: 'Backend',
            teamSlug: 'backend',
            role: 'LEAD',
          ),
        ],
      ),
    );
  }

  @override
  Future<EmployeeSummary> createEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) async => EmployeeSummary(
    id: 'emp-new',
    projectId: 'p1',
    email: email,
    fullName: fullName,
    jobTitle: jobTitle,
    department: department,
    githubUsername: githubUsername,
    status: 'UNINVITED',
    createdAt: DateTime.utc(2026, 12, 9),
  );

  @override
  Future<void> inviteEmployee(String employeeId) async {
    inviteCalls++;
  }

  @override
  Future<EmployeeSummary> createAndInviteEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();

  @override
  Future<EmployeeSummary> markEmployeeLeft(String employeeId, {String? reason}) =>
      throw UnimplementedError();

  @override
  Future<void> reactivateUser(String userId) => throw UnimplementedError();

  @override
  Future<void> suspendUser(String userId, {String? reason}) {
    if (onSuspend != null) return onSuspend!(userId);
    return Future.value();
  }

  @override
  Future<EmployeeSummary> updateEmployee(
    String employeeId, {
    String? fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();
}

class _FakeTeamApi implements TeamApi {
  @override
  Future<TeamMember> addMember(String teamId, {required String employeeId, required String role}) =>
      throw UnimplementedError();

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
  Future<ProjectHierarchy> getHierarchy() => throw UnimplementedError();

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
  Future<void> removeMember(String teamId, String employeeId, {String? replacementEmployeeId}) =>
      throw UnimplementedError();

  @override
  Future<TeamDetail> transferMember({
    required String fromTeamId,
    required String toTeamId,
    required String employeeId,
    String toRole = 'ENGINEER',
    String? replacementLeadEmployeeId,
  }) => throw UnimplementedError();

  @override
  Future<TeamMember> updateMemberRole(String teamId, String employeeId, {required String role}) =>
      throw UnimplementedError();

  @override
  Future<TeamDetail> updateTeam(String teamId, {String? name, String? description}) =>
      throw UnimplementedError();
}

const _pmUser = UserSummary(
  id: 'u-pm',
  email: 'pm@promanage.local',
  fullName: 'Lead PM',
  globalRole: 'PM',
  status: 'ACTIVE',
);

const _empUser = UserSummary(
  id: 'u-emp',
  email: 'dev@promanage.local',
  fullName: 'Dev Self',
  globalRole: 'EMPLOYEE',
  status: 'ACTIVE',
);

Widget _wrapApp({
  required UserSummary user,
  required _FakeEmployeeApi employeeApi,
  required String initialLocation,
}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      refreshTokenStorageProvider.overrideWithValue(_MemStorage()),
      authApiProvider.overrideWithValue(_FakeAuthApi(user)),
      projectApiProvider.overrideWithValue(_FakeProjectApi()),
      employeeApiProvider.overrideWithValue(employeeApi),
      teamApiProvider.overrideWithValue(_FakeTeamApi()),
      appRouterProvider.overrideWith(
        (ref) => createAppRouter(ref, initialLocation: initialLocation),
      ),
    ],
    child: const ProManageApp(),
  );
}

void main() {
  testWidgets('EmployeesScreen shows loading, empty, and error states', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final completer = Completer<PageResult<EmployeeSummary>>();
    final api = _FakeEmployeeApi()..onList = () => completer.future;

    await tester.pumpWidget(
      _wrapApp(user: _pmUser, employeeApi: api, initialLocation: '/employees'),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    expect(find.text('Loading employees...'), findsOneWidget);

    completer.complete(
      const PageResult(
        items: [],
        page: 0,
        size: 50,
        totalElements: 0,
        totalPages: 0,
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('No Employees Found'), findsOneWidget);

    api.onList = () => Future.error(
      const ApiException(
        statusCode: 500,
        title: 'Server Error',
        detail: 'Database unavailable',
      ),
    );
    await tester.tap(find.byIcon(Icons.refresh));
    await tester.pumpAndSettle();
    expect(find.text('Database unavailable'), findsOneWidget);
    expect(find.text('Retry'), findsOneWidget);
  });

  testWidgets('PM sees employee directory & invite action; non-PM sees self profile only', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final pmApi = _FakeEmployeeApi()
      ..onList = () async => PageResult(
        items: [
          EmployeeSummary(
            id: 'emp-1',
            projectId: 'p1',
            email: 'alice@promanage.local',
            fullName: 'Alice Uninvited',
            jobTitle: 'QA',
            department: 'Quality',
            githubUsername: 'alice-gh',
            status: 'UNINVITED',
            createdAt: DateTime.utc(2026, 12, 9),
          ),
        ],
        page: 0,
        size: 50,
        totalElements: 1,
        totalPages: 1,
      );

    await tester.pumpWidget(
      _wrapApp(user: _pmUser, employeeApi: pmApi, initialLocation: '/employees'),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('employees_add_button')), findsOneWidget);
    expect(find.text('Alice Uninvited'), findsOneWidget);

    await tester.tap(find.byKey(const Key('invite_employee_emp-1')));
    await tester.pumpAndSettle();
    expect(pmApi.inviteCalls, 1);

    // Non-PM visiting /employees sees self profile only, without PM controls
    final empApi = _FakeEmployeeApi();
    await tester.pumpWidget(
      _wrapApp(
        user: _empUser,
        employeeApi: empApi,
        initialLocation: '/employees',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('My Employee Profile'), findsOneWidget);
    expect(find.text('Dev Self'), findsOneWidget);
    expect(find.byKey(const Key('employees_add_button')), findsNothing);
    expect(find.byKey(const Key('employee_suspend_button')), findsNothing);
    expect(find.byKey(const Key('employee_leave_button')), findsNothing);
  });

  testWidgets('EmployeeDetailScreen displays 409 error when suspending an active team lead', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeEmployeeApi()
      ..onSuspend = (_) => Future.error(
        const ApiException(
          statusCode: 409,
          title: 'Conflict',
          detail:
              'Cannot suspend a user who is currently an active team lead. Reassign leadership first.',
        ),
      );

    await tester.pumpWidget(
      _wrapApp(
        user: _pmUser,
        employeeApi: api,
        initialLocation: '/employees/emp-lead',
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('employee_suspend_button')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('inline_error_banner')), findsOneWidget);
    expect(
      find.text(
        'Cannot suspend a user who is currently an active team lead. Reassign leadership first.',
      ),
      findsOneWidget,
    );
  });
}
