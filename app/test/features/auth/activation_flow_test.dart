import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_api.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/presentation/activation_screen.dart';

const _activatedUser = UserSummary(
  id: 'u-new',
  email: 'new@promanage.local',
  fullName: 'New Hire',
  globalRole: 'EMPLOYEE',
  status: 'ACTIVE',
);

class _FakeAuthApi implements AuthApi {
  _FakeAuthApi({this.error, this.gate});

  final ApiException? error;
  final Completer<void>? gate;
  int activateCalls = 0;
  String? lastToken;
  String? lastFullName;

  @override
  Future<ActivationResponse> activate({
    required String token,
    required String password,
    String? fullName,
  }) async {
    activateCalls++;
    lastToken = token;
    lastFullName = fullName;
    if (gate != null) await gate!.future;
    if (error != null) throw error!;
    return const ActivationResponse(
      message: 'Account activated',
      user: _activatedUser,
    );
  }

  @override
  Future<String> confirmPasswordReset({
    required String token,
    required String newPassword,
  }) => throw UnimplementedError();

  @override
  Future<String> changePassword({
    required String currentPassword,
    required String newPassword,
  }) async => 'Password changed';

  @override
  Future<void> logoutAll() async {}

  @override
  Future<AuthTokensResponse> login({
    required String email,
    required String password,
  }) => throw UnimplementedError();

  @override
  Future<void> logout(String refreshToken) async {}

  @override
  Future<UserSummary> me() => throw UnimplementedError();

  @override
  Future<AuthTokensResponse> refresh(String refreshToken) =>
      throw UnimplementedError();

  @override
  Future<String> requestPasswordReset(String email) =>
      throw UnimplementedError();
}

Widget _wrap(_FakeAuthApi api) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [authApiProvider.overrideWithValue(api)],
    child: const MaterialApp(home: ActivationScreen()),
  );
}

void main() {
  testWidgets('activation form validates required fields', (tester) async {
    final api = _FakeAuthApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('activate_submit_button')));
    await tester.pumpAndSettle();

    expect(find.text('Required'), findsOneWidget);
    expect(find.text('Password must be at least 8 characters'), findsOneWidget);
    expect(api.activateCalls, 0);
  });

  testWidgets('activation submits the token and shows the success panel', (
    tester,
  ) async {
    final api = _FakeAuthApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('activate_token_field')),
      ' token-123 ',
    );
    await tester.enterText(
      find.byKey(const Key('activate_name_field')),
      'New Hire',
    );
    await tester.enterText(
      find.byKey(const Key('activate_password_field')),
      'StrongPass123!',
    );
    await tester.tap(find.byKey(const Key('activate_submit_button')));
    await tester.pumpAndSettle();

    expect(api.activateCalls, 1);
    expect(api.lastToken, 'token-123');
    expect(api.lastFullName, 'New Hire');
    expect(
      find.text('Account activated (new@promanage.local)'),
      findsOneWidget,
    );
    expect(find.text('Proceed to Sign In'), findsOneWidget);
  });

  testWidgets('activation shows the backend error and stays on the form', (
    tester,
  ) async {
    final api = _FakeAuthApi(
      error: const ApiException(
        statusCode: 410,
        title: 'Token Expired',
        detail: 'This activation token has expired or was already used.',
      ),
    );
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('activate_token_field')),
      'used-token',
    );
    await tester.enterText(
      find.byKey(const Key('activate_password_field')),
      'StrongPass123!',
    );
    await tester.tap(find.byKey(const Key('activate_submit_button')));
    await tester.pumpAndSettle();

    expect(api.activateCalls, 1);
    expect(
      find.text('This activation token has expired or was already used.'),
      findsOneWidget,
    );
    expect(find.text('Proceed to Sign In'), findsNothing);
    expect(find.byKey(const Key('activate_submit_button')), findsOneWidget);
  });

  testWidgets('activation cannot be submitted twice while running', (
    tester,
  ) async {
    final gate = Completer<void>();
    final api = _FakeAuthApi(gate: gate);
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('activate_token_field')),
      'token-123',
    );
    await tester.enterText(
      find.byKey(const Key('activate_password_field')),
      'StrongPass123!',
    );
    await tester.tap(find.byKey(const Key('activate_submit_button')));
    await tester.pump();

    final button = tester.widget<FilledButton>(
      find.byKey(const Key('activate_submit_button')),
    );
    expect(button.onPressed, isNull);

    await tester.tap(
      find.byKey(const Key('activate_submit_button')),
      warnIfMissed: false,
    );
    await tester.pump();
    expect(api.activateCalls, 1);

    gate.complete();
    await tester.pumpAndSettle();
    expect(find.text('Proceed to Sign In'), findsOneWidget);
  });
}
