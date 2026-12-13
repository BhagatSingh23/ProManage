import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/core/storage/token_storage.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';

class AuthController extends Notifier<AuthState> {
  @override
  AuthState build() {
    ref.read(sessionCallbacksProvider).onSessionExpired = markSessionExpired;
    Future.microtask(restoreSession);
    return const AuthState.initializing();
  }

  bool _restoring = false;

  /// Sign-out revokes the tokens on the server. Requests that were already in
  /// flight can then answer 401 and ask to refresh. Do not turn those into a
  /// "session expired" message right after the user signed out on purpose.
  DateTime? _ignoreExpiryUntil;

  Future<void> restoreSession() async {
    if (_restoring) return;
    _restoring = true;

    final refreshStorage = ref.read(refreshTokenStorageProvider);
    final accessStore = ref.read(accessTokenStoreProvider);
    final authApi = ref.read(authApiProvider);

    try {
      final storedRefresh = await refreshStorage.readRefreshToken();
      if (storedRefresh == null || storedRefresh.isEmpty) {
        accessStore.clear();
        state = const AuthState.unauthenticated();
        return;
      }
      final tokens = await authApi.refresh(storedRefresh);
      accessStore.setAccessToken(tokens.accessToken);
      await refreshStorage.writeRefreshToken(tokens.refreshToken);
      state = AuthState.authenticated(tokens.user);
    } on ApiException catch (e) {
      accessStore.clear();
      // Keep the stored token when the server or the network is unavailable, so
      // the next launch can try again. Delete it only when it is rejected.
      if (e.statusCode != null && e.statusCode! >= 400 && e.statusCode! < 500) {
        await refreshStorage.clearRefreshToken();
      }
      state = const AuthState.unauthenticated();
    } catch (_) {
      accessStore.clear();
      state = const AuthState.unauthenticated();
    } finally {
      _restoring = false;
    }
  }

  Future<bool> login({required String email, required String password}) async {
    final accessStore = ref.read(accessTokenStoreProvider);
    final refreshStorage = ref.read(refreshTokenStorageProvider);
    final authApi = ref.read(authApiProvider);

    state = state.copyWith(isBusy: true, clearError: true);
    try {
      final res = await authApi.login(email: email, password: password);
      _ignoreExpiryUntil = null;
      accessStore.setAccessToken(res.accessToken);
      await refreshStorage.writeRefreshToken(res.refreshToken);
      state = AuthState.authenticated(res.user);
      return true;
    } on ApiException catch (e) {
      state = AuthState.unauthenticated(errorMessage: e.displayMessage);
      return false;
    } catch (_) {
      state = const AuthState.unauthenticated(
        errorMessage: 'Unable to sign in. Please try again.',
      );
      return false;
    }
  }

  Future<void> logout() async {
    final accessStore = ref.read(accessTokenStoreProvider);
    final refreshStorage = ref.read(refreshTokenStorageProvider);
    final authApi = ref.read(authApiProvider);

    _ignoreExpiryUntil = DateTime.now().add(const Duration(seconds: 20));
    try {
      final refreshToken = await refreshStorage.readRefreshToken();
      if (refreshToken != null && refreshToken.isNotEmpty) {
        await authApi.logout(refreshToken);
      }
    } catch (_) {
      // Best-effort server revocation
    } finally {
      accessStore.clear();
      await refreshStorage.clearRefreshToken();
      state = const AuthState.unauthenticated();
    }
  }

  Future<void> refreshUser() async {
    if (state.status != AuthStatus.authenticated) return;
    try {
      final me = await ref.read(authApiProvider).me();
      state = AuthState.authenticated(me);
    } catch (_) {
      // Interceptor handles 401 expiry if session is no longer valid
    }
  }

  void markSessionExpired() {
    // A 401 can arrive after a normal sign-out, or while the user is already
    // signed out. Do not show "session expired" in those cases.
    if (state.status != AuthStatus.authenticated) return;
    final ignoreUntil = _ignoreExpiryUntil;
    if (ignoreUntil != null && DateTime.now().isBefore(ignoreUntil)) return;
    ref.read(accessTokenStoreProvider).clear();
    state = const AuthState.unauthenticated(
      errorMessage: 'Your session has expired. Please sign in again.',
    );
  }
}

final authControllerProvider = NotifierProvider<AuthController, AuthState>(
  AuthController.new,
);

/// Listenable bridge so GoRouter refreshes redirects when authState changes.
class AuthRouterNotifier extends ChangeNotifier {
  AuthRouterNotifier(Ref ref) {
    ref.listen<AuthState>(authControllerProvider, (_, _) {
      notifyListeners();
    });
  }
}

final authRouterNotifierProvider = Provider<AuthRouterNotifier>((ref) {
  final notifier = AuthRouterNotifier(ref);
  ref.onDispose(notifier.dispose);
  return notifier;
});
