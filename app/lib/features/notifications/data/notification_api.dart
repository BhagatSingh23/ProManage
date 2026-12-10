import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';

abstract class NotificationApi {
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  });

  Future<AppNotification> markRead(String notificationId);

  Future<void> markAllRead();
}

class DioNotificationApi implements NotificationApi {
  final Dio _dio;

  DioNotificationApi(this._dio);

  @override
  Future<NotificationPage> listNotifications({
    bool unreadOnly = false,
    int page = 0,
    int size = 50,
  }) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/notifications',
        queryParameters: {'unreadOnly': unreadOnly, 'page': page, 'size': size},
      );
      return NotificationPage.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<AppNotification> markRead(String notificationId) async {
    try {
      final res = await _dio.put<Map<String, dynamic>>(
        '/api/v1/notifications/$notificationId/read',
      );
      return AppNotification.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> markAllRead() async {
    try {
      await _dio.put<void>('/api/v1/notifications/read-all');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final notificationApiProvider = Provider<NotificationApi>((ref) {
  return DioNotificationApi(ref.watch(dioProvider));
});
