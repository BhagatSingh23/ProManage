import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:dio/dio.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/core/storage/token_storage.dart';

class _MemoryRefreshTokenStorage implements RefreshTokenStorage {
  String? value;
  int clearCalls = 0;

  _MemoryRefreshTokenStorage(this.value);

  @override
  Future<void> clearRefreshToken() async {
    clearCalls++;
    value = null;
  }

  @override
  Future<String?> readRefreshToken() async => value;

  @override
  Future<void> writeRefreshToken(String token) async {
    value = token;
  }
}

class _FakeAdapter implements HttpClientAdapter {
  int refreshCalls = 0;
  int protectedCalls = 0;
  bool failRefresh = false;

  @override
  void close({bool force = false}) {}

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? requestStream,
    Future<void>? cancelFuture,
  ) async {
    if (options.path == '/api/v1/auth/refresh') {
      refreshCalls++;
      await Future<void>.delayed(const Duration(milliseconds: 25));
      if (failRefresh) {
        return _jsonResponse(401, {
          'title': 'Unauthorized',
          'detail': 'Refresh token revoked',
        });
      }
      return _jsonResponse(200, {
        'accessToken': 'fresh-access-2',
        'refreshToken': 'refresh-2',
        'tokenType': 'Bearer',
        'expiresInSeconds': 900,
        'user': {
          'id': 'u1',
          'email': 'pm@promanage.local',
          'fullName': 'PM',
          'globalRole': 'PM',
          'status': 'ACTIVE',
        },
      });
    }

    protectedCalls++;
    final auth = options.headers['Authorization']?.toString();
    if (auth == 'Bearer fresh-access-2') {
      return _jsonResponse(200, {'ok': true, 'path': options.path});
    }

    return _jsonResponse(401, {
      'title': 'Unauthorized',
      'detail': 'Access token expired',
    });
  }

  ResponseBody _jsonResponse(int statusCode, Map<String, dynamic> body) {
    return ResponseBody.fromString(
      jsonEncode(body),
      statusCode,
      headers: {
        Headers.contentTypeHeader: [Headers.jsonContentType],
      },
    );
  }
}

void main() {
  test(
    'single-flight refresh fires exactly one refresh call across 3 parallel 401s',
    () async {
      final adapter = _FakeAdapter();
      final accessStore = InMemoryAccessTokenStore()
        ..setAccessToken('expired-access-1');
      final refreshStorage = _MemoryRefreshTokenStorage('refresh-1');
      var expiredCount = 0;

      final dio = createApiDio(
        baseUrl: 'http://127.0.0.1:8080',
        accessTokenStore: accessStore,
        refreshTokenStorage: refreshStorage,
        onSessionExpired: () => expiredCount++,
        adapterOverride: adapter,
      );

      final responses = await Future.wait([
        dio.get<Map<String, dynamic>>('/api/v1/auth/me'),
        dio.get<Map<String, dynamic>>('/api/v1/projects/current'),
        dio.get<Map<String, dynamic>>('/api/v1/auth/me'),
      ]);

      expect(responses.every((r) => r.statusCode == 200), isTrue);
      expect(adapter.refreshCalls, 1);
      expect(adapter.protectedCalls, 6); // 3 initial 401s + 3 retried 200s
      expect(accessStore.accessToken, 'fresh-access-2');
      expect(await refreshStorage.readRefreshToken(), 'refresh-2');
      expect(expiredCount, 0);
    },
  );

  test(
    'clears memory and secure storage and triggers expiration when refresh fails',
    () async {
      final adapter = _FakeAdapter()..failRefresh = true;
      final accessStore = InMemoryAccessTokenStore()
        ..setAccessToken('expired-access-1');
      final refreshStorage = _MemoryRefreshTokenStorage('refresh-1');
      var expiredCount = 0;

      final dio = createApiDio(
        baseUrl: 'http://127.0.0.1:8080',
        accessTokenStore: accessStore,
        refreshTokenStorage: refreshStorage,
        onSessionExpired: () => expiredCount++,
        adapterOverride: adapter,
      );

      await expectLater(
        () => dio.get<Map<String, dynamic>>('/api/v1/auth/me'),
        throwsA(isA<DioException>()),
      );

      expect(adapter.refreshCalls, 1);
      expect(accessStore.accessToken, isNull);
      expect(await refreshStorage.readRefreshToken(), isNull);
      expect(refreshStorage.clearCalls, 1);
      expect(expiredCount, 1);
    },
  );
}
