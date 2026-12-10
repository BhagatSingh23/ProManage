import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/github/data/github_models.dart';

abstract class GithubApi {
  Future<List<GithubConnection>> listConnections();
  Future<CreatedGithubConnection> createConnection({
    required String name,
    bool notifyUnassignedRepoEvents = false,
  });
  Future<GithubConnection> updateConnection(
    String connectionId, {
    String? name,
    String? status,
    bool? notifyUnassignedRepoEvents,
  });
  Future<void> deleteConnection(String connectionId);
  Future<String> rotateSecret(String connectionId);

  Future<List<GithubRepository>> listRepositories(String connectionId);
  Future<GithubRepository> addRepository(
    String connectionId, {
    required int githubRepoId,
    required String fullName,
  });
  Future<void> deleteRepository(String repositoryId);

  Future<List<GithubMapping>> listMappings(String repositoryId);
  Future<GithubMapping> upsertMapping(
    String repositoryId,
    String teamId, {
    required List<String> eventTypes,
    required List<String> branchPatterns,
    required List<String> labels,
  });
  Future<void> deleteMapping(String repositoryId, String teamId);

  Future<GithubFeedPage> feed({
    String? teamId,
    String? repositoryId,
    String? eventType,
    String? before,
    int limit = 50,
    String? scope,
  });
}

class DioGithubApi implements GithubApi {
  final Dio _dio;

  DioGithubApi(this._dio);

  @override
  Future<List<GithubConnection>> listConnections() async {
    try {
      final res = await _dio.get<List<dynamic>>('/api/v1/github/connections');
      return (res.data ?? const [])
          .map((e) => GithubConnection.fromJson(e as Map<String, dynamic>))
          .toList();
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<CreatedGithubConnection> createConnection({
    required String name,
    bool notifyUnassignedRepoEvents = false,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/github/connections',
        data: {
          'name': name.trim(),
          'notifyUnassignedRepoEvents': notifyUnassignedRepoEvents,
        },
      );
      return CreatedGithubConnection.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<GithubConnection> updateConnection(
    String connectionId, {
    String? name,
    String? status,
    bool? notifyUnassignedRepoEvents,
  }) async {
    try {
      final data = <String, dynamic>{};
      if (name != null) data['name'] = name.trim();
      if (status != null) data['status'] = status;
      if (notifyUnassignedRepoEvents != null) {
        data['notifyUnassignedRepoEvents'] = notifyUnassignedRepoEvents;
      }
      final res = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/github/connections/$connectionId',
        data: data,
      );
      return GithubConnection.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> deleteConnection(String connectionId) async {
    try {
      await _dio.delete<void>('/api/v1/github/connections/$connectionId');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<String> rotateSecret(String connectionId) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/github/connections/$connectionId/rotate-secret',
      );
      return res.data?['secret']?.toString() ?? '';
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<List<GithubRepository>> listRepositories(String connectionId) async {
    try {
      final res = await _dio.get<List<dynamic>>(
        '/api/v1/github/connections/$connectionId/repositories',
      );
      return (res.data ?? const [])
          .map((e) => GithubRepository.fromJson(e as Map<String, dynamic>))
          .toList();
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<GithubRepository> addRepository(
    String connectionId, {
    required int githubRepoId,
    required String fullName,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/github/connections/$connectionId/repositories',
        data: {'githubRepoId': githubRepoId, 'fullName': fullName.trim()},
      );
      return GithubRepository.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> deleteRepository(String repositoryId) async {
    try {
      await _dio.delete<void>('/api/v1/github/repositories/$repositoryId');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<List<GithubMapping>> listMappings(String repositoryId) async {
    try {
      final res = await _dio.get<List<dynamic>>(
        '/api/v1/github/repositories/$repositoryId/mappings',
      );
      return (res.data ?? const [])
          .map((e) => GithubMapping.fromJson(e as Map<String, dynamic>))
          .toList();
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<GithubMapping> upsertMapping(
    String repositoryId,
    String teamId, {
    required List<String> eventTypes,
    required List<String> branchPatterns,
    required List<String> labels,
  }) async {
    try {
      final res = await _dio.put<Map<String, dynamic>>(
        '/api/v1/github/repositories/$repositoryId/mappings/$teamId',
        data: {
          'eventTypes': eventTypes,
          'branchPatterns': branchPatterns,
          'labels': labels,
        },
      );
      return GithubMapping.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> deleteMapping(String repositoryId, String teamId) async {
    try {
      await _dio.delete<void>(
        '/api/v1/github/repositories/$repositoryId/mappings/$teamId',
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<GithubFeedPage> feed({
    String? teamId,
    String? repositoryId,
    String? eventType,
    String? before,
    int limit = 50,
    String? scope,
  }) async {
    try {
      final query = <String, dynamic>{'limit': limit};
      if (teamId != null) query['teamId'] = teamId;
      if (repositoryId != null) query['repositoryId'] = repositoryId;
      if (eventType != null) query['eventType'] = eventType;
      if (before != null) query['before'] = before;
      if (scope != null) query['scope'] = scope;
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/github/feed',
        queryParameters: query,
      );
      return GithubFeedPage.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final githubApiProvider = Provider<GithubApi>((ref) {
  return DioGithubApi(ref.watch(dioProvider));
});
