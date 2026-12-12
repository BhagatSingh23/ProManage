import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/presentation/github_controller.dart';
import 'package:promanage_app/features/github/presentation/github_mapping_editor.dart';
import 'package:promanage_app/features/github/presentation/github_screen.dart';

import '../../support/github_fakes.dart';

Widget _wrap(FakeGithubApi api, {bool pm = true}) {
  return ProviderScope(
    overrides: [
      authControllerProvider.overrideWith(
        () => FakeAuthController(pm ? pmAuthState : employeeAuthState),
      ),
      githubApiProvider.overrideWithValue(api),
      githubTeamsProvider.overrideWithValue(const AsyncData([])),
    ],
    child: const MaterialApp(home: GithubScreen()),
  );
}

Widget _mappingEditorHost(FakeGithubApi api) {
  return ProviderScope(
    overrides: [
      authControllerProvider.overrideWith(() => FakeAuthController(pmAuthState)),
      githubApiProvider.overrideWithValue(api),
      githubTeamsProvider.overrideWithValue(
        AsyncData([githubTeamSummary()]),
      ),
    ],
    child: MaterialApp(
      home: Consumer(
        builder: (context, ref, _) => Scaffold(
          body: Center(
            child: ElevatedButton(
              onPressed: () => showGithubMappingEditor(
                context,
                ref,
                repositoryId: 'repo-1',
              ),
              child: const Text('open editor'),
            ),
          ),
        ),
      ),
    ),
  );
}

void main() {
  testWidgets('an employee does not see the Configuration tab', (tester) async {
    await tester.pumpWidget(_wrap(FakeGithubApi(), pm: false));
    await tester.pumpAndSettle();
    expect(find.text('Activity'), findsOneWidget);
    expect(find.text('Configuration'), findsNothing);
  });

  testWidgets('a PM sees the Configuration tab', (tester) async {
    await tester.pumpWidget(_wrap(FakeGithubApi(), pm: true));
    await tester.pumpAndSettle();
    expect(find.text('Configuration'), findsOneWidget);
  });

  testWidgets('PM creates a connection and sees the secret only once', (tester) async {
    final api = FakeGithubApi();
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Configuration'));
    await tester.pumpAndSettle();

    expect(find.text('No GitHub connections'), findsOneWidget);

    await tester.tap(find.byKey(const Key('github_connection_create')));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const Key('github_connection_name')),
      'ProManage GitHub',
    );
    await tester.tap(find.byKey(const Key('github_connection_create_submit')));
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('github_secret_value')), findsOneWidget);
    expect(find.text('secret-once-123'), findsOneWidget);

    await tester.tap(find.text('Done'));
    await tester.pumpAndSettle();

    expect(find.text('secret-once-123'), findsNothing);
    expect(api.connections.length, 1);
    expect(find.text('ProManage GitHub'), findsOneWidget);
  });

  testWidgets('a PM sees a warning when a connection secret cannot be read', (
    tester,
  ) async {
    final api = FakeGithubApi(
      connections: [
        githubConnection(name: 'Broken key', secretUnreadable: true),
      ],
    );
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Configuration'));
    await tester.pumpAndSettle();

    expect(
      find.byKey(const Key('github_secret_unreadable_banner')),
      findsOneWidget,
    );
    expect(find.textContaining('Broken key'), findsWidgets);
  });

  testWidgets('connection errors show as an error state', (tester) async {
    final api = FakeGithubApi(
      error: const ApiException(
        statusCode: 500,
        title: 'Server error',
        detail: 'GitHub service is down',
      ),
    );
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Configuration'));
    await tester.pumpAndSettle();

    expect(find.text('GitHub service is down'), findsOneWidget);
  });

  testWidgets('mapping editor rejects an invalid branch glob and saves valid input', (tester) async {
    final api = FakeGithubApi();
    await tester.pumpWidget(_mappingEditorHost(api));
    await tester.pumpAndSettle();
    await tester.tap(find.text('open editor'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    await tester.enterText(
      find.byKey(const Key('github_mapping_branches')),
      'main/',
    );
    await tester.tap(find.byKey(const Key('github_mapping_save')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));
    expect(
      find.text('Pattern "main/" has an empty segment.'),
      findsOneWidget,
    );
    expect(api.upsertCalls, isEmpty);

    await tester.tap(find.byKey(const Key('github_mapping_team')));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Core').last);
    await tester.pumpAndSettle();

    await tester.enterText(
      find.byKey(const Key('github_mapping_branches')),
      'main, release/*',
    );
    await tester.tap(find.byKey(const Key('github_mapping_event_push')));
    await tester.pump();
    await tester.tap(find.byKey(const Key('github_mapping_save')));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 100));

    expect(api.upsertCalls.length, 1);
    expect(api.upsertCalls.single['branchPatterns'], ['main', 'release/*']);
    expect(api.upsertCalls.single['eventTypes'], ['push']);
  });

  test('branch pattern and label validation reject bad input', () {
    expect(validateBranchPatterns('main'), isNull);
    expect(validateBranchPatterns('release/*, feature/**'), isNull);
    expect(validateBranchPatterns('bad pattern'), isNotNull);
    expect(validateBranchPatterns('main/'), isNotNull);
    expect(validateBranchPatterns('a//b'), isNotNull);
    expect(validateLabels('bug, urgent'), isNull);
    expect(validateLabels('a' * 101), isNotNull);
  });
}
