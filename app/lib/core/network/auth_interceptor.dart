import 'dart:async';

import 'package:dio/dio.dart';
import 'package:flutter/foundation.dart';
import 'package:promanage_app/core/storage/token_storage.dart';

class AuthInterceptor extends Interceptor {
  static const _retriedKey = '_retried';
  static const _publicAuthPaths = <String>[
    '/api/v1/auth/login',
    '/api/v1/auth/refresh',
    '/api/v1/auth/activate',
    '/api/v1/auth/password-reset/',
  ];

  final Dio _dio;
  final Dio _refreshDio;
  final InMemoryAccessTokenStore _accessTokenStore;
  final RefreshTokenStorage _refreshTokenStorage;
  final VoidCallback _onSessionExpired;

  Future<String?>? _inFlightRefresh;

  AuthInterceptor({
    required this._dio,
    required this._refreshDio,
    required this._accessTokenStore,
    required this._refreshTokenStorage,
    required this._onSessionExpired,
  });

  bool _isPublicAuthPath(String path) {
    return _publicAuthPaths.any(path.contains);
  }

  @override
  void onRequest(RequestOptions options, RequestInterceptorHandler handler) {
    if (!_isPublicAuthPath(options.path)) {
      final token = _accessTokenStore.accessToken;
      if (token != null && token.isNotEmpty) {
        options.headers['Authorization'] = 'Bearer $token';
      }
    }
    handler.next(options);
  }

  @override
  Future<void> onError(
    DioException err,
    ErrorInterceptorHandler handler,
  ) async {
    final status = err.response?.statusCode;
    final options = err.requestOptions;
    final alreadyRetried = options.extra[_retriedKey] == true;

    if (status != 401 || alreadyRetried || _isPublicAuthPath(options.path)) {
      handler.next(err);
      return;
    }

    final newAccessToken = await _singleFlightRefresh();
    if (newAccessToken == null || newAccessToken.isEmpty) {
      handler.next(err);
      return;
    }

    try {
      final retryOptions = options.copyWith(
        headers: {...options.headers, 'Authorization': 'Bearer $newAccessToken'},
        extra: {...options.extra, _retriedKey: true},
      );
      final response = await _dio.fetch<dynamic>(retryOptions);
      handler.resolve(response);
    } on DioException catch (retryErr) {
      handler.next(retryErr);
    }
  }

  Future<String?> _singleFlightRefresh() {
    final existing = _inFlightRefresh;
    if (existing != null) {
      return existing;
    }

    final future = _performRefresh().whenComplete(() {
      _inFlightRefresh = null;
    });
    _inFlightRefresh = future;
    return future;
  }

  Future<String?> _performRefresh() async {
    final refreshToken = await _refreshTokenStorage.readRefreshToken();
    if (refreshToken == null || refreshToken.isEmpty) {
      await _clearAndExpire();
      return null;
    }

    try {
      final response = await _refreshDio.post<Map<String, dynamic>>(
        '/api/v1/auth/refresh',
        data: {'refreshToken': refreshToken},
      );
      final data = response.data;
      final newAccess = data?['accessToken']?.toString();
      final newRefresh = data?['refreshToken']?.toString();
      if (newAccess == null ||
          newAccess.isEmpty ||
          newRefresh == null ||
          newRefresh.isEmpty) {
        await _clearAndExpire();
        return null;
      }

      _accessTokenStore.setAccessToken(newAccess);
      await _refreshTokenStorage.writeRefreshToken(newRefresh);
      return newAccess;
    } catch (_) {
      await _clearAndExpire();
      return null;
    }
  }

  Future<void> _clearAndExpire() async {
    _accessTokenStore.clear();
    await _refreshTokenStorage.clearRefreshToken();
    _onSessionExpired();
  }
}
