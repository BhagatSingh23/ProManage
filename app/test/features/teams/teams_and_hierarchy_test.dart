import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/app.dart';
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
  Future<ProjectSummary> Function(String targetId)? onTransferPm;

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

  @override
  Future<ProjectSummary?> getCurrentProject() async => ProjectSummary(
    id: 'p1',
    name: 'Core Platform',
    slug: 'core-platform',
    createdAt: DateTime.utc(2026, 12, 9),
  );

  @override
  Future<ProjectSummary> transferPm(String targetEmployeeId) {
    if (onTransferPm != null) return onTransferPm!(targetEmployeeId);
    throw UnimplementedError();
  }

  @override
  Future<ProjectSummary> updateCurrentProject({
    String? name,
    String? description,
    bool clearDescription = false,
  }) => throw UnimplementedError();
}

class _FakeEmployeeApi implements EmployeeApi {
  final List<EmployeeSummary> employees;
  _FakeEmployeeApi([this.employees = const []]);

  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) async => PageResult(
    items: employees,
    page: 0,
    size: 50,
    totalElements: employees.length,
    totalPages: 1,
  );

  @override
  Future<EmployeeDetail> getMyEmployee() => throw UnimplementedError();

  @override
  Future<EmployeeDetail> getEmployee(String employeeId) =>
      throw UnimplementedError();

  @override
  Future<EmployeeSummary> createEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) => throw UnimplementedError();

  @override
  Future<void> inviteEmployee(String employeeId) => throw UnimplementedError();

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

class _FakeTeamApi implements TeamApi {
  Future<PageResult<TeamSummary>> Function()? onList;
  Future<TeamDetail> Function(String teamId)? onGetTeam;
  Future<void> Function(String teamId, String empId, String? repId)? onRemove;
  Future<ProjectHierarchy> Function()? onHierarchy;

  @override
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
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
  Future<TeamDetail> getTeam(String teamId) {
    if (onGetTeam != null) return onGetTeam!(teamId);
    throw UnimplementedError();
  }

  @override
  Future<void> removeMember(
    String teamId,
    String employeeId, {
    String? replacementEmployeeId,
  }) {
    if (onRemove != null) {
      return onRemove!(teamId, employeeId, replacementEmployeeId);
    }
    return Future.value();
  }

  @override
  Future<ProjectHierarchy> getHierarchy() {
    if (onHierarchy != null) return onHierarchy!();
    return Future.value(
      const ProjectHierarchy(
        projectId: 'p1',
        projectName: 'Core Platform',
        projectSlug: 'core-platform',
        teams: [],
      ),
    );
  }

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

const _leadUser = UserSummary(
  id: 'u-lead',
  email: 'lead@promanage.local',
  fullName: 'Team Lead',
  globalRole: 'EMPLOYEE',
  status: 'ACTIVE',
);

const _seniorUser = UserSummary(
  id: 'u-senior',
  email: 'senior@promanage.local',
  fullName: 'Senior Eng',
  globalRole: 'EMPLOYEE',
  status: 'ACTIVE',
);

const _engineerUser = UserSummary(
  id: 'u-eng',
  email: 'eng@promanage.local',
  fullName: 'Junior Eng',
  globalRole: 'EMPLOYEE',
  status: 'ACTIVE',
);

TeamDetail _sampleTeam() {
  final now = DateTime.utc(2026, 12, 9);
  final leadMember = TeamMember(
    employeeId: 'e-lead',
    userId: 'u-lead',
    email: 'lead@promanage.local',
    fullName: 'Team Lead',
    employeeStatus: 'ACTIVE',
    role: 'LEAD',
    joinedAt: now,
  );
  return TeamDetail(
    id: 't-backend',
    projectId: 'p1',
    name: 'Backend',
    slug: 'backend',
    status: 'ACTIVE',
    lead: leadMember,
    members: [
      TeamMember(
        employeeId: 'e-pm',
        userId: 'u-pm',
        email: 'pm@promanage.local',
        fullName: 'Lead PM',
        employeeStatus: 'ACTIVE',
        role: 'PM',
        joinedAt: now,
      ),
      leadMember,
      TeamMember(
        employeeId: 'e-senior',
        userId: 'u-senior',
        email: 'senior@promanage.local',
        fullName: 'Senior Eng',
        employeeStatus: 'ACTIVE',
        role: 'SENIOR',
        joinedAt: now,
      ),
      TeamMember(
        employeeId: 'e-eng',
        userId: 'u-eng',
        email: 'eng@promanage.local',
        fullName: 'Junior Eng',
        employeeStatus: 'ACTIVE',
        role: 'ENGINEER',
        joinedAt: now,
      ),
    ],
    createdAt: now,
  );
}

Widget _wrap({
  required UserSummary user,
  required _FakeTeamApi teamApi,
  _FakeProjectApi? projectApi,
  _FakeEmployeeApi? employeeApi,
  required String initialLocation,
}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      refreshTokenStorageProvider.overrideWithValue(_MemStorage()),
      authApiProvider.overrideWithValue(_FakeAuthApi(user)),
      projectApiProvider.overrideWithValue(projectApi ?? _FakeProjectApi()),
      employeeApiProvider.overrideWithValue(employeeApi ?? _FakeEmployeeApi()),
      teamApiProvider.overrideWithValue(teamApi),
      appRouterProvider.overrideWith(
        (ref) => createAppRouter(ref, initialLocation: initialLocation),
      ),
    ],
    child: const ProManageApp(),
  );
}

void main() {
  testWidgets('TeamsScreen shows loading, empty, and error states', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final completer = Completer<PageResult<TeamSummary>>();
    final api = _FakeTeamApi()..onList = () => completer.future;

    await tester.pumpWidget(
      _wrap(user: _pmUser, teamApi: api, initialLocation: '/teams'),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    expect(find.text('Loading teams...'), findsOneWidget);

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
    expect(find.text('No Teams Found'), findsOneWidget);

    api.onList = () => Future.error(
      const ApiException(
        statusCode: 500,
        title: 'Error',
        detail: 'Failed to load teams',
      ),
    );
    await tester.tap(find.byIcon(Icons.refresh));
    await tester.pumpAndSettle();
    expect(find.text('Failed to load teams'), findsOneWidget);
    expect(find.text('Retry'), findsOneWidget);
  });

  testWidgets('TeamDetailScreen is permission-aware for PM, LEAD, SENIOR, and ENGINEER', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final team = _sampleTeam();
    final api = _FakeTeamApi()..onGetTeam = (_) async => team;

    // 1) PM: sees all team & member controls including assign lead, edit, archive, and lead removal
    await tester.pumpWidget(
      _wrap(
        user: _pmUser,
        teamApi: api,
        initialLocation: '/teams/t-backend',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('team_add_member_button')), findsOneWidget);
    expect(find.byKey(const Key('team_assign_lead_button')), findsOneWidget);
    expect(find.byKey(const Key('team_rename_button')), findsOneWidget);
    expect(find.byKey(const Key('team_archive_button')), findsOneWidget);
    expect(find.byKey(const Key('remove_member_e-lead')), findsOneWidget);
    expect(find.byKey(const Key('member_role_dropdown_e-eng')), findsOneWidget);

    // 2) LEAD: sees add member + role/remove for SENIOR & ENGINEER, but NO edit/archive/assign-lead/remove-lead
    await tester.pumpWidget(
      _wrap(
        user: _leadUser,
        teamApi: api,
        initialLocation: '/teams/t-backend',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('team_add_member_button')), findsOneWidget);
    expect(find.byKey(const Key('team_assign_lead_button')), findsNothing);
    expect(find.byKey(const Key('team_rename_button')), findsNothing);
    expect(find.byKey(const Key('team_archive_button')), findsNothing);
    expect(find.byKey(const Key('remove_member_e-lead')), findsNothing);
    expect(find.byKey(const Key('remove_member_e-eng')), findsOneWidget);
    expect(find.byKey(const Key('member_role_dropdown_e-eng')), findsOneWidget);

    // 3) SENIOR: strictly read-only
    await tester.pumpWidget(
      _wrap(
        user: _seniorUser,
        teamApi: api,
        initialLocation: '/teams/t-backend',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('team_add_member_button')), findsNothing);
    expect(find.byKey(const Key('team_assign_lead_button')), findsNothing);
    expect(find.byKey(const Key('member_role_dropdown_e-eng')), findsNothing);
    expect(find.byKey(const Key('remove_member_e-eng')), findsNothing);

    // 4) ENGINEER: strictly read-only
    await tester.pumpWidget(
      _wrap(
        user: _engineerUser,
        teamApi: api,
        initialLocation: '/teams/t-backend',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('team_add_member_button')), findsNothing);
    expect(find.byKey(const Key('team_assign_lead_button')), findsNothing);
    expect(find.byKey(const Key('member_role_dropdown_e-eng')), findsNothing);
    expect(find.byKey(const Key('remove_member_e-eng')), findsNothing);
  });

  testWidgets('TeamDetailScreen handles 404 for non-members and 409 on sole-lead removal', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    // 404 for non-member
    final notFoundApi = _FakeTeamApi()
      ..onGetTeam = (_) => Future.error(
        const ApiException(
          statusCode: 404,
          title: 'Not Found',
          detail: 'Team not found.',
        ),
      );

    await tester.pumpWidget(
      _wrap(
        user: _engineerUser,
        teamApi: notFoundApi,
        initialLocation: '/teams/t-secret',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('team_not_found_view')), findsOneWidget);
    expect(find.text('Team Not Found (404)'), findsOneWidget);

    // 409 sole-lead removal without replacement
    final team = _sampleTeam();
    final conflictApi = _FakeTeamApi();
    conflictApi.onGetTeam = (_) async => team;
    conflictApi.onRemove = (_, _, _) => Future.error(
      const ApiException(
        statusCode: 409,
        title: 'Conflict',
        detail:
            'Removing the sole team lead requires naming a replacementEmployeeId.',
      ),
    );

    await tester.pumpWidget(
      _wrap(
        user: _pmUser,
        teamApi: conflictApi,
        initialLocation: '/teams/t-backend',
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('remove_member_e-lead')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('remove_lead_confirm_button')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('inline_error_banner')), findsOneWidget);
    expect(
      find.text(
        'Removing the sole team lead requires naming a replacementEmployeeId.',
      ),
      findsOneWidget,
    );
  });

  testWidgets('HierarchyScreen is PM-gated for Transfer PM and displays 409 conflict', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final team = _sampleTeam();
    final teamApi = _FakeTeamApi()
      ..onHierarchy = () async => ProjectHierarchy(
        projectId: 'p1',
        projectName: 'Core Platform',
        projectSlug: 'core-platform',
        pm: const ProjectPmSummary(
          userId: 'u-pm',
          email: 'pm@promanage.local',
          fullName: 'Lead PM',
        ),
        teams: [team],
      );
    final empApi = _FakeEmployeeApi([
      EmployeeSummary(
        id: 'e-lead',
        projectId: 'p1',
        userId: 'u-lead',
        email: 'lead@promanage.local',
        fullName: 'Team Lead',
        status: 'ACTIVE',
        createdAt: DateTime.utc(2026, 12, 9),
      ),
    ]);
    final projApi = _FakeProjectApi()
      ..onTransferPm = (_) => Future.error(
        const ApiException(
          statusCode: 409,
          title: 'Conflict',
          detail:
              'Target employee is currently a team lead. Reassign team leadership before transferring PM.',
        ),
      );

    // Non-PM does not see Transfer PM button
    await tester.pumpWidget(
      _wrap(
        user: _engineerUser,
        teamApi: teamApi,
        initialLocation: '/hierarchy',
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Core Platform (core-platform)'), findsOneWidget);
    expect(
      find.byKey(const Key('hierarchy_transfer_pm_button')),
      findsNothing,
    );

    // PM sees Transfer PM button and 409 conflict banner if target is a team lead
    await tester.pumpWidget(
      _wrap(
        user: _pmUser,
        teamApi: teamApi,
        projectApi: projApi,
        employeeApi: empApi,
        initialLocation: '/hierarchy',
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('hierarchy_transfer_pm_button')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('transfer_pm_submit_button')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('inline_error_banner')), findsOneWidget);
    expect(
      find.text(
        'Target employee is currently a team lead. Reassign team leadership before transferring PM.',
      ),
      findsOneWidget,
    );
  });
}
