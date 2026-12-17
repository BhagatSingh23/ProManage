import 'package:flutter_test/flutter_test.dart';
import 'package:promanage_app/core/config/app_config.dart';

void main() {
  group('AppConfig.resolveBaseUrl', () {
    test('uses 127.0.0.1:8080 by default on every platform', () {
      expect(
        AppConfig.resolveBaseUrl(configuredUrl: ''),
        'http://127.0.0.1:8080',
      );
    });

    test('prefers explicit configured API_BASE_URL and trims trailing slash', () {
      expect(
        AppConfig.resolveBaseUrl(
          configuredUrl: 'https://api.promanage.internal:8443/',
        ),
        'https://api.promanage.internal:8443',
      );
    });
  });
}
