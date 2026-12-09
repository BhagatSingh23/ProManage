import 'package:dio/dio.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/config/app_config.dart';
import 'package:promanage_app/core/network/auth_interceptor.dart';
import 'package:promanage_app/core/storage/token_storage.dart';

class SessionCallbacks {
  VoidCallback onSessionExpired = () {};
}

final sessionCallbacksProvider = Provider<SessionCallbacks>((ref) {
  return SessionCallbacks();
});

Dio createApiDio({
  required String baseUrl,
  required InMemoryAccessTokenStore accessTokenStore,
  required RefreshTokenStorage refreshTokenStorage,
  required VoidCallback onSessionExpired,
  HttpClientAdapter? adapterOverride,
}) {
  final options = BaseOptions(
    baseUrl: baseUrl,
    connectTimeout: const Duration(seconds: 10),
    receiveTimeout: const Duration(seconds: 15),
    headers: const {'Content-Type': 'application/json'},
  );
  final dio = Dio(options);
  final refreshDio = Dio(options);

  if (adapterOverride != null) {
    dio.httpClientAdapter = adapterOverride;
    refreshDio.httpClientAdapter = adapterOverride;
  }

  dio.interceptors.add(
    AuthInterceptor(
      dio: dio,
      refreshDio: refreshDio,
      accessTokenStore: accessTokenStore,
      refreshTokenStorage: refreshTokenStorage,
      onSessionExpired: onSessionExpired,
    ),
  );
  return dio;
}

final dioProvider = Provider<Dio>((ref) {
  final config = ref.watch(appConfigProvider);
  final accessStore = ref.watch(accessTokenStoreProvider);
  final refreshStorage = ref.watch(refreshTokenStorageProvider);
  final callbacks = ref.watch(sessionCallbacksProvider);

  return createApiDio(
    baseUrl: config.apiBaseUrl,
    accessTokenStore: accessStore,
    refreshTokenStorage: refreshStorage,
    onSessionExpired: () => callbacks.onSessionExpired(),
  );
});
