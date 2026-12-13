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

const _pmUser = UserSummary(
  id: 'u-pm',
  email: 'pm@promanage.local',
  fullName: 'Lead PM',
  globalRole: 'PM',
  status: 'ACTIVE',
);

class _FakeAuthApi implements AuthApi {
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
  Future<UserSummary> me() async => _pmUser;

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) async =>
      AuthTokensResponse(
        accessToken: 'at',
        refreshToken: 'rt',
        tokenType: 'Bearer',
        expiresInSeconds: 900,
        user: _pmUser,
      );

  @override
  Future<String> requestPasswordReset(String email) => throw UnimplementedError();
}

class _FakeProjectApi implements ProjectApi {
  ProjectSummary? current = ProjectSummary(
    id: 'p1',
    name: 'Core Platform',
    slug: 'core-platform',
    createdAt: DateTime.utc(2026, 12, 9),
  );

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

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

class _FakeEmployeeApi implements EmployeeApi {
  _FakeEmployeeApi(this.employees);

  final List<EmployeeSummary> employees;

  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) async => PageResult(
    items: employees,
    page: 0,
    size: size,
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

TeamMember _member({required String id, required String name, required String role}) {
  return TeamMember(
    employeeId: id,
    userId: 'u-$id',
    email: '$id@promanage.local',
    fullName: name,
    employeeStatus: 'ACTIVE',
    role: role,
    joinedAt: DateTime.utc(2026, 12, 9),
  );
}

class _FakeTeamApi implements TeamApi {
  _FakeTeamApi({required this.team, List<TeamSummary>? teams})
    : teams = teams ?? [];

  TeamDetail team;
  final List<TeamSummary> teams;
  ApiException? createError;
  Completer<void>? createGate;
  ApiException? assignLeadError;

  int createCalls = 0;
  String? createdName;
  String? createdSlug;
  String? createdLeadId;
  int assignCalls = 0;
  String? assignedEmployeeId;
  PreviousLeadRole? assignedPreviousRole;

  factory _FakeTeamApi.withTeam(TeamDetail team) {
    return _FakeTeamApi(
      team: team,
      teams: [
        TeamSummary(
          id: team.id,
          projectId: team.projectId,
          name: team.name,
          slug: team.slug,
          status: team.status,
          memberCount: team.members.length,
          lead: team.lead,
          createdAt: team.createdAt,
        ),
      ],
    );
  }

  @override
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
    int page = 0,
    int size = 50,
  }) async => PageResult(
    items: teams,
    page: 0,
    size: size,
    totalElements: teams.length,
    totalPages: 1,
  );

  @override
  Future<TeamDetail> getTeam(String teamId) async => team;

  @override
  Future<TeamDetail> createTeam({
    required String name,
    required String slug,
    String? description,
    String? leadEmployeeId,
  }) async {
    createCalls++;
    createdName = name;
    createdSlug = slug;
    createdLeadId = leadEmployeeId;
    if (createGate != null) await createGate!.future;
    if (createError != null) throw createError!;
    final created = TeamDetail(
      id: 't-new',
      projectId: 'p1',
      name: name,
      slug: slug,
      description: description,
      status: 'ACTIVE',
      members: const [],
      createdAt: DateTime.utc(2026, 12, 10),
    );
    teams.add(
      TeamSummary(
        id: created.id,
        projectId: created.projectId,
        name: created.name,
        slug: created.slug,
        status: created.status,
        memberCount: 0,
        createdAt: created.createdAt,
      ),
    );
    return created;
  }

  @override
  Future<TeamDetail> assignLead(
    String teamId, {
    required String employeeId,
    PreviousLeadRole previousLeadRole = PreviousLeadRole.senior,
  }) async {
    assignCalls++;
    assignedEmployeeId = employeeId;
    assignedPreviousRole = previousLeadRole;
    if (assignLeadError != null) throw assignLeadError!;
    final newLead = team.members.firstWhere((m) => m.employeeId == employeeId);
    team = TeamDetail(
      id: team.id,
      projectId: team.projectId,
      name: team.name,
      slug: team.slug,
      status: team.status,
      lead: newLead,
      members: team.members,
      createdAt: team.createdAt,
    );
    return team;
  }

  @override
  Future<void> removeMember(
    String teamId,
    String employeeId, {
    String? replacementEmployeeId,
  }) async {}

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

  @override
  Future<ProjectHierarchy> getHierarchy() async => const ProjectHierarchy(
    projectId: 'p1',
    projectName: 'Core Platform',
    projectSlug: 'core-platform',
    teams: [],
  );
}

EmployeeSummary _employee(String id, String name, String email) =>
    EmployeeSummary(
      id: id,
      projectId: 'p1',
      email: email,
      fullName: name,
      status: 'ACTIVE',
      createdAt: DateTime.utc(2026, 12, 9),
    );

List<EmployeeSummary> _eligibleEmployees() => [
  _employee('e-lead', 'Team Lead', 'lead@promanage.local'),
  _employee('e-eng', 'Junior Eng', 'eng@promanage.local'),
];

TeamDetail _teamWithoutLead() => TeamDetail(
  id: 't-backend',
  projectId: 'p1',
  name: 'Backend',
  slug: 'backend',
  status: 'ACTIVE',
  members: [
    _member(id: 'e-lead', name: 'Team Lead', role: 'SENIOR'),
    _member(id: 'e-eng', name: 'Junior Eng', role: 'ENGINEER'),
  ],
  createdAt: DateTime.utc(2026, 12, 9),
);

TeamDetail _teamWithLead() => TeamDetail(
  id: 't-backend',
  projectId: 'p1',
  name: 'Backend',
  slug: 'backend',
  status: 'ACTIVE',
  lead: _member(id: 'e-eng', name: 'Junior Eng', role: 'LEAD'),
  members: [
    _member(id: 'e-lead', name: 'Team Lead', role: 'SENIOR'),
    _member(id: 'e-eng', name: 'Junior Eng', role: 'LEAD'),
  ],
  createdAt: DateTime.utc(2026, 12, 9),
);

Widget _wrap({required _FakeTeamApi teamApi, required String initialLocation}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      refreshTokenStorageProvider.overrideWithValue(_MemStorage()),
      authApiProvider.overrideWithValue(_FakeAuthApi()),
      projectApiProvider.overrideWithValue(_FakeProjectApi()),
      employeeApiProvider.overrideWithValue(_FakeEmployeeApi(_eligibleEmployees())),
      teamApiProvider.overrideWithValue(teamApi),
      appRouterProvider.overrideWith(
        (ref) => createAppRouter(ref, initialLocation: initialLocation),
      ),
    ],
    child: const ProManageApp(),
  );
}

Future<void> _openCreateTeamDialog(WidgetTester tester) async {
  await tester.tap(find.byKey(const Key('teams_create_button')));
  await tester.pumpAndSettle();
}

bool _buttonEnabled(WidgetTester tester, Key key) {
  final button = tester.widget<FilledButton>(find.byKey(key));
  return button.onPressed != null;
}

void main() {
  testWidgets('create team dialog renders fields and blocks an empty name', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTeamApi.withTeam(_teamWithoutLead());
    await tester.pumpWidget(_wrap(teamApi: api, initialLocation: '/teams'));
    await tester.pumpAndSettle();

    await _openCreateTeamDialog(tester);
    expect(find.text('Create Team'), findsWidgets);
    expect(find.byKey(const Key('create_team_name_field')), findsOneWidget);
    expect(find.byKey(const Key('create_team_slug_field')), findsOneWidget);
    expect(find.byKey(const Key('create_team_lead_dropdown')), findsOneWidget);

    // Empty name fails validation and sends nothing.
    await tester.tap(find.byKey(const Key('create_team_submit_button')));
    await tester.pumpAndSettle();
    expect(find.text('Team name is required'), findsOneWidget);
    expect(api.createCalls, 0);

    // Invalid slug is rejected.
    await tester.enterText(
      find.byKey(const Key('create_team_name_field')),
      'Data Platform',
    );
    await tester.enterText(
      find.byKey(const Key('create_team_slug_field')),
      'Data_Platform',
    );
    await tester.tap(find.byKey(const Key('create_team_submit_button')));
    await tester.pumpAndSettle();
    expect(find.text('Lowercase alphanumeric with hyphens'), findsOneWidget);
    expect(api.createCalls, 0);
  });

  testWidgets('create team submits and shows the new team in the list', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTeamApi.withTeam(_teamWithoutLead());
    await tester.pumpWidget(_wrap(teamApi: api, initialLocation: '/teams'));
    await tester.pumpAndSettle();

    await _openCreateTeamDialog(tester);
    await tester.enterText(
      find.byKey(const Key('create_team_name_field')),
      'Data Platform',
    );
    // Slug is derived from the name.
    expect(
      tester
          .widget<TextFormField>(find.byKey(const Key('create_team_slug_field')))
          .controller!
          .text,
      'data-platform',
    );

    await tester.tap(find.byKey(const Key('create_team_lead_dropdown')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Team Lead (lead@promanage.local)').last);
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('create_team_submit_button')));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(api.createdName, 'Data Platform');
    expect(api.createdSlug, 'data-platform');
    expect(api.createdLeadId, 'e-lead');
    // Dialog closed and the refreshed list shows the new team.
    expect(find.byKey(const Key('create_team_name_field')), findsNothing);
    expect(find.text('Data Platform'), findsOneWidget);
  });

  testWidgets('create team shows a backend 409 and keeps the dialog open', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTeamApi.withTeam(_teamWithoutLead())
      ..createError = const ApiException(
        statusCode: 409,
        title: 'Conflict',
        detail: 'Team slug already exists.',
      );
    await tester.pumpWidget(_wrap(teamApi: api, initialLocation: '/teams'));
    await tester.pumpAndSettle();

    await _openCreateTeamDialog(tester);
    await tester.enterText(
      find.byKey(const Key('create_team_name_field')),
      'Backend',
    );
    await tester.tap(find.byKey(const Key('create_team_submit_button')));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(find.text('Team slug already exists.'), findsOneWidget);
    expect(find.byKey(const Key('create_team_submit_button')), findsOneWidget);
    expect(_buttonEnabled(tester, const Key('create_team_submit_button')), isTrue);
  });

  testWidgets('create team disables submit while the request is running', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final gate = Completer<void>();
    final api = _FakeTeamApi.withTeam(_teamWithoutLead())..createGate = gate;
    await tester.pumpWidget(_wrap(teamApi: api, initialLocation: '/teams'));
    await tester.pumpAndSettle();

    await _openCreateTeamDialog(tester);
    await tester.enterText(
      find.byKey(const Key('create_team_name_field')),
      'Slow Team',
    );
    await tester.tap(find.byKey(const Key('create_team_submit_button')));
    await tester.pump();

    expect(_buttonEnabled(tester, const Key('create_team_submit_button')), isFalse);

    // A second tap while busy must not send another request.
    await tester.tap(
      find.byKey(const Key('create_team_submit_button')),
      warnIfMissed: false,
    );
    await tester.pump();
    expect(api.createCalls, 1);

    gate.complete();
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('create_team_name_field')), findsNothing);
  });

  testWidgets('assign lead submits the selected employee and refreshes the team', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTeamApi.withTeam(_teamWithoutLead());
    await tester.pumpWidget(
      _wrap(teamApi: api, initialLocation: '/teams/t-backend'),
    );
    await tester.pumpAndSettle();
    expect(find.text('Team Lead: No lead assigned yet'), findsOneWidget);

    await tester.tap(find.byKey(const Key('team_assign_lead_button')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('assign_lead_employee_dropdown')), findsOneWidget);
    await tester.tap(find.byKey(const Key('assign_lead_submit_button')));
    await tester.pumpAndSettle();

    expect(api.assignCalls, 1);
    expect(api.assignedEmployeeId, 'e-lead');
    expect(api.assignedPreviousRole, PreviousLeadRole.senior);
    // Dialog closed and the refreshed detail shows the new lead.
    expect(find.byKey(const Key('assign_lead_employee_dropdown')), findsNothing);
    expect(
      find.text('Team Lead: Team Lead (e-lead@promanage.local)'),
      findsOneWidget,
    );
  });

  testWidgets('assign lead shows a backend 403 without closing the dialog', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTeamApi.withTeam(_teamWithLead())
      ..assignLeadError = const ApiException(
        statusCode: 403,
        title: 'Forbidden',
        detail: 'Only the Project Manager can assign team leads.',
      );
    await tester.pumpWidget(
      _wrap(teamApi: api, initialLocation: '/teams/t-backend'),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('team_assign_lead_button')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('assign_lead_submit_button')));
    await tester.pumpAndSettle();

    expect(api.assignCalls, 1);
    expect(
      find.text('Only the Project Manager can assign team leads.'),
      findsOneWidget,
    );
    expect(find.byKey(const Key('assign_lead_submit_button')), findsOneWidget);
  });
}
