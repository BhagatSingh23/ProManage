import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_api.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_models.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_screen.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/projects/data/project_api.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);

  @override
  AuthState build() => initial;
}

class _FakeProjectApi implements ProjectApi {
  @override
  Future<ProjectSummary?> getCurrentProject() async => ProjectSummary(
    id: 'p1',
    name: 'ProManage Core',
    slug: 'promanage-core',
    createdAt: DateTime.utc(2026, 12, 10),
  );

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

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

class _FakeDashboardApi implements DashboardApi {
  final Future<DashboardSummary?> Function({
    bool includeArchived,
    int activityLimit,
  })
  handler;

  _FakeDashboardApi(this.handler);

  @override
  Future<DashboardSummary?> getSummary({
    bool includeArchived = false,
    int activityLimit = 10,
  }) => handler(includeArchived: includeArchived, activityLimit: activityLimit);
}

UserSummary _user(String role) => UserSummary(
  id: 'u1',
  email: 'user@promanage.test',
  fullName: 'Test User',
  globalRole: role,
  status: 'ACTIVE',
);

Widget _pumpDashboard(UserSummary user, DashboardApi api) {
  return ProviderScope(
    overrides: [
      authControllerProvider.overrideWith(
        () => _FakeAuth(
          AuthState(status: AuthStatus.authenticated, user: user),
        ),
      ),
      projectApiProvider.overrideWithValue(_FakeProjectApi()),
      dashboardApiProvider.overrideWithValue(api),
    ],
    child: const MaterialApp(home: DashboardScreen()),
  );
}

DashboardSummary _sampleSummary({
  String scope = 'PM',
  int totalTeams = 2,
  int? dlqCount = 1,
}) {
  return DashboardSummary(
    scope: scope,
    projectId: 'p1',
    projectName: 'ProManage Core',
    totalTeams: totalTeams,
    activeTeams: totalTeams,
    archivedTeams: 0,
    totalDistinctMembers: 5,
    suspendedMembers: 1,
    totalTasks: 10,
    activeTasks: 6,
    completedTasks: 4,
    overdueTasks: 2,
    upcomingTasks: 3,
    unassignedTasks: 1,
    completionRate: 0.4,
    taskCountsByStatus: const {
      'BACKLOG': 1,
      'TODO': 2,
      'IN_PROGRESS': 2,
      'IN_REVIEW': 1,
      'BLOCKED': 0,
      'COMPLETED': 4,
    },
    dlqCount: dlqCount,
    unreadNotificationsCount: 1,
    teams: totalTeams == 0
        ? const []
        : const [
            DashboardTeamSummary(
              teamId: 't1',
              name: 'Backend',
              slug: 'backend',
              status: 'ACTIVE',
              leadEmployeeId: 'e1',
              leadName: 'Alice Lead',
              leadSuspended: false,
              activeMemberCount: 3,
              suspendedMemberCount: 0,
              totalTasks: 6,
              activeTasks: 3,
              completedTasks: 3,
              overdueTasks: 1,
              upcomingTasks: 2,
              unassignedTasks: 0,
              completionRate: 0.5,
              taskCountsByStatus: {
                'BACKLOG': 0,
                'TODO': 1,
                'IN_PROGRESS': 2,
                'IN_REVIEW': 0,
                'BLOCKED': 0,
                'COMPLETED': 3,
              },
            ),
            DashboardTeamSummary(
              teamId: 't2',
              name: 'Frontend',
              slug: 'frontend',
              status: 'ACTIVE',
              leadEmployeeId: 'e2',
              leadName: 'Bob Lead',
              leadSuspended: true,
              activeMemberCount: 2,
              suspendedMemberCount: 1,
              totalTasks: 4,
              activeTasks: 3,
              completedTasks: 1,
              overdueTasks: 1,
              upcomingTasks: 1,
              unassignedTasks: 1,
              completionRate: 0.25,
              taskCountsByStatus: {
                'BACKLOG': 1,
                'TODO': 1,
                'IN_PROGRESS': 0,
                'IN_REVIEW': 1,
                'BLOCKED': 0,
                'COMPLETED': 1,
              },
            ),
          ],
    recentNotifications: [
      AppNotification(
        id: 'n1',
        projectId: 'p1',
        kind: 'TASK_ASSIGNED',
        title: 'Task assigned: Fix auth',
        body: 'You were assigned.',
        linkRoute: '/tasks/1',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    ],
  );
}

void main() {
  testWidgets(
    'PM sees Leadership Dashboard metrics, DLQ card, status counts, and archived toggle',
    (tester) async {
      final calls = <bool>[];
      final api = _FakeDashboardApi(({
        bool includeArchived = false,
        int activityLimit = 10,
      }) async {
        calls.add(includeArchived);
        return _sampleSummary(scope: 'PM', dlqCount: 2);
      });

      await tester.pumpWidget(_pumpDashboard(_user('PM'), api));
      await tester.pumpAndSettle();

      expect(find.text('Leadership Dashboard'), findsOneWidget);
      expect(find.text('Scope: Project-wide (PM)'), findsOneWidget);
      expect(find.text('DLQ Dead Events'), findsOneWidget);
      expect(find.text('BACKLOG: 1'), findsOneWidget);
      expect(find.text('COMPLETED: 4'), findsOneWidget);
      expect(find.text('Backend'), findsOneWidget);
      expect(find.text('Frontend'), findsOneWidget);
      expect(find.text('Task assigned: Fix auth'), findsOneWidget);

      await tester.tap(find.text('Include Archived'));
      await tester.pumpAndSettle();
      expect(calls.first, isFalse);
      expect(calls.last, isTrue);
    },
  );

  testWidgets(
    'Dashboard renders on a phone-size screen without overflow',
    (tester) async {
      tester.view.physicalSize = const Size(360, 740);
      tester.view.devicePixelRatio = 1.0;
      addTearDown(tester.view.reset);
      final api = _FakeDashboardApi(({
        bool includeArchived = false,
        int activityLimit = 10,
      }) async => _sampleSummary(scope: 'PM', dlqCount: 2));

      await tester.pumpWidget(_pumpDashboard(_user('PM'), api));
      await tester.pumpAndSettle();

      // Scroll to the bottom so every section is built and laid out.
      for (var i = 0; i < 6; i++) {
        await tester.drag(find.byType(ListView), const Offset(0, -600));
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
      }
      expect(find.textContaining('Recent Notifications'), findsOneWidget);
    },
  );

  testWidgets(
    'Team Lead sees multi-team leadership scope without PM DLQ card',
    (tester) async {
      final api = _FakeDashboardApi(({
        bool includeArchived = false,
        int activityLimit = 10,
      }) async => _sampleSummary(scope: 'TEAM_LEAD', totalTeams: 2, dlqCount: null));

      await tester.pumpWidget(_pumpDashboard(_user('EMPLOYEE'), api));
      await tester.pumpAndSettle();

      expect(find.text('Leadership Dashboard'), findsOneWidget);
      expect(find.text('Scope: Team Lead (2)'), findsOneWidget);
      expect(find.text('DLQ Dead Events'), findsNothing);
      expect(find.text('Backend'), findsOneWidget);
    },
  );

  testWidgets(
    'Engineer (403 -> null) sees workspace overview without leadership section or error',
    (tester) async {
      final api = _FakeDashboardApi(({
        bool includeArchived = false,
        int activityLimit = 10,
      }) async => null);

      await tester.pumpWidget(_pumpDashboard(_user('EMPLOYEE'), api));
      await tester.pumpAndSettle();

      expect(find.text('ProManage Core'), findsOneWidget);
      expect(find.text('Leadership Dashboard'), findsNothing);
      expect(find.text('Retry'), findsNothing);
    },
  );

  testWidgets(
    'Leadership Dashboard handles loading, empty, and error/retry states',
    (tester) async {
      final completer = Completer<DashboardSummary?>();
      var shouldFail = true;
      final api = _FakeDashboardApi(({
        bool includeArchived = false,
        int activityLimit = 10,
      }) {
        if (!completer.isCompleted) {
          return completer.future;
        }
        if (shouldFail) {
          return Future.error(
            const ApiException(
              statusCode: 500,
              title: 'Server Error',
              detail: 'Dashboard unavailable',
            ),
          );
        }
        return Future.value(_sampleSummary(scope: 'PM', totalTeams: 0, dlqCount: 0));
      });

      await tester.pumpWidget(_pumpDashboard(_user('PM'), api));
      await tester.pump();
      expect(find.text('Loading leadership dashboard...'), findsOneWidget);

      // Transition to error state
      completer.completeError(
        const ApiException(
          statusCode: 500,
          title: 'Server Error',
          detail: 'Dashboard unavailable',
        ),
      );
      await tester.pumpAndSettle();
      await tester.drag(find.byType(ListView), const Offset(0, -300));
      await tester.pumpAndSettle();
      expect(find.text('Dashboard unavailable'), findsOneWidget);
      expect(find.text('Retry'), findsOneWidget);

      // Retry -> empty state (0 teams)
      shouldFail = false;
      await tester.tap(find.text('Retry'));
      await tester.pumpAndSettle();
      expect(find.text('No Teams in Scope'), findsOneWidget);
    },
  );
}
