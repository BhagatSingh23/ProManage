import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';

abstract class EmployeeApi {
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  });

  Future<EmployeeDetail> getMyEmployee();

  Future<EmployeeDetail> getEmployee(String employeeId);

  Future<EmployeeSummary> createEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  });

  Future<void> inviteEmployee(String employeeId);

  Future<EmployeeSummary> createAndInviteEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  });

  Future<EmployeeSummary> updateEmployee(
    String employeeId, {
    String? fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  });

  Future<EmployeeSummary> markEmployeeLeft(String employeeId, {String? reason});

  Future<void> suspendUser(String userId, {String? reason});

  Future<void> reactivateUser(String userId);
}

class DioEmployeeApi implements EmployeeApi {
  final Dio _dio;

  DioEmployeeApi(this._dio);

  @override
  Future<PageResult<EmployeeSummary>> listEmployees({
    String? status,
    String? query,
    int page = 0,
    int size = 50,
  }) async {
    try {
      final params = <String, dynamic>{'page': page, 'size': size};
      if (status != null && status.isNotEmpty) {
        params['status'] = status;
      }
      if (query != null && query.trim().isNotEmpty) {
        params['q'] = query.trim();
      }
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/employees',
        queryParameters: params,
      );
      return PageResult.fromJson(res.data!, EmployeeSummary.fromJson);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeDetail> getMyEmployee() async {
    try {
      final res = await _dio.get<Map<String, dynamic>>('/api/v1/employees/me');
      return EmployeeDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeDetail> getEmployee(String employeeId) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/employees/$employeeId',
      );
      return EmployeeDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeSummary> createEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/employees',
        data: _employeeBody(
          email: email,
          fullName: fullName,
          jobTitle: jobTitle,
          department: department,
          githubUsername: githubUsername,
        ),
      );
      return EmployeeSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> inviteEmployee(String employeeId) async {
    try {
      await _dio.post<void>('/api/v1/employees/$employeeId/invite');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeSummary> createAndInviteEmployee({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/users/invite',
        data: _employeeBody(
          email: email,
          fullName: fullName,
          jobTitle: jobTitle,
          department: department,
          githubUsername: githubUsername,
        ),
      );
      final employeeId = res.data!['employeeId'].toString();
      final detail = await getEmployee(employeeId);
      return EmployeeSummary(
        id: detail.id,
        projectId: detail.projectId,
        userId: detail.userId,
        email: detail.email,
        fullName: detail.fullName,
        jobTitle: detail.jobTitle,
        department: detail.department,
        githubUsername: detail.githubUsername,
        status: detail.status,
        createdAt: detail.createdAt,
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeSummary> updateEmployee(
    String employeeId, {
    String? fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) async {
    try {
      final payload = <String, dynamic>{};
      if (fullName != null && fullName.trim().isNotEmpty) {
        payload['fullName'] = fullName.trim();
      }
      if (jobTitle != null) payload['jobTitle'] = jobTitle.trim();
      if (department != null) payload['department'] = department.trim();
      if (githubUsername != null) {
        payload['githubUsername'] = githubUsername.trim();
      }
      final res = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/employees/$employeeId',
        data: payload,
      );
      return EmployeeSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<EmployeeSummary> markEmployeeLeft(
    String employeeId, {
    String? reason,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/employees/$employeeId/leave',
        data: reason != null && reason.trim().isNotEmpty
            ? {'reason': reason.trim()}
            : const <String, dynamic>{},
      );
      return EmployeeSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> suspendUser(String userId, {String? reason}) async {
    try {
      await _dio.post<void>(
        '/api/v1/users/$userId/suspend',
        data: reason != null && reason.trim().isNotEmpty
            ? {'reason': reason.trim()}
            : const <String, dynamic>{},
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> reactivateUser(String userId) async {
    try {
      await _dio.post<void>('/api/v1/users/$userId/reactivate');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Map<String, dynamic> _employeeBody({
    required String email,
    required String fullName,
    String? jobTitle,
    String? department,
    String? githubUsername,
  }) {
    final map = <String, dynamic>{
      'email': email.trim(),
      'fullName': fullName.trim(),
    };
    if (jobTitle != null && jobTitle.trim().isNotEmpty) {
      map['jobTitle'] = jobTitle.trim();
    }
    if (department != null && department.trim().isNotEmpty) {
      map['department'] = department.trim();
    }
    if (githubUsername != null && githubUsername.trim().isNotEmpty) {
      map['githubUsername'] = githubUsername.trim();
    }
    return map;
  }
}

final employeeApiProvider = Provider<EmployeeApi>((ref) {
  return DioEmployeeApi(ref.watch(dioProvider));
});
