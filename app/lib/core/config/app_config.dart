import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

const String kEnvApiBaseUrl = String.fromEnvironment('API_BASE_URL');

class AppConfig {
  final String apiBaseUrl;

  const AppConfig({required this.apiBaseUrl});

  static String resolveBaseUrl({
    String? configuredUrl,
    bool? isAndroidOverride,
  }) {
    final raw = (configuredUrl ?? kEnvApiBaseUrl).trim();
    if (raw.isNotEmpty) {
      return raw.endsWith('/') ? raw.substring(0, raw.length - 1) : raw;
    }
    final isAndroid =
        isAndroidOverride ??
        (!kIsWeb && defaultTargetPlatform == TargetPlatform.android);
    return isAndroid ? 'http://10.0.2.2:8080' : 'http://127.0.0.1:8080';
  }
}

final appConfigProvider = Provider<AppConfig>((ref) {
  return AppConfig(apiBaseUrl: AppConfig.resolveBaseUrl());
});
