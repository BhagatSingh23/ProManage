import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';

abstract class ProjectApi {
  Future<ProjectSummary?> getCurrentProject();

  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  });

  Future<ProjectSummary> transferPm(String targetEmployeeId);

  Future<ProjectSummary> updateCurrentProject({
    String? name,
    String? description,
    bool clearDescription = false,
  });
}

class DioProjectApi implements ProjectApi {
  final Dio _dio;

  DioProjectApi(this._dio);

  @override
  Future<ProjectSummary?> getCurrentProject() async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/projects/current',
      );
      return ProjectSummary.fromJson(res.data!);
    } on DioException catch (e) {
      if (e.response?.statusCode == 404) {
        return null;
      }
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) async {
    try {
      final payload = <String, dynamic>{
        'name': name.trim(),
        'slug': slug.trim(),
      };
      if (description != null && description.trim().isNotEmpty) {
        payload['description'] = description.trim();
      }
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/projects',
        data: payload,
      );
      return ProjectSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<ProjectSummary> updateCurrentProject({
    String? name,
    String? description,
    bool clearDescription = false,
  }) async {
    try {
      final payload = <String, dynamic>{};
      if (name != null) payload['name'] = name.trim();
      if (description != null) payload['description'] = description.trim();
      if (clearDescription) payload['clearDescription'] = true;
      final res = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/projects/current',
        data: payload,
      );
      return ProjectSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<ProjectSummary> transferPm(String targetEmployeeId) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/projects/current/transfer-pm',
        data: {'targetEmployeeId': targetEmployeeId},
      );
      return ProjectSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final projectApiProvider = Provider<ProjectApi>((ref) {
  return DioProjectApi(ref.watch(dioProvider));
});
