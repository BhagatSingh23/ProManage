import 'package:promanage_app/features/auth/data/auth_models.dart';

enum AuthStatus { initializing, unauthenticated, authenticated }

class AuthState {
  final AuthStatus status;
  final UserSummary? user;
  final bool isBusy;
  final String? errorMessage;

  const AuthState({
    required this.status,
    this.user,
    this.isBusy = false,
    this.errorMessage,
  });

  const AuthState.initializing() : this(status: AuthStatus.initializing);

  const AuthState.unauthenticated({String? errorMessage})
    : this(status: AuthStatus.unauthenticated, errorMessage: errorMessage);

  const AuthState.authenticated(UserSummary user)
    : this(status: AuthStatus.authenticated, user: user);

  AuthState copyWith({
    AuthStatus? status,
    UserSummary? user,
    bool? isBusy,
    String? errorMessage,
    bool clearError = false,
  }) {
    return AuthState(
      status: status ?? this.status,
      user: user ?? this.user,
      isBusy: isBusy ?? this.isBusy,
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
    );
  }
}
