import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:promanage_app/core/storage/local_file_store.dart';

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

/// Persists only the opaque rotating refresh token.
abstract class RefreshTokenStorage {
  Future<String?> readRefreshToken();
  Future<void> writeRefreshToken(String token);
  Future<void> clearRefreshToken();
}

/// Keychain storage for release builds.
///
/// A keychain item belongs to one code signature. Each debug rebuild makes a
/// new signature, so macOS asks for the login keychain password again. That is
/// why debug builds use [FileRefreshTokenStorage] instead.
class SecureRefreshTokenStorage implements RefreshTokenStorage {
  static const _refreshTokenKey = 'promanage_refresh_token';
  static const _timeout = Duration(seconds: 5);

  final FlutterSecureStorage _storage;

  SecureRefreshTokenStorage([FlutterSecureStorage? storage])
    : _storage =
          storage ??
          const FlutterSecureStorage(
            mOptions: MacOsOptions(usesDataProtectionKeychain: false),
          );

  @override
  Future<String?> readRefreshToken() async {
    try {
      return await _storage
          .read(key: _refreshTokenKey)
          .timeout(_timeout, onTimeout: () => null);
    } catch (error) {
      debugPrint('Could not read the saved session: $error');
      return null;
    }
  }

  @override
  Future<void> writeRefreshToken(String token) async {
    try {
      await _storage
          .write(key: _refreshTokenKey, value: token)
          .timeout(_timeout, onTimeout: () {});
    } catch (error) {
      debugPrint('Could not save the session: $error');
    }
  }

  @override
  Future<void> clearRefreshToken() async {
    try {
      await _storage
          .delete(key: _refreshTokenKey)
          .timeout(_timeout, onTimeout: () {});
    } catch (error) {
      debugPrint('Could not clear the saved session: $error');
    }
  }
}

/// Plain file storage for debug builds, so no keychain prompt appears.
class FileRefreshTokenStorage implements RefreshTokenStorage {
  static const _refreshTokenKey = 'refresh_token';

  final LocalFileStore _store;

  FileRefreshTokenStorage([LocalFileStore? store])
    : _store = store ?? LocalFileStore();

  @override
  Future<String?> readRefreshToken() => _store.read(_refreshTokenKey);

  @override
  Future<void> writeRefreshToken(String token) =>
      _store.write(_refreshTokenKey, token);

  @override
  Future<void> clearRefreshToken() => _store.delete(_refreshTokenKey);
}

final accessTokenStoreProvider = Provider<InMemoryAccessTokenStore>((ref) {
  return InMemoryAccessTokenStore();
});

final refreshTokenStorageProvider = Provider<RefreshTokenStorage>((ref) {
  if (kDebugMode) {
    return FileRefreshTokenStorage();
  }
  return SecureRefreshTokenStorage();
});
