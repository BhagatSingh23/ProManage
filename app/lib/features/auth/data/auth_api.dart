import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';

abstract class AuthApi {
  Future<AuthTokensResponse> login({
    required String email,
    required String password,
  });

  Future<AuthTokensResponse> refresh(String refreshToken);

  Future<void> logout(String refreshToken);

  Future<ActivationResponse> activate({
    required String token,
    required String password,
    String? fullName,
  });

  Future<String> requestPasswordReset(String email);

  Future<String> confirmPasswordReset({
    required String token,
    required String newPassword,
  });

  Future<UserSummary> me();

  Future<String> changePassword({
    required String currentPassword,
    required String newPassword,
  });

  Future<void> logoutAll();
}

class DioAuthApi implements AuthApi {
  final Dio _dio;

  DioAuthApi(this._dio);

  @override
  Future<AuthTokensResponse> login({
    required String email,
    required String password,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/login',
        data: {'email': email.trim(), 'password': password},
      );
      return AuthTokensResponse.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/refresh',
        data: {'refreshToken': refreshToken},
      );
      return AuthTokensResponse.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> logout(String refreshToken) async {
    try {
      await _dio.post<void>(
        '/api/v1/auth/logout',
        data: {'refreshToken': refreshToken},
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<ActivationResponse> activate({
    required String token,
    required String password,
    String? fullName,
  }) async {
    try {
      final payload = <String, dynamic>{
        'token': token.trim(),
        'password': password,
      };
      if (fullName != null && fullName.trim().isNotEmpty) {
        payload['fullName'] = fullName.trim();
      }
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/activate',
        data: payload,
      );
      return ActivationResponse.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<String> requestPasswordReset(String email) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/password-reset/request',
        data: {'email': email.trim()},
      );
      return res.data?['message']?.toString() ??
          'Password reset instructions sent if the account is active.';
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<String> confirmPasswordReset({
    required String token,
    required String newPassword,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/password-reset/confirm',
        data: {'token': token.trim(), 'newPassword': newPassword},
      );
      return res.data?['message']?.toString() ??
          'Password has been reset successfully.';
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<UserSummary> me() async {
    try {
      final res = await _dio.get<Map<String, dynamic>>('/api/v1/auth/me');
      return UserSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<String> changePassword({
    required String currentPassword,
    required String newPassword,
  }) async {
    try {
      final res = await _dio.post<Map<String, dynamic>>(
        '/api/v1/auth/change-password',
        data: {
          'currentPassword': currentPassword,
          'newPassword': newPassword,
        },
      );
      return res.data?['message']?.toString() ??
          'Password changed. Please sign in again.';
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> logoutAll() async {
    try {
      await _dio.post<void>('/api/v1/auth/logout-all');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final authApiProvider = Provider<AuthApi>((ref) {
  return DioAuthApi(ref.watch(dioProvider));
});
