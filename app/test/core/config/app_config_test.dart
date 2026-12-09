import 'package:flutter_test/flutter_test.dart';
import 'package:promanage_app/core/config/app_config.dart';

void main() {
  group('AppConfig.resolveBaseUrl', () {
    test('uses 10.0.2.2:8080 by default on Android', () {
      expect(
        AppConfig.resolveBaseUrl(configuredUrl: '', isAndroidOverride: true),
        'http://10.0.2.2:8080',
      );
    });

    test('uses 127.0.0.1:8080 by default on desktop platforms', () {
      expect(
        AppConfig.resolveBaseUrl(configuredUrl: '', isAndroidOverride: false),
        'http://127.0.0.1:8080',
      );
    });

    test('prefers explicit configured API_BASE_URL and trims trailing slash', () {
      expect(
        AppConfig.resolveBaseUrl(
          configuredUrl: 'https://api.promanage.internal:8443/',
          isAndroidOverride: true,
        ),
        'https://api.promanage.internal:8443',
      );
    });
  });
}
