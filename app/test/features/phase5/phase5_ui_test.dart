import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/router/app_router.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/notifications/data/notification_api.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/notifications/presentation/notifications_screen.dart';
import 'package:promanage_app/features/settings/data/admin_api.dart';
import 'package:promanage_app/features/settings/presentation/settings_screen.dart';
import 'package:promanage_app/features/tasks/data/task_api.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';
import 'package:promanage_app/features/tasks/presentation/task_detail_screen.dart';
import 'package:promanage_app/features/tasks/presentation/tasks_screen.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class FakeAuth extends AuthController {
  final AuthState initial;
  FakeAuth(this.initial);
  @override
  AuthState build() => initial;
}

class FakeTaskApi implements TaskApi {
  final List<TaskItem> items;
  final ApiException? updateError;
  final ApiException? getTaskError;
  int createCalls = 0;
  DateTime? lastDueDate;

  FakeTaskApi({required this.items, this.updateError, this.getTaskError});

  @override
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  }) async {
    return TaskPage(
      items: items,
      page: 0,
      size: size,
      totalElements: items.length,
      totalPages: 1,
    );
  }

  @override
  Future<TaskItem> getTask(String taskId) async {
    if (getTaskError != null) throw getTaskError!;
    return items.first;
  }

  @override
  Future<TaskItem> createTask(
    String teamId, {
    required String title,
    String? description,
    TaskPriority priority = TaskPriority.medium,
    String? assigneeEmployeeId,
    String? githubPrUrl,
    String? githubIssueUrl,
    int? githubIssueNumber,
    int? githubRepoId,
    DateTime? dueDate,
  }) async {
    createCalls++;
    lastDueDate = dueDate;
    return items.first;
  }

  @override
  Future<TaskItem> updateTask(
    String taskId, {
    String? title,
    String? description,
    TaskStatus? status,
    TaskPriority? priority,
    String? assigneeEmployeeId,
    bool clearAssignee = false,
    String? githubPrUrl,
    bool clearGithubPrUrl = false,
    String? githubIssueUrl,
    bool clearGithubIssueUrl = false,
    DateTime? dueDate,
    bool clearDueDate = false,
    int? expectedVersion,
  }) async {
    if (updateError != null) throw updateError!;
    return items.first;
  }

  @override
  Future<void> deleteTask(String taskId) async {}
}

class FakeNotificationApi implements NotificationApi {
  final List<AppNotification> items;
  bool markedAll = false;

  FakeNotificationApi(this.items);

  @override
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  }) async {
    final filtered = unreadOnly ? items.where((i) => i.isUnread).toList() : items;
    return NotificationPage(
      items: filtered,
      unreadCount: items.where((i) => i.isUnread).length,
    );
  }

  @override
  Future<AppNotification> markRead(String notificationId) async {
    final target = items.firstWhere((i) => i.id == notificationId);
    return target.copyWith(readAt: DateTime.utc(2026, 12, 10));
  }

  @override
  Future<void> markAllRead() async {
    markedAll = true;
  }
}

class FakeAdminApi implements AdminApi {
  int retried = 0;
  String? lastAction;
  String? lastTargetType;
  int lastPage = 0;
  final int totalPages;
  final ApiException? retryError;

  FakeAdminApi({this.totalPages = 1, this.retryError});

  @override
  Future<AuditLogPage> listAuditLogs({
    String? action,
    String? targetType,
    String? targetId,
    String? actorEmail,
    int page = 0,
    int size = 20,
  }) async {
    lastAction = action;
    lastTargetType = targetType;
    lastPage = page;
    return AuditLogPage(
      items: [
        AuditLogEntry(
          id: 'a-$page',
          actorEmail: 'pm@promanage.local',
          action: action?.isNotEmpty == true ? action! : 'TASK_CREATED',
          targetType: targetType?.isNotEmpty == true ? targetType! : 'TASK',
          targetId: 't1',
          metadata: const {'Password': '[REDACTED]'},
          createdAt: DateTime.utc(2026, 12, 10),
        ),
      ],
      page: page,
      totalPages: totalPages,
      totalElements: totalPages,
    );
  }

  @override
  Future<List<DeadOutboxEntry>> listDeadOutbox({int page = 0, int size = 25}) async {
    return [
      DeadOutboxEntry(
        id: 'e1',
        aggregateType: 'TASK',
        aggregateId: 't1',
        eventType: 'TASK_ASSIGNED',
        attempts: 5,
        maxAttempts: 5,
        lastError: 'Simulated failure',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    ];
  }

  @override
  Future<DlqSummary> getDlqSummary() async {
    return const DlqSummary(
      deadPostgresCount: 1,
      dlqStreamLength: 1,
      dlqStreamKey: 'promanage:outbox:dlq',
      dlqStreamNote: 'Inspection only',
    );
  }

  @override
  Future<void> retryDeadEvent(String eventId) async {
    if (retryError != null) throw retryError!;
    retried++;
  }
}

void main() {
  final sampleTask = TaskItem(
    id: 't1',
    projectId: 'p1',
    teamId: 'team1',
    teamName: 'Core Team',
    title: 'Build 5c UI',
    status: TaskStatus.todo,
    priority: TaskPriority.high,
    createdByUserId: 'u1',
    version: 1,
    createdAt: DateTime.utc(2026, 12, 10),
    updatedAt: DateTime.utc(2026, 12, 10),
  );

  final sampleTeam = TeamSummary(
    id: 'team1',
    projectId: 'p1',
    name: 'Core Team',
    slug: 'core-team',
    status: 'ACTIVE',
    memberCount: 2,
    createdAt: DateTime.utc(2026, 12, 10),
  );

  testWidgets('TasksScreen shows all 6 SPEC statuses, enforces role controls, and displays 409 conflict', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        key: UniqueKey(),
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u2',
                  email: 'eng@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          teamsListProvider.overrideWith((ref) async => [sampleTeam]),
          taskApiProvider.overrideWithValue(
            FakeTaskApi(
              items: [sampleTask],
              updateError: const ApiException(
                statusCode: 409,
                title: 'Conflict',
                detail: 'Cannot transition task from COMPLETED to TODO.',
              ),
            ),
          ),
        ],
        child: const MaterialApp(home: TasksScreen()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Backlog (0)'), findsOneWidget);
    expect(find.text('To Do (1)'), findsOneWidget);
    expect(find.text('In Progress (0)'), findsOneWidget);
    expect(find.text('In Review (0)'), findsOneWidget);
    expect(find.text('Blocked (0)'), findsOneWidget);
    expect(find.text('Completed (0)'), findsOneWidget);
    // Engineer cannot create tasks
    expect(find.text('New Task'), findsNothing);

    // Trigger status update -> displays 409 detail banner
    await tester.tap(find.text('To Do').first);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Completed').last);
    await tester.pumpAndSettle();
    expect(find.text('Cannot transition task from COMPLETED to TODO.'), findsOneWidget);
  });

  test('isSafeDeepLinkRoute rejects external and admin paths', () {
    expect(isSafeDeepLinkRoute('/tasks/123'), isTrue);
    expect(isSafeDeepLinkRoute('/chats/abc'), isTrue);
    expect(isSafeDeepLinkRoute('/admin/dlq'), isFalse);
    expect(isSafeDeepLinkRoute('https://evil.com'), isFalse);
    expect(isSafeDeepLinkRoute('/tasks/../admin'), isFalse);
  });

  testWidgets('NotificationsScreen renders unread items and marks read', (tester) async {
    final api = FakeNotificationApi([
      AppNotification(
        id: 'n1',
        projectId: 'p1',
        kind: 'TASK_ASSIGNED',
        title: 'Task assigned: Build 5c UI',
        body: 'You were assigned to "Build 5c UI".',
        linkRoute: '/tasks/t1',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    ]);

    await tester.pumpWidget(
      ProviderScope(
        key: UniqueKey(),
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'eng@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          notificationApiProvider.overrideWithValue(api),
        ],
        child: const MaterialApp(home: NotificationsScreen()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Task assigned: Build 5c UI'), findsOneWidget);
    await tester.tap(find.text('Mark all read'));
    await tester.pumpAndSettle();
    expect(api.markedAll, isTrue);
  });

  testWidgets('SettingsScreen hides Audit/DLQ for non-PM and PM sees DLQ retry confirmation', (tester) async {
    // Non-PM
    await tester.pumpWidget(
      ProviderScope(
        key: UniqueKey(),
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u2',
                  email: 'eng@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
        ],
        child: const MaterialApp(home: SettingsScreen()),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('User Settings'), findsOneWidget);
    expect(find.text('Audit Viewer'), findsNothing);
    expect(find.text('DLQ Console'), findsNothing);

    // PM on DLQ Console tab
    final adminApi = FakeAdminApi();
    await tester.pumpWidget(
      ProviderScope(
        key: UniqueKey(),
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'pm@test.local',
                  globalRole: 'PM',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          adminApiProvider.overrideWithValue(adminApi),
        ],
        child: const MaterialApp(home: SettingsScreen(initialTab: 3)),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('TASK_ASSIGNED (5/5)'), findsOneWidget);
    await tester.tap(find.text('Retry'));
    await tester.pumpAndSettle();
    expect(find.text('Retry DEAD Outbox Event'), findsOneWidget);
    await tester.tap(find.text('Retry').last);
    await tester.pumpAndSettle();
    expect(adminApi.retried, 1);
  });

  testWidgets('Router redirects non-PM away from /admin/audit and /admin/dlq', (tester) async {
    final container = ProviderContainer(
      overrides: [
        authControllerProvider.overrideWith(
          () => FakeAuth(
            const AuthState(
              status: AuthStatus.authenticated,
              user: UserSummary(
                id: 'u2',
                email: 'eng@test.local',
                globalRole: 'EMPLOYEE',
                status: 'ACTIVE',
              ),
            ),
          ),
        ),
      ],
    );
    addTearDown(container.dispose);

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: Consumer(
          builder: (context, ref, _) {
            final router = ref.watch(appRouterProvider);
            return MaterialApp.router(routerConfig: router);
          },
        ),
      ),
    );
    await tester.pumpAndSettle();

    final router = container.read(appRouterProvider);
    router.go('/admin/audit');
    await tester.pumpAndSettle();
    expect(router.routeInformationProvider.value.uri.path, '/dashboard');

    router.go('/admin/dlq');
    await tester.pumpAndSettle();
    expect(router.routeInformationProvider.value.uri.path, '/dashboard');
  });

  testWidgets('TasksScreen toggles between Board and List views', (tester) async {
    final taskApi = FakeTaskApi(items: [sampleTask]);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'pm@test.local',
                  globalRole: 'PM',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          taskApiProvider.overrideWithValue(taskApi),
          teamsListProvider.overrideWith((ref) async => [sampleTeam]),
        ],
        child: const MaterialApp(home: TasksScreen()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('To Do (1)'), findsOneWidget);
    await tester.tap(find.text('List'));
    await tester.pumpAndSettle();
    expect(find.text('To Do (1)'), findsNothing);
    expect(find.text('Build 5c UI'), findsOneWidget);
  });

  testWidgets('NotificationsScreen filters unreadOnly and marks single read', (tester) async {
    final api = FakeNotificationApi([
      AppNotification(
        id: 'n1',
        projectId: 'p1',
        kind: 'TASK_ASSIGNED',
        title: 'Unread Notif',
        body: 'Needs action',
        linkRoute: '/tasks/t1',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
      AppNotification(
        id: 'n2',
        projectId: 'p1',
        kind: 'INVITATION',
        title: 'Read Notif',
        body: 'Already read',
        linkRoute: '/dashboard',
        readAt: DateTime.utc(2026, 12, 10),
        createdAt: DateTime.utc(2026, 12, 9),
      ),
    ]);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'eng@test.local',
                  globalRole: 'EMPLOYEE',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          notificationApiProvider.overrideWithValue(api),
        ],
        child: const MaterialApp(home: NotificationsScreen()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Unread Notif'), findsOneWidget);
    expect(find.text('Read Notif'), findsOneWidget);

    await tester.tap(find.text('Unread only'));
    await tester.pumpAndSettle();
    expect(find.text('Unread Notif'), findsOneWidget);
    expect(find.text('Read Notif'), findsNothing);

    await tester.tap(find.text('Mark read'));
    await tester.pumpAndSettle();
  });

  test('isSafeDeepLinkRoute allows internal routes and rejects unsafe/external links', () {
    expect(isSafeDeepLinkRoute('/tasks/123'), isTrue);
    expect(isSafeDeepLinkRoute('/teams/abc'), isTrue);
    expect(isSafeDeepLinkRoute('/dashboard'), isTrue);
    expect(isSafeDeepLinkRoute('/github'), isTrue);
    expect(isSafeDeepLinkRoute('https://evil.example/phish'), isFalse);
    expect(isSafeDeepLinkRoute('//evil.example/phish'), isFalse);
    expect(isSafeDeepLinkRoute('javascript:alert(1)'), isFalse);
    expect(isSafeDeepLinkRoute('/unknown/route'), isFalse);
    expect(isSafeDeepLinkRoute(null), isFalse);
  });

  testWidgets('SettingsScreen Audit Viewer applies filters and pagination', (tester) async {
    final adminApi = FakeAdminApi(totalPages: 2);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'pm@test.local',
                  globalRole: 'PM',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          adminApiProvider.overrideWithValue(adminApi),
        ],
        child: const MaterialApp(home: SettingsScreen(initialTab: 2)),
      ),
    );
    await tester.pumpAndSettle();

    await tester.enterText(find.widgetWithText(TextField, 'Action filter'), 'TASK_UPDATED');
    await tester.enterText(find.widgetWithText(TextField, 'Target type filter'), 'TASK');
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();
    expect(adminApi.lastAction, 'TASK_UPDATED');
    expect(adminApi.lastTargetType, 'TASK');

    await tester.tap(find.text('Next'));
    await tester.pumpAndSettle();
    expect(adminApi.lastPage, 1);
  });

  testWidgets('SettingsScreen DLQ Console shows 409 conflict banner on concurrent retry', (tester) async {
    final adminApi = FakeAdminApi(
      retryError: const ApiException(
        statusCode: 409,
        title: 'Conflict',
        detail: 'Outbox event is no longer DEAD.',
      ),
    );
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              const AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u1',
                  email: 'pm@test.local',
                  globalRole: 'PM',
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
          adminApiProvider.overrideWithValue(adminApi),
        ],
        child: const MaterialApp(home: SettingsScreen(initialTab: 3)),
      ),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.text('Retry'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Retry').last);
    await tester.pumpAndSettle();
    expect(find.text('Outbox event is no longer DEAD.'), findsOneWidget);
  });

  testWidgets('Router allows PM on /admin/audit and /admin/dlq, and blocks LEAD, SENIOR, ENGINEER', (tester) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    Future<String> checkRole(String role, String path) async {
      final container = ProviderContainer(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuth(
              AuthState(
                status: AuthStatus.authenticated,
                user: UserSummary(
                  id: 'u-$role',
                  email: '$role@test.local',
                  globalRole: role,
                  status: 'ACTIVE',
                ),
              ),
            ),
          ),
        ],
      );
      addTearDown(container.dispose);

      await tester.pumpWidget(
        UncontrolledProviderScope(
          key: UniqueKey(),
          container: container,
          child: Consumer(
            builder: (context, ref, _) {
              final router = ref.watch(appRouterProvider);
              return MaterialApp.router(routerConfig: router);
            },
          ),
        ),
      );
      await tester.pumpAndSettle();

      final router = container.read(appRouterProvider);
      router.go(path);
      await tester.pumpAndSettle();
      return router.routeInformationProvider.value.uri.path;
    }

    expect(await checkRole('PM', '/admin/audit'), '/admin/audit');
    expect(await checkRole('PM', '/admin/dlq'), '/admin/dlq');
    expect(await checkRole('LEAD', '/admin/audit'), '/dashboard');
    expect(await checkRole('SENIOR', '/admin/dlq'), '/dashboard');
    expect(await checkRole('ENGINEER', '/admin/audit'), '/dashboard');
  });

  testWidgets('Opening a notification whose task was deleted renders 404 error state cleanly', (tester) async {
    final notifApi = FakeNotificationApi([
      AppNotification(
        id: 'n-del',
        projectId: 'p1',
        kind: 'TASK_ASSIGNED',
        title: 'Task assigned: Deleted Task',
        body: 'Assigned before deletion',
        linkRoute: '/tasks/deleted-task-id',
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    ]);
    final taskApi = FakeTaskApi(
      items: const [],
      getTaskError: const ApiException(
        statusCode: 404,
        title: 'Not Found',
        detail: 'Task not found.',
      ),
    );
    final container = ProviderContainer(
      overrides: [
        authControllerProvider.overrideWith(
          () => FakeAuth(
            const AuthState(
              status: AuthStatus.authenticated,
              user: UserSummary(
                id: 'u1',
                email: 'eng@test.local',
                globalRole: 'EMPLOYEE',
                status: 'ACTIVE',
              ),
            ),
          ),
        ),
        notificationApiProvider.overrideWithValue(notifApi),
        taskApiProvider.overrideWithValue(taskApi),
        teamsListProvider.overrideWith((ref) async => [sampleTeam]),
      ],
    );
    addTearDown(container.dispose);

    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: Consumer(
          builder: (context, ref, _) {
            final router = ref.watch(appRouterProvider);
            return MaterialApp.router(routerConfig: router);
          },
        ),
      ),
    );
    await tester.pumpAndSettle();

    final router = container.read(appRouterProvider);
    router.go('/notifications');
    await tester.pumpAndSettle();

    expect(find.text('Task assigned: Deleted Task'), findsOneWidget);
    await tester.tap(find.text('Task assigned: Deleted Task'));
    await tester.pumpAndSettle();

    expect(find.byType(TaskDetailScreen), findsOneWidget);
    expect(find.textContaining('Task not found.'), findsOneWidget);
  });
}
