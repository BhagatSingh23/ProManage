import 'dart:convert';
import 'dart:typed_data';

import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_models.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_controller.dart';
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
  final List<TaskItem> items;
  int createCalls = 0;
  DateTime? lastDueDate;
  String? lastTitle;

  _FakeTaskApi({required this.items});

  @override
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  }) async => TaskPage(
    items: items,
    page: 0,
    size: size,
    totalElements: items.length,
    totalPages: 1,
  );

  @override
  Future<TaskItem> getTask(String taskId) async => items.first;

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
    lastTitle = title;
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
  }) async => items.first;

  @override
  Future<void> deleteTask(String taskId) async {}
}

class _CapturingAdapter implements HttpClientAdapter {
  RequestOptions? options;

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) async {
    this.options = options;
    return ResponseBody.fromString(
      jsonEncode({
        'id': 't1',
        'projectId': 'p1',
        'teamId': 'team1',
        'teamName': 'Core Team',
        'title': 'Ship it',
        'status': 'TODO',
        'priority': 'HIGH',
        'createdByUserId': 'u1',
        'version': 1,
        'createdAt': '2026-12-10T00:00:00Z',
        'updatedAt': '2026-12-10T00:00:00Z',
      }),
      201,
      headers: {
        Headers.contentTypeHeader: [Headers.jsonContentType],
      },
    );
  }

  @override
  void close({bool force = false}) {}
}

class _CountingDashboard extends DashboardSummaryNotifier {
  static int builds = 0;

  @override
  Future<DashboardSummary?> build() async {
    builds++;
    return null;
  }
}

TaskItem _task({DateTime? dueDate}) => TaskItem(
  id: 't1',
  projectId: 'p1',
  teamId: 'team1',
  teamName: 'Core Team',
  title: 'Ship due dates',
  status: TaskStatus.todo,
  priority: TaskPriority.high,
  createdByUserId: 'u1',
  dueDate: dueDate,
  version: 1,
  createdAt: DateTime.utc(2026, 12, 10),
  updatedAt: DateTime.utc(2026, 12, 10),
);

final _team = TeamSummary(
  id: 'team1',
  projectId: 'p1',
  name: 'Core Team',
  slug: 'core-team',
  status: 'ACTIVE',
  memberCount: 2,
  createdAt: DateTime.utc(2026, 12, 10),
);

const _pmUser = UserSummary(
  id: 'u-pm',
  email: 'pm@test.local',
  fullName: 'PM',
  globalRole: 'PM',
  status: 'ACTIVE',
);

Widget _wrap(_FakeTaskApi api, {required Widget home}) => ProviderScope(
  key: UniqueKey(),
  overrides: [
    authControllerProvider.overrideWith(
      () => _FakeAuth(
        const AuthState(status: AuthStatus.authenticated, user: _pmUser),
      ),
    ),
    teamsListProvider.overrideWith((ref) async => [_team]),
    teamDetailProvider.overrideWith(
      (ref, teamId) async => TeamDetail(
        id: teamId,
        projectId: 'p1',
        name: 'Core Team',
        slug: 'core-team',
        status: 'ACTIVE',
        members: const [],
        createdAt: DateTime.utc(2026, 12, 10),
      ),
    ),
    taskApiProvider.overrideWithValue(api),
    dashboardSummaryProvider.overrideWith(_CountingDashboard.new),
  ],
  child: MaterialApp(
    home: Column(
      children: [
        Consumer(
          builder: (context, ref, _) {
            ref.watch(dashboardSummaryProvider);
            return const SizedBox.shrink();
          },
        ),
        Expanded(child: home),
      ],
    ),
  ),
);

void main() {
  group('due date conversion', () {
    test('a picked local day becomes the end of that local day in UTC', () {
      final picked = DateTime(2027, 1, 31);
      final api = dueDateToApiInstant(picked);

      expect(api.isUtc, isTrue);
      final back = api.toLocal();
      expect(back.year, 2027);
      expect(back.month, 1);
      expect(back.day, 31);
      expect(back.hour, 23);
      expect(back.minute, 59);
      expect(formatDueDate(api), '2027-01-31');
    });

    test('midnight and end of day stay on the same local calendar day', () {
      final startOfDay = DateTime(2027, 3, 1, 0, 0);
      final endOfDay = DateTime(2027, 3, 1, 23, 59);
      expect(formatDueDate(dueDateToApiInstant(startOfDay)), '2027-03-01');
      expect(formatDueDate(dueDateToApiInstant(endOfDay)), '2027-03-01');
      expect(
        dueDateLocalDay(dueDateToApiInstant(startOfDay)),
        DateTime(2027, 3, 1),
      );
    });

    test('a missing due date formats as empty text', () {
      expect(formatDueDate(null), '');
      expect(dueDateLocalDay(null), isNull);
    });
  });

  testWidgets('PM creates a task with a due date from the picker', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTaskApi(items: [_task()]);
    await tester.pumpWidget(
      _wrap(api, home: const TasksScreen()),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.text('New Task'));
    await tester.pumpAndSettle();

    await tester.enterText(find.byType(TextField).first, 'Ship due dates');

    // The picker starts on today; accept it.
    await tester.tap(find.byKey(const Key('task_due_date_picker')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('OK'));
    await tester.pumpAndSettle();

    final today = DateTime.now();
    expect(
      find.text('Due ${formatDueDate(dueDateToApiInstant(today))}'),
      findsWidgets,
    );

    await tester.tap(find.text('Create'));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(api.lastTitle, 'Ship due dates');
    expect(api.lastDueDate, isNotNull);
    expect(api.lastDueDate!.year, today.year);
    expect(api.lastDueDate!.month, today.month);
    expect(api.lastDueDate!.day, today.day);
    expect(find.text('Create'), findsNothing);
  });

  testWidgets('a future due date picked in the UI is sent as end of that local day', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final now = DateTime.now();
    final nextMonth = DateTime(now.year, now.month + 1);
    final picked = DateTime(nextMonth.year, nextMonth.month, 15);
    final api = _FakeTaskApi(items: [_task()]);
    await tester.pumpWidget(_wrap(api, home: const TasksScreen()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('New Task'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, 'Future deadline');
    await tester.tap(find.byKey(const Key('task_due_date_picker')));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Next month'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('15').last);
    await tester.pumpAndSettle();
    await tester.tap(find.text('OK'));
    await tester.pumpAndSettle();

    await tester.tap(find.text('Create'));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(dueDateLocalDay(api.lastDueDate), picked);
    expect(
      formatDueDate(api.lastDueDate),
      '${picked.year}-${picked.month.toString().padLeft(2, '0')}-15',
    );
  });

  group('DioTaskApi request body', () {
    test('createTask sends the picked day as the end of that local day', () async {
      final adapter = _CapturingAdapter();
      final dio = Dio(BaseOptions(baseUrl: 'http://localhost:8080'))
        ..httpClientAdapter = adapter;
      final api = DioTaskApi(dio);
      final picked = DateTime(2027, 4, 9);

      await api.createTask('team1', title: 'Ship it', dueDate: picked);

      final body = adapter.options!.data as Map<String, dynamic>;
      final sent = DateTime.parse(body['dueDate'] as String);
      expect(sent, dueDateToApiInstant(picked));
      expect(sent.isUtc, isTrue);
      expect(formatDueDate(sent), '2027-04-09');
    });

    test('createTask without a due date sends no dueDate field', () async {
      final adapter = _CapturingAdapter();
      final dio = Dio(BaseOptions(baseUrl: 'http://localhost:8080'))
        ..httpClientAdapter = adapter;
      final api = DioTaskApi(dio);

      await api.createTask('team1', title: 'No date');

      final body = adapter.options!.data as Map<String, dynamic>;
      expect(body.containsKey('dueDate'), isFalse);
    });
  });

  testWidgets('a past due date is kept as the local calendar day', (tester) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final now = DateTime.now();
    final previousMonth = DateTime(now.year, now.month - 1);
    final picked = DateTime(previousMonth.year, previousMonth.month, 10);
    final api = _FakeTaskApi(items: [_task()]);
    await tester.pumpWidget(_wrap(api, home: const TasksScreen()));
    await tester.pumpAndSettle();

    await tester.tap(find.text('New Task'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, 'Late task');
    await tester.tap(find.byKey(const Key('task_due_date_picker')));
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Previous month'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('10').last);
    await tester.pumpAndSettle();
    await tester.tap(find.text('OK'));
    await tester.pumpAndSettle();

    await tester.tap(find.text('Create'));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(dueDateLocalDay(api.lastDueDate), picked);
    expect(api.lastDueDate!.isBefore(DateTime.now()), isTrue);
  });

  testWidgets('creating a task refreshes dashboard overdue/upcoming data', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    _CountingDashboard.builds = 0;
    final api = _FakeTaskApi(items: [_task()]);
    await tester.pumpWidget(_wrap(api, home: const TasksScreen()));
    await tester.pumpAndSettle();
    final before = _CountingDashboard.builds;

    await tester.tap(find.text('New Task'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, 'Dashboard refresh');
    await tester.tap(find.text('Create'));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(_CountingDashboard.builds, greaterThan(before));
  });

  testWidgets('creating a task without a due date sends no date', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final api = _FakeTaskApi(items: [_task()]);
    await tester.pumpWidget(
      _wrap(api, home: const TasksScreen()),
    );
    await tester.pumpAndSettle();

    await tester.tap(find.text('New Task'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField).first, 'No deadline');
    await tester.tap(find.text('Create'));
    await tester.pumpAndSettle();

    expect(api.createCalls, 1);
    expect(api.lastDueDate, isNull);
  });

  testWidgets('the board card and detail view show the due date', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1280, 900);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);

    final task = _task(dueDate: DateTime.utc(2026, 6, 15, 12));
    final api = _FakeTaskApi(items: [task]);

    await tester.pumpWidget(
      _wrap(api, home: const TasksScreen()),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('task_due_date_t1')), findsOneWidget);
    expect(find.text('Due ${formatDueDate(task.dueDate)}'), findsOneWidget);

    await tester.pumpWidget(
      _wrap(api, home: const TaskDetailScreen(taskId: 't1')),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('task_due_date_chip')), findsOneWidget);
    expect(find.text('Due: ${formatDueDate(task.dueDate)}'), findsOneWidget);
  });
}
