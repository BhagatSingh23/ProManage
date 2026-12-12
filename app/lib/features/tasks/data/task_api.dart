import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/tasks/data/task_models.dart';

abstract class TaskApi {
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  });

  Future<TaskItem> getTask(String taskId);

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
  });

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
  });

  Future<void> deleteTask(String taskId);
}

class DioTaskApi implements TaskApi {
  final Dio _dio;

  DioTaskApi(this._dio);

  @override
  Future<TaskPage> listTasks({
    String? teamId,
    TaskStatus? status,
    TaskPriority? priority,
    int page = 0,
    int size = 50,
  }) async {
    try {
      final response = await _dio.get<Map<String, dynamic>>(
        '/api/v1/tasks',
        queryParameters: {
          'page': page,
          'size': size,
          'teamId': ?teamId,
          if (status != null) 'status': status.apiValue,
          if (priority != null) 'priority': priority.apiValue,
        },
      );
      return TaskPage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TaskItem> getTask(String taskId) async {
    try {
      final response = await _dio.get<Map<String, dynamic>>(
        '/api/v1/tasks/$taskId',
      );
      return TaskItem.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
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
    try {
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/teams/$teamId/tasks',
        data: {
          'title': title,
          'priority': priority.apiValue,
          'description': ?description,
          'assigneeEmployeeId': ?assigneeEmployeeId,
          'githubPrUrl': ?githubPrUrl,
          'githubIssueUrl': ?githubIssueUrl,
          'githubIssueNumber': ?githubIssueNumber,
          'githubRepoId': ?githubRepoId,
          if (dueDate != null) 'dueDate': dueDateToApiInstant(dueDate).toIso8601String(),
        },
      );
      return TaskItem.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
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
    try {
      final response = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/tasks/$taskId',
        data: {
          'title': ?title,
          'description': ?description,
          if (status != null) 'status': status.apiValue,
          if (priority != null) 'priority': priority.apiValue,
          'assigneeEmployeeId': ?assigneeEmployeeId,
          if (clearAssignee) 'clearAssignee': true,
          'githubPrUrl': ?githubPrUrl,
          if (clearGithubPrUrl) 'clearGithubPrUrl': true,
          'githubIssueUrl': ?githubIssueUrl,
          if (clearGithubIssueUrl) 'clearGithubIssueUrl': true,
          if (dueDate != null) 'dueDate': dueDateToApiInstant(dueDate).toIso8601String(),
          if (clearDueDate) 'clearDueDate': true,
          'expectedVersion': ?expectedVersion,
        },
      );
      return TaskItem.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> deleteTask(String taskId) async {
    try {
      await _dio.delete<void>('/api/v1/tasks/$taskId');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final taskApiProvider = Provider<TaskApi>((ref) {
  return DioTaskApi(ref.watch(dioProvider));
});
