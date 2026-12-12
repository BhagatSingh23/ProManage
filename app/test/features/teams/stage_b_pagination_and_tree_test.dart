import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/data/chat_api.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/data/chat_ws_client.dart';
import 'package:promanage_app/features/chat/presentation/chats_screen.dart';
import 'package:promanage_app/features/employees/data/employee_api.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/employees/presentation/employees_screen.dart';
import 'package:promanage_app/features/notifications/data/notification_api.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/notifications/presentation/notifications_screen.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';
import 'package:promanage_app/features/tasks/data/task_api.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';
import 'package:promanage_app/features/tasks/presentation/tasks_screen.dart';
import 'package:promanage_app/features/teams/data/team_api.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/hierarchy_screen.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';
import 'package:promanage_app/features/teams/presentation/teams_screen.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);
  @override
  AuthState build() => initial;
}

UserSummary _pmUser() => const UserSummary(
  id: 'u-pm',
  email: 'pm@promanage.test',
  fullName: 'PM User',
  globalRole: 'PM',
  status: 'ACTIVE',
);

class _PagedEmployeeApi extends Fake implements EmployeeApi {
  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) async {
    final all = List.generate(
      101,
      (i) => EmployeeSummary(
        id: 'e-${i + 1}',
        projectId: 'p1',
        email: 'emp${i + 1}@promanage.test',
        fullName: 'Employee ${i + 1}',
        status: 'ACTIVE',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    );
    final start = page * size;
    final end = (start + size).clamp(0, all.length);
    return PageResult(
      items: start >= all.length ? const [] : all.sublist(start, end),
      page: page,
      size: size,
      totalElements: all.length,
      totalPages: (all.length / size).ceil(),
    );
  }
}

class _PagedTeamApi extends Fake implements TeamApi {
  final ProjectHierarchy? hierarchy;
  _PagedTeamApi({this.hierarchy});

  @override
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
    int page = 0,
    int size = 50,
  }) async {
    final all = List.generate(
      55,
      (i) => TeamSummary(
        id: 't-${i + 1}',
        projectId: 'p1',
        name: 'Team ${i + 1}',
        slug: 'team-${i + 1}',
        status: 'ACTIVE',
        memberCount: 2,
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    );
    final start = page * size;
    final end = (start + size).clamp(0, all.length);
    return PageResult(
      items: start >= all.length ? const [] : all.sublist(start, end),
      page: page,
      size: size,
      totalElements: all.length,
      totalPages: (all.length / size).ceil(),
    );
  }

  @override
  Future<ProjectHierarchy> getHierarchy() async => hierarchy!;
}

class _PagedTaskApi extends Fake implements TaskApi {
  @override
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  }) async {
    final all = List.generate(
      52,
      (i) => TaskItem(
        id: 'task-${i + 1}',
        projectId: 'p1',
        teamId: 't1',
        teamName: 'Core',
        title: 'Task ${i + 1}',
        status: TaskStatus.todo,
        priority: TaskPriority.medium,
        createdByUserId: 'u-pm',
        version: 0,
        createdAt: DateTime.utc(2026, 12, 10),
        updatedAt: DateTime.utc(2026, 12, 10),
      ),
    );
    final start = page * size;
    final end = (start + size).clamp(0, all.length);
    return TaskPage(
      items: start >= all.length ? const [] : all.sublist(start, end),
      page: page,
      size: size,
      totalElements: all.length,
      totalPages: (all.length / size).ceil(),
    );
  }
}

class _PagedNotificationApi extends Fake implements NotificationApi {
  final bool failMarkRead;
  _PagedNotificationApi({this.failMarkRead = false});

  @override
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  }) async {
    final all = List.generate(
      52,
      (i) => AppNotification(
        id: 'n-${i + 1}',
        projectId: 'p1',
        kind: 'TASK_ASSIGNED',
        title: 'Notification ${i + 1}',
        body: 'Body ${i + 1}',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    );
    final start = page * size;
    final end = (start + size).clamp(0, all.length);
    return NotificationPage(
      items: start >= all.length ? const [] : all.sublist(start, end),
      unreadCount: all.length,
      page: page,
      totalElements: all.length,
      totalPages: (all.length / size).ceil(),
    );
  }

  @override
  Future<AppNotification> markRead(String notificationId) async {
    if (failMarkRead) {
      throw const ApiException(
        statusCode: 500,
        title: 'Server Error',
        detail: 'Could not mark notification read',
      );
    }
    return AppNotification(
      id: notificationId,
      projectId: 'p1',
      kind: 'TASK_ASSIGNED',
      title: 'Notification 1',
      body: 'Body 1',
      readAt: DateTime.utc(2026, 12, 10),
      createdAt: DateTime.utc(2026, 12, 10),
    );
  }
}

class _PagedChatApi extends Fake implements ChatApi {
  @override
  Future<ChatRoomsPage> listRoomsPage({int page = 0, int size = 50}) async {
    final all = List.generate(
      52,
      (i) => ChatRoomSummary(
        id: 'r-${i + 1}',
        projectId: 'p1',
        teamId: 't-${i + 1}',
        roomType: ChatRoomType.team,
        name: 'Room ${i + 1}',
        status: ChatRoomStatus.active,
        memberCount: 3,
        latestSeq: 1,
        lastReadSeq: 0,
        unreadCount: 0,
        updatedAt: DateTime.utc(2026, 12, 10),
      ),
    );
    final start = page * size;
    final end = (start + size).clamp(0, all.length);
    return ChatRoomsPage(
      items: start >= all.length ? const [] : all.sublist(start, end),
      totalCount: all.length,
      hasMore: end < all.length,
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

void main() {
  testWidgets(
    'EmployeesScreen pages past 100 items via Load more',
    (tester) async {
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            employeeApiProvider.overrideWithValue(_PagedEmployeeApi()),
          ],
          child: const MaterialApp(home: EmployeesScreen()),
        ),
      );
      await tester.pumpAndSettle();

      final listScrollable = find.byType(Scrollable).last;
      expect(find.text('Employee 1'), findsOneWidget);
      await tester.scrollUntilVisible(
        find.byKey(const Key('employees_load_more_button')),
        400,
        scrollable: listScrollable,
      );
      await tester.tap(find.byKey(const Key('employees_load_more_button')));
      await tester.pumpAndSettle();

      await tester.scrollUntilVisible(
        find.byKey(const Key('employees_load_more_button')),
        400,
        scrollable: listScrollable,
      );
      await tester.tap(find.byKey(const Key('employees_load_more_button')));
      await tester.pumpAndSettle();

      await tester.scrollUntilVisible(
        find.text('Employee 101'),
        400,
        scrollable: listScrollable,
      );
      expect(find.text('Employee 101'), findsOneWidget);
    },
  );

  testWidgets('TeamsScreen pages past 50 items via Load more', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => _FakeAuth(
              AuthState(status: AuthStatus.authenticated, user: _pmUser()),
            ),
          ),
          teamApiProvider.overrideWithValue(_PagedTeamApi()),
        ],
        child: const MaterialApp(home: TeamsScreen()),
      ),
    );
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(
      find.byKey(const Key('teams_load_more_button')),
      400,
    );
    await tester.tap(find.byKey(const Key('teams_load_more_button')));
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(find.text('Team 55'), 400);
    expect(find.text('Team 55'), findsOneWidget);
  });

  testWidgets('TasksScreen pages past 50 items via Load more', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => _FakeAuth(
              AuthState(status: AuthStatus.authenticated, user: _pmUser()),
            ),
          ),
          taskApiProvider.overrideWithValue(_PagedTaskApi()),
          teamsListProvider.overrideWith(
            (ref) async => [
              TeamSummary(
                id: 't1',
                projectId: 'p1',
                name: 'Core',
                slug: 'core',
                status: 'ACTIVE',
                memberCount: 2,
                createdAt: DateTime.utc(2026, 12, 10),
              ),
            ],
          ),
        ],
        child: const MaterialApp(home: TasksScreen()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('tasks_load_more_button')), findsOneWidget);
    await tester.tap(find.byKey(const Key('tasks_load_more_button')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('tasks_load_more_button')), findsNothing);
  });

  testWidgets(
    'NotificationsScreen pages past 50 items and surfaces mark-read errors',
    (tester) async {
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _pmUser()),
              ),
            ),
            notificationApiProvider.overrideWithValue(
              _PagedNotificationApi(failMarkRead: true),
            ),
          ],
          child: const MaterialApp(home: NotificationsScreen()),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.text('Mark read').first);
      await tester.pumpAndSettle();
      expect(find.text('Could not mark notification read'), findsOneWidget);

      await tester.scrollUntilVisible(
        find.byKey(const Key('notifications_load_more_button')),
        400,
      );
      await tester.tap(find.byKey(const Key('notifications_load_more_button')));
      await tester.pumpAndSettle();

      await tester.scrollUntilVisible(find.text('Notification 52'), 400);
      expect(find.text('Notification 52'), findsOneWidget);
    },
  );

  testWidgets('ChatsScreen pages past 50 rooms via Load more', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => _FakeAuth(
              AuthState(status: AuthStatus.authenticated, user: _pmUser()),
            ),
          ),
          chatApiProvider.overrideWithValue(_PagedChatApi()),
          chatWsClientProvider.overrideWithValue(_FakeWs()),
        ],
        child: const MaterialApp(home: ChatsScreen()),
      ),
    );
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(
      find.byKey(const Key('chats_load_more_button')),
      400,
    );
    await tester.tap(find.byKey(const Key('chats_load_more_button')));
    await tester.pumpAndSettle();

    await tester.scrollUntilVisible(find.text('Room 52'), 400);
    expect(find.text('Room 52'), findsOneWidget);
  });

  testWidgets(
    'HierarchyScreen renders visual tree with expand/collapse at narrow and wide widths',
    (tester) async {
      final hierarchy = ProjectHierarchy(
        projectId: 'p1',
        projectName: 'ProManage Core',
        projectSlug: 'promanage-core',
        pm: const ProjectPmSummary(
          userId: 'u-pm',
          email: 'pm@promanage.test',
          fullName: 'Paula Manager',
        ),
        teams: [
          TeamDetail(
            id: 't1',
            projectId: 'p1',
            name: 'Backend',
            slug: 'backend',
            status: 'ACTIVE',
            createdAt: DateTime.utc(2026, 12, 10),
            members: [
              TeamMember(
                employeeId: 'e1',
                email: 'lead@promanage.test',
                fullName: 'Alice Lead',
                employeeStatus: 'ACTIVE',
                role: 'LEAD',
                joinedAt: DateTime.utc(2026, 12, 10),
              ),
              TeamMember(
                employeeId: 'e2',
                email: 'sen@promanage.test',
                fullName: 'Sam Senior',
                employeeStatus: 'ACTIVE',
                role: 'SENIOR',
                joinedAt: DateTime.utc(2026, 12, 10),
              ),
              TeamMember(
                employeeId: 'e3',
                email: 'eng@promanage.test',
                fullName: 'Eva Engineer',
                employeeStatus: 'ACTIVE',
                role: 'ENGINEER',
                joinedAt: DateTime.utc(2026, 12, 10),
              ),
            ],
          ),
        ],
      );

      for (final size in [const Size(380, 700), const Size(1280, 900)]) {
        tester.view.physicalSize = size;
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
              teamApiProvider.overrideWithValue(
                _PagedTeamApi(hierarchy: hierarchy),
              ),
            ],
            child: const MaterialApp(home: HierarchyScreen()),
          ),
        );
        await tester.pumpAndSettle();

        expect(find.byKey(const Key('hierarchy_project_node')), findsOneWidget);
        expect(find.byKey(const Key('hierarchy_tree_trunk')), findsOneWidget);
        expect(find.text('Team Lead'), findsOneWidget);
        expect(find.text('Seniors'), findsOneWidget);
        expect(find.text('Engineers'), findsOneWidget);
        expect(find.text('Alice Lead'), findsOneWidget);
        expect(find.text('Sam Senior'), findsOneWidget);
        expect(find.text('Eva Engineer'), findsOneWidget);

        await tester.tap(find.byKey(const Key('hierarchy_toggle_backend')));
        await tester.pumpAndSettle();
        expect(find.text('Eva Engineer'), findsNothing);

        await tester.tap(find.byKey(const Key('hierarchy_toggle_backend')));
        await tester.pumpAndSettle();
        expect(find.text('Eva Engineer'), findsOneWidget);
      }
    },
  );
}
