import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_models.dart';

abstract class DashboardApi {
  Future<DashboardSummary?> getSummary({
    bool includeArchived = false,
    int activityLimit = 10,
  });
}

class DioDashboardApi implements DashboardApi {
  final Dio _dio;

  DioDashboardApi(this._dio);

  @override
  Future<DashboardSummary?> getSummary({
    bool includeArchived = false,
    int activityLimit = 10,
  }) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/dashboard/summary',
        queryParameters: {
          'includeArchived': includeArchived,
          'activityLimit': activityLimit,
        },
      );
      return DashboardSummary.fromJson(res.data!);
    } on DioException catch (err) {
      final apiErr = ApiException.fromDioException(err);
      if (apiErr.statusCode == 403) {
        return null;
      }
      throw apiErr;
    }
  }
}

final dashboardApiProvider = Provider<DashboardApi>((ref) {
  return DioDashboardApi(ref.watch(dioProvider));
});
