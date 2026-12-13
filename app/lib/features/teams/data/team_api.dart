import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/employees/data/employee_models.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

abstract class TeamApi {
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
    int page = 0,
    int size = 50,
  });

  Future<TeamDetail> getTeam(String teamId);

  Future<TeamDetail> createTeam({
    required String name,
    required String slug,
    String? description,
    String? leadEmployeeId,
  });

  Future<TeamDetail> updateTeam(
    String teamId, {
    String? name,
    String? description,
  });

  Future<TeamDetail> archiveTeam(String teamId);

  Future<void> deleteTeam(String teamId);

  Future<TeamMember> addMember(
    String teamId, {
    required String employeeId,
    required String role,
  });

  Future<TeamMember> updateMemberRole(
    String teamId,
    String employeeId, {
    required String role,
  });

  Future<void> removeMember(
    String teamId,
    String employeeId, {
    String? replacementEmployeeId,
  });

  Future<TeamDetail> assignLead(
    String teamId, {
    required String employeeId,
    PreviousLeadRole previousLeadRole = PreviousLeadRole.senior,
  });

  Future<TeamDetail> transferMember({
    required String fromTeamId,
    required String toTeamId,
    required String employeeId,
    String toRole = 'ENGINEER',
    String? replacementLeadEmployeeId,
  });

  Future<ProjectHierarchy> getHierarchy();
}

class DioTeamApi implements TeamApi {
  final Dio _dio;

  DioTeamApi(this._dio);

  @override
  Future<PageResult<TeamSummary>> listTeams({
    bool includeArchived = false,
    int page = 0,
    int size = 50,
  }) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/teams',
        queryParameters: {
          'includeArchived': includeArchived,
          'page': page,
          'size': size,
        },
      );
      return PageResult.fromJson(res.data!, TeamSummary.fromJson);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> getTeam(String teamId) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>('/api/v1/teams/$teamId');
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> createTeam({
    required String name,
    required String slug,
    String? description,
    String? leadEmployeeId,
  }) async {
    try {
      final data = <String, dynamic>{
        'name': name.trim(),
        'slug': slug.trim(),
      };
      if (description != null && description.trim().isNotEmpty) {
        data['description'] = description.trim();
      }
      if (leadEmployeeId != null && leadEmployeeId.isNotEmpty) {
        data['leadEmployeeId'] = leadEmployeeId;
      }
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/teams',
        data: data,
      );
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> updateTeam(
    String teamId, {
    String? name,
    String? description,
  }) async {
    try {
      final data = <String, dynamic>{};
      if (name != null && name.trim().isNotEmpty) data['name'] = name.trim();
      if (description != null) data['description'] = description.trim();
      final res = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/teams/$teamId',
        data: data,
      );
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> archiveTeam(String teamId) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/teams/$teamId/archive',
      );
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> deleteTeam(String teamId) async {
    try {
      await _dio.delete<void>('/api/v1/teams/$teamId');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamMember> addMember(
    String teamId, {
    required String employeeId,
    required String role,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/teams/$teamId/members',
        data: {'employeeId': employeeId, 'role': role},
      );
      return TeamMember.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamMember> updateMemberRole(
    String teamId,
    String employeeId, {
    required String role,
  }) async {
    try {
      final res = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/teams/$teamId/members/$employeeId',
        data: {'role': role},
      );
      return TeamMember.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> removeMember(
    String teamId,
    String employeeId, {
    String? replacementEmployeeId,
  }) async {
    try {
      final params = <String, dynamic>{};
      if (replacementEmployeeId != null && replacementEmployeeId.isNotEmpty) {
        params['replacementEmployeeId'] = replacementEmployeeId;
      }
      await _dio.delete<void>(
        '/api/v1/teams/$teamId/members/$employeeId',
        queryParameters: params,
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> assignLead(
    String teamId, {
    required String employeeId,
    PreviousLeadRole previousLeadRole = PreviousLeadRole.senior,
  }) async {
    try {
      final res = await _dio.put<Map<String, dynamic>>(
        '/api/v1/teams/$teamId/lead',
        data: {
          'employeeId': employeeId,
          'previousLeadRole': previousLeadRole.apiValue,
        },
      );
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<TeamDetail> transferMember({
    required String fromTeamId,
    required String toTeamId,
    required String employeeId,
    String toRole = 'ENGINEER',
    String? replacementLeadEmployeeId,
  }) async {
    try {
      final data = <String, dynamic>{
        'fromTeamId': fromTeamId,
        'toTeamId': toTeamId,
        'employeeId': employeeId,
        'toRole': toRole,
      };
      if (replacementLeadEmployeeId != null &&
          replacementLeadEmployeeId.isNotEmpty) {
        data['replacementLeadEmployeeId'] = replacementLeadEmployeeId;
      }
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/teams/transfer-member',
        data: data,
      );
      return TeamDetail.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<ProjectHierarchy> getHierarchy() async {
    try {
      final res = await _dio.get<Map<String, dynamic>>('/api/v1/hierarchy');
      return ProjectHierarchy.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final teamApiProvider = Provider<TeamApi>((ref) {
  return DioTeamApi(ref.watch(dioProvider));
});
