import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Holds the short-lived JWT access token strictly in memory (never persisted).
class InMemoryAccessTokenStore {
  String? _accessToken;

  String? get accessToken => _accessToken;

  void setAccessToken(String? token) {
    _accessToken = token;
  }

  void clear() {
    _accessToken = null;
  }
}

/// Persists only the opaque rotating refresh token in platform secure storage.
abstract class RefreshTokenStorage {
  Future<String?> readRefreshToken();
  Future<void> writeRefreshToken(String token);
  Future<void> clearRefreshToken();
}

class SecureRefreshTokenStorage implements RefreshTokenStorage {
  static const _refreshTokenKey = 'promanage_refresh_token';

  final FlutterSecureStorage _storage;

  SecureRefreshTokenStorage([FlutterSecureStorage? storage])
    : _storage =
          storage ??
          const FlutterSecureStorage(
            mOptions: MacOsOptions(usesDataProtectionKeychain: false),
          );

  @override
  Future<String?> readRefreshToken() {
    return _storage.read(key: _refreshTokenKey);
  }

  @override
  Future<void> writeRefreshToken(String token) {
    return _storage.write(key: _refreshTokenKey, value: token);
  }

  @override
  Future<void> clearRefreshToken() {
    return _storage.delete(key: _refreshTokenKey);
  }
}

final accessTokenStoreProvider = Provider<InMemoryAccessTokenStore>((ref) {
  return InMemoryAccessTokenStore();
});

final refreshTokenStorageProvider = Provider<RefreshTokenStorage>((ref) {
  return SecureRefreshTokenStorage();
});
