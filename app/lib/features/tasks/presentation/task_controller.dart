import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_controller.dart';
import 'package:promanage_app/features/tasks/data/task_api.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';

class TasksState {
  final List<TaskItem> tasks;
  final bool isLoading;
  final bool isLoadingMore;
  final int page;
  final int totalElements;
  final int totalPages;
  final String? errorMessage;
  final String? actionError;
  final String? selectedTeamId;
  final TaskStatus? statusFilter;
  final TaskPriority? priorityFilter;
  final bool isBoardView;

  const TasksState({
    this.tasks = const [],
    this.isLoading = false,
    this.isLoadingMore = false,
    this.page = 0,
    this.totalElements = 0,
    this.totalPages = 0,
    this.errorMessage,
    this.actionError,
    this.selectedTeamId,
    this.statusFilter,
    this.priorityFilter,
    this.isBoardView = true,
  });

  bool get hasMore => page + 1 < totalPages;

  TasksState copyWith({
    List<TaskItem>? tasks,
    bool? isLoading,
    bool? isLoadingMore,
    int? page,
    int? totalElements,
    int? totalPages,
    String? errorMessage,
    bool clearError = false,
    String? actionError,
    bool clearActionError = false,
    String? selectedTeamId,
    bool clearTeamFilter = false,
    TaskStatus? statusFilter,
    bool clearStatusFilter = false,
    TaskPriority? priorityFilter,
    bool clearPriorityFilter = false,
    bool? isBoardView,
  }) {
    return TasksState(
      tasks: tasks ?? this.tasks,
      isLoading: isLoading ?? this.isLoading,
      isLoadingMore: isLoadingMore ?? this.isLoadingMore,
      page: page ?? this.page,
      totalElements: totalElements ?? this.totalElements,
      totalPages: totalPages ?? this.totalPages,
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
      actionError: clearActionError ? null : (actionError ?? this.actionError),
      selectedTeamId:
          clearTeamFilter ? null : (selectedTeamId ?? this.selectedTeamId),
      statusFilter:
          clearStatusFilter ? null : (statusFilter ?? this.statusFilter),
      priorityFilter:
          clearPriorityFilter ? null : (priorityFilter ?? this.priorityFilter),
      isBoardView: isBoardView ?? this.isBoardView,
    );
  }
}

class TasksController extends Notifier<TasksState> {
  bool _initialized = false;

  @override
  TasksState build() {
    final auth = ref.watch(authControllerProvider);
    if (auth.status == AuthStatus.authenticated && !_initialized) {
      _initialized = true;
      Future.microtask(loadTasks);
      return const TasksState(isLoading: true);
    } else if (auth.status != AuthStatus.authenticated) {
      _initialized = false;
      return const TasksState();
    }
    return const TasksState();
  }

  TaskApi get _api => ref.read(taskApiProvider);

  void toggleView(bool board) {
    state = state.copyWith(isBoardView: board);
  }

  void setTeamFilter(String? teamId) {
    state = state.copyWith(
      selectedTeamId: teamId,
      clearTeamFilter: teamId == null,
    );
    loadTasks();
  }

  void setStatusFilter(TaskStatus? status) {
    state = state.copyWith(
      statusFilter: status,
      clearStatusFilter: status == null,
    );
    loadTasks();
  }

  void clearActionError() {
    state = state.copyWith(clearActionError: true);
  }

  Future<void> loadTasks() async {
    state = state.copyWith(isLoading: true, clearError: true);
    try {
      final page = await _api.listTasks(
        teamId: state.selectedTeamId,
        status: state.statusFilter,
        priority: state.priorityFilter,
        page: 0,
        size: 50,
      );
      state = state.copyWith(
        tasks: page.items,
        page: page.page,
        totalElements: page.totalElements,
        totalPages: page.totalPages,
        isLoading: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.detail);
    } catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.toString());
    }
  }

  Future<void> loadMoreTasks() async {
    if (state.isLoadingMore || !state.hasMore) {
      return;
    }
    state = state.copyWith(isLoadingMore: true, clearActionError: true);
    try {
      final next = await _api.listTasks(
        teamId: state.selectedTeamId,
        status: state.statusFilter,
        priority: state.priorityFilter,
        page: state.page + 1,
        size: 50,
      );
      state = state.copyWith(
        tasks: [...state.tasks, ...next.items],
        page: next.page,
        totalElements: next.totalElements,
        totalPages: next.totalPages,
        isLoadingMore: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoadingMore: false, actionError: e.detail);
    } catch (e) {
      state = state.copyWith(isLoadingMore: false, actionError: e.toString());
    }
  }

  Future<bool> createTask(
    String teamId, {
    required String title,
    String? description,
    TaskPriority priority = TaskPriority.medium,
    String? assigneeEmployeeId,
    String? githubPrUrl,
    String? githubIssueUrl,
    DateTime? dueDate,
  }) async {
    state = state.copyWith(clearActionError: true);
    try {
      final created = await _api.createTask(
        teamId,
        title: title,
        description: description,
        priority: priority,
        assigneeEmployeeId: assigneeEmployeeId,
        githubPrUrl: githubPrUrl,
        githubIssueUrl: githubIssueUrl,
        dueDate: dueDate,
      );
      state = state.copyWith(tasks: [created, ...state.tasks]);
      // Overdue and upcoming figures depend on due dates, so refresh them.
      ref.invalidate(dashboardSummaryProvider);
      return true;
    } on ApiException catch (e) {
      state = state.copyWith(actionError: e.detail);
      return false;
    }
  }

  Future<bool> updateTask(
    TaskItem task, {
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
  }) async {
    state = state.copyWith(clearActionError: true);
    try {
      final updated = await _api.updateTask(
        task.id,
        title: title,
        description: description,
        status: status,
        priority: priority,
        assigneeEmployeeId: assigneeEmployeeId,
        clearAssignee: clearAssignee,
        githubPrUrl: githubPrUrl,
        clearGithubPrUrl: clearGithubPrUrl,
        githubIssueUrl: githubIssueUrl,
        clearGithubIssueUrl: clearGithubIssueUrl,
        dueDate: dueDate,
        clearDueDate: clearDueDate,
        expectedVersion: task.version,
      );
      state = state.copyWith(
        tasks: [
          for (final t in state.tasks)
            if (t.id == updated.id) updated else t,
        ],
      );
      ref.invalidate(taskDetailProvider(task.id));
      ref.invalidate(dashboardSummaryProvider);
      return true;
    } on ApiException catch (e) {
      state = state.copyWith(actionError: e.detail);
      return false;
    }
  }

  Future<bool> updateTaskStatus(TaskItem task, TaskStatus nextStatus) async {
    state = state.copyWith(clearActionError: true);
    try {
      final updated = await _api.updateTask(
        task.id,
        status: nextStatus,
        expectedVersion: task.version,
      );
      state = state.copyWith(
        tasks: [
          for (final t in state.tasks)
            if (t.id == updated.id) updated else t,
        ],
      );
      // Completing a task removes it from the overdue and upcoming counts.
      ref.invalidate(dashboardSummaryProvider);
      return true;
    } on ApiException catch (e) {
      state = state.copyWith(actionError: e.detail);
      return false;
    }
  }

  Future<bool> deleteTask(String taskId) async {
    state = state.copyWith(clearActionError: true);
    try {
      await _api.deleteTask(taskId);
      state = state.copyWith(
        tasks: state.tasks.where((t) => t.id != taskId).toList(),
      );
      return true;
    } on ApiException catch (e) {
      state = state.copyWith(actionError: e.detail);
      return false;
    }
  }
}

final tasksControllerProvider = NotifierProvider<TasksController, TasksState>(
  TasksController.new,
);

final taskDetailProvider = FutureProvider.family<TaskItem, String>((
  ref,
  taskId,
) async {
  return ref.read(taskApiProvider).getTask(taskId);
});
