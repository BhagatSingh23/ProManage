import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/tasks/data/task_api.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';
import 'package:promanage_app/features/tasks/presentation/task_detail_screen.dart';
import 'package:promanage_app/features/tasks/presentation/tasks_screen.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';
import 'package:promanage_app/features/teams/presentation/team_controller.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);
  @override
  AuthState build() => initial;
}

class _FakeTaskApi implements TaskApi {
  int listCalls = 0;
  String? lastCreatedIssueUrl;
  String? lastUpdatedTitle;
  int? lastExpectedVersion;
  ApiException? updateError;
  TaskItem task = TaskItem(
    id: 't1',
    projectId: 'p1',
    teamId: 'team1',
    teamName: 'Core Team',
    title: 'Fix auth bug',
    description: 'Initial desc',
    status: TaskStatus.todo,
    priority: TaskPriority.medium,
    createdByUserId: 'u1',
    githubIssueUrl: 'https://github.com/acme/repo/issues/42',
    githubIssueNumber: 42,
    version: 3,
    createdAt: DateTime.utc(2026, 12, 1),
    updatedAt: DateTime.utc(2026, 12, 1),
  );

  @override
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  }) async {
    listCalls++;
    return TaskPage(
      items: [task],
      page: 0,
      size: 50,
      totalElements: 1,
      totalPages: 1,
    );
  }

  @override
  Future<TaskItem> getTask(String taskId) async => task;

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
    lastCreatedIssueUrl = githubIssueUrl;
    return task;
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
    lastUpdatedTitle = title;
    lastExpectedVersion = expectedVersion;
    task = TaskItem(
      id: task.id,
      projectId: task.projectId,
      teamId: task.teamId,
      teamName: task.teamName,
      title: title ?? task.title,
      description: description ?? task.description,
      status: status ?? task.status,
      priority: priority ?? task.priority,
      createdByUserId: task.createdByUserId,
      githubPrUrl: githubPrUrl ?? task.githubPrUrl,
      githubIssueUrl: githubIssueUrl ?? task.githubIssueUrl,
      githubIssueNumber: task.githubIssueNumber,
      version: task.version + 1,
      createdAt: task.createdAt,
      updatedAt: task.updatedAt,
    );
    return task;
  }

  @override
  Future<void> deleteTask(String taskId) async {}
}

TeamSummary _teamWithMyRole(String myRole) => TeamSummary(
  id: 'team1',
  projectId: 'p1',
  name: 'Core Team',
  slug: 'core-team',
  status: 'ACTIVE',
  myRole: myRole,
  memberCount: 2,
  createdAt: DateTime.utc(2026, 12, 1),
);

UserSummary _user(String role) => UserSummary(
  id: 'u1',
  email: 'dev@promanage.test',
  fullName: 'Dev User',
  globalRole: role,
  status: 'ACTIVE',
);

void main() {
  testWidgets(
    'TasksScreen shows New Task for SENIOR and refreshes on tap',
    (tester) async {
      final api = _FakeTaskApi();
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _user('EMPLOYEE')),
              ),
            ),
            taskApiProvider.overrideWithValue(api),
            teamsListProvider.overrideWith((ref) async => [_teamWithMyRole('SENIOR')]),
          ],
          child: const MaterialApp(home: TasksScreen()),
        ),
      );
      await tester.pumpAndSettle();

      expect(find.text('New Task'), findsOneWidget);
      final beforeCalls = api.listCalls;
      await tester.tap(find.byKey(const Key('tasks_refresh_btn')));
      await tester.pumpAndSettle();
      expect(api.listCalls, greaterThan(beforeCalls));
    },
  );

  testWidgets(
    'TasksScreen hides New Task for ENGINEER',
    (tester) async {
      final api = _FakeTaskApi();
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _user('EMPLOYEE')),
              ),
            ),
            taskApiProvider.overrideWithValue(api),
            teamsListProvider.overrideWith((ref) async => [_teamWithMyRole('ENGINEER')]),
          ],
          child: const MaterialApp(home: TasksScreen()),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('New Task'), findsNothing);
    },
  );

  testWidgets(
    'TaskDetailScreen displays GitHub issue link, edits with expectedVersion, and shows 409 error',
    (tester) async {
      final api = _FakeTaskApi();
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(
              () => _FakeAuth(
                AuthState(status: AuthStatus.authenticated, user: _user('EMPLOYEE')),
              ),
            ),
            taskApiProvider.overrideWithValue(api),
            teamsListProvider.overrideWith((ref) async => [_teamWithMyRole('SENIOR')]),
            teamDetailProvider('team1').overrideWith(
              (ref) async => TeamDetail(
                id: 'team1',
                projectId: 'p1',
                name: 'Core Team',
                slug: 'core-team',
                status: 'ACTIVE',
                members: const [],
                createdAt: DateTime.utc(2026, 12, 1),
              ),
            ),
          ],
          child: const MaterialApp(home: TaskDetailScreen(taskId: 't1')),
        ),
      );
      await tester.pumpAndSettle();

      expect(
        find.text('GitHub Issue #42: https://github.com/acme/repo/issues/42'),
        findsOneWidget,
      );
      await tester.tap(find.byKey(const Key('task_edit_btn')));
      await tester.pumpAndSettle();

      await tester.enterText(
        find.byKey(const Key('edit_task_title_field')),
        'Updated auth bug',
      );
      await tester.tap(find.text('Save'));
      await tester.pumpAndSettle();

      expect(api.lastUpdatedTitle, 'Updated auth bug');
      expect(api.lastExpectedVersion, 3);

      // 409 conflict surfaces clearly
      api.updateError = const ApiException(
        statusCode: 409,
        title: 'Version Conflict',
        detail: 'Task was modified concurrently.',
      );
      await tester.tap(find.byKey(const Key('task_edit_btn')));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Save'));
      await tester.pumpAndSettle();
      expect(find.text('Task was modified concurrently.'), findsOneWidget);
    },
  );
}
