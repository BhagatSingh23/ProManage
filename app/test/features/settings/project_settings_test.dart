import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/projects/data/project_api.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';
import 'package:promanage_app/features/settings/presentation/settings_screen.dart';

class _FakeAuth extends AuthController {
  final AuthState initial;
  _FakeAuth(this.initial);

  @override
  AuthState build() => initial;
}

ProjectSummary _project({String name = 'Core Platform', String? description = 'Ship it'}) {
  return ProjectSummary(
    id: 'p1',
    name: name,
    slug: 'core-platform',
    description: description,
    pm: const ProjectPmSummary(
      userId: 'u-pm',
      email: 'pm@promanage.local',
      fullName: 'Lead PM',
    ),
    createdAt: DateTime.utc(2026, 12, 9),
  );
}

class _FakeProjectApi implements ProjectApi {
  ProjectSummary? current = _project();
  ApiException? updateError;
  int updateCalls = 0;
  String? updatedName;
  String? updatedDescription;
  bool clearedDescription = false;

  @override
  Future<ProjectSummary?> getCurrentProject() async => current;

  @override
  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) => throw UnimplementedError();

  @override
  Future<ProjectSummary> transferPm(String targetEmployeeId) =>
      throw UnimplementedError();

  @override
  Future<ProjectSummary> updateCurrentProject({
    String? name,
    String? description,
    bool clearDescription = false,
  }) async {
    updateCalls++;
    updatedName = name;
    updatedDescription = description;
    clearedDescription = clearDescription;
    if (updateError != null) throw updateError!;
    final updated = _project(
      name: name ?? current!.name,
      description: clearDescription ? null : (description ?? current!.description),
    );
    current = updated;
    return updated;
  }
}

Widget _wrap(_FakeProjectApi api, {bool isPm = true}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      authControllerProvider.overrideWith(
        () => _FakeAuth(
          AuthState(
            status: AuthStatus.authenticated,
            user: UserSummary(
              id: isPm ? 'u-pm' : 'u-eng',
              email: isPm ? 'pm@promanage.local' : 'eng@promanage.local',
              fullName: isPm ? 'Lead PM' : 'Engineer',
              globalRole: isPm ? 'PM' : 'EMPLOYEE',
              status: 'ACTIVE',
            ),
          ),
        ),
      ),
      projectApiProvider.overrideWithValue(api),
    ],
    child: const MaterialApp(home: SettingsScreen(initialTab: 1)),
  );
}

void main() {
  testWidgets('project settings prefill the stored values', (tester) async {
    await tester.pumpWidget(_wrap(_FakeProjectApi()));
    await tester.pumpAndSettle();

    // Once for the tab label, once for the card heading.
    expect(find.text('Project Settings'), findsNWidgets(2));
    expect(find.text('Slug: core-platform (cannot be changed)'), findsOneWidget);
    final nameField = tester.widget<TextFormField>(
      find.byKey(const Key('project_settings_name_field')),
    );
    expect(nameField.controller!.text, 'Core Platform');
  });

  testWidgets('PM saves a new name and description', (tester) async {
    final api = _FakeProjectApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('project_settings_name_field')),
      'Core Platform v2',
    );
    await tester.enterText(
      find.byKey(const Key('project_settings_description_field')),
      'New description',
    );
    await tester.tap(find.byKey(const Key('project_settings_save_button')));
    await tester.pumpAndSettle();

    expect(api.updateCalls, 1);
    expect(api.updatedName, 'Core Platform v2');
    expect(api.updatedDescription, 'New description');
    expect(api.clearedDescription, isFalse);
    expect(find.byKey(const Key('project_settings_success')), findsOneWidget);
    expect(find.text('Project settings saved.'), findsOneWidget);
  });

  testWidgets('an empty description clears it', (tester) async {
    final api = _FakeProjectApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('project_settings_description_field')),
      '',
    );
    await tester.tap(find.byKey(const Key('project_settings_save_button')));
    await tester.pumpAndSettle();

    expect(api.updateCalls, 1);
    expect(api.clearedDescription, isTrue);
  });

  testWidgets('empty name is rejected before any request', (tester) async {
    final api = _FakeProjectApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('project_settings_name_field')),
      '   ',
    );
    await tester.tap(find.byKey(const Key('project_settings_save_button')));
    await tester.pumpAndSettle();

    expect(find.text('Project name is required'), findsOneWidget);
    expect(api.updateCalls, 0);
  });

  testWidgets('a backend error is shown and no success banner appears', (
    tester,
  ) async {
    final api = _FakeProjectApi()
      ..updateError = const ApiException(
        statusCode: 403,
        title: 'Forbidden',
        detail: 'Only the Project Manager can change project settings.',
      );
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('project_settings_name_field')),
      'Hijack',
    );
    await tester.tap(find.byKey(const Key('project_settings_save_button')));
    await tester.pumpAndSettle();

    expect(
      find.text('Only the Project Manager can change project settings.'),
      findsOneWidget,
    );
    expect(find.byKey(const Key('project_settings_success')), findsNothing);
  });

  testWidgets('non-PM users do not get the Project Settings tab', (tester) async {
    final api = _FakeProjectApi();
    await tester.pumpWidget(_wrap(api, isPm: false));
    await tester.pumpAndSettle();

    expect(find.text('Project Settings'), findsNothing);
    expect(find.byKey(const Key('project_settings_name_field')), findsNothing);
  });
}
