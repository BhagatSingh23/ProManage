import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/presentation/github_controller.dart';
import 'package:promanage_app/features/github/presentation/github_feed_view.dart';

import '../../support/github_fakes.dart';

Widget _wrap(FakeGithubApi api, {bool pm = true}) {
  return ProviderScope(
    key: UniqueKey(),
    overrides: [
      authControllerProvider.overrideWith(
        () => FakeAuthController(pm ? pmAuthState : employeeAuthState),
      ),
      githubApiProvider.overrideWithValue(api),
      githubTeamsProvider.overrideWithValue(const AsyncData([])),
    ],
    child: const MaterialApp(home: Scaffold(body: GithubFeedView())),
  );
}

void main() {
  testWidgets('feed shows items with team and event labels', (tester) async {
    final api = FakeGithubApi(feedItems: [githubFeedItem()]);
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    expect(find.text('acme/backend'), findsOneWidget);
    expect(find.text('Alice pushed 2 commits to main'), findsOneWidget);
    expect(find.text('Core'), findsOneWidget);
    expect(find.text('Push'), findsWidgets);
    expect(find.text('Delivered'), findsOneWidget);
  });

  testWidgets('PM can switch to the unassigned scope; employees cannot', (tester) async {
    final unassigned = githubFeedItem(
      eventId: 'ev-2',
      summary: 'Bob pushed 1 commit to dev',
      status: 'UNASSIGNED',
      teamName: null,
    );
    final api = FakeGithubApi(feedItems: [githubFeedItem(), unassigned]);

    await tester.pumpWidget(_wrap(api, pm: false));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('github_feed_scope_filter')), findsNothing);

    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('github_feed_scope_filter')), findsOneWidget);

    await tester.tap(
      find.descendant(
        of: find.byKey(const Key('github_feed_scope_filter')),
        matching: find.text('Unassigned'),
      ),
    );
    await tester.pumpAndSettle();
    expect(api.feedCalls.last['scope'], 'unassigned');
    expect(find.text('Bob pushed 1 commit to dev'), findsOneWidget);
    expect(find.text('Alice pushed 2 commits to main'), findsNothing);
  });

  testWidgets('employee feed loads without an unassigned scope filter', (tester) async {
    final api = FakeGithubApi(feedItems: [githubFeedItem()]);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          authControllerProvider.overrideWith(
            () => FakeAuthController(employeeAuthState),
          ),
          githubApiProvider.overrideWithValue(api),
          githubTeamsProvider.overrideWithValue(const AsyncData([])),
        ],
        child: const MaterialApp(home: Scaffold(body: GithubFeedView())),
      ),
    );
    await tester.pumpAndSettle();
    expect(api.feedCalls.length, 1);
    expect(api.feedCalls.first.containsKey('teamId'), isFalse);
    expect(api.feedCalls.first.containsKey('scope'), isFalse);
  });

  testWidgets('feed shows an error state and retries', (tester) async {
    final api = FakeGithubApi(
      error: const ApiException(
        statusCode: 500,
        title: 'Server error',
        detail: 'Feed unavailable',
      ),
    );
    await tester.pumpWidget(_wrap(api));
    await tester.pumpAndSettle();

    expect(find.text('Feed unavailable'), findsOneWidget);

    api.error = null;
    api.feedItems = [githubFeedItem()];
    await tester.tap(find.text('Retry'));
    await tester.pumpAndSettle();
    expect(find.text('acme/backend'), findsOneWidget);
  });

  testWidgets('feed shows an empty state', (tester) async {
    await tester.pumpWidget(_wrap(FakeGithubApi()));
    await tester.pumpAndSettle();
    expect(find.text('No GitHub activity yet'), findsOneWidget);
  });

  test('a team the user cannot see is dropped instead of an error', () async {
    final api = FakeGithubApi(feedItems: [githubFeedItem()]);
    api.hiddenTeamIds.add('team-hidden');
    final container = ProviderContainer(
      overrides: [
        authControllerProvider.overrideWith(
          () => FakeAuthController(employeeAuthState),
        ),
        githubApiProvider.overrideWithValue(api),
        githubTeamsProvider.overrideWithValue(
          AsyncData([githubTeamSummary()]),
        ),
      ],
    );
    addTearDown(container.dispose);
    container.listen(githubFeedProvider, (_, _) {});
    await Future<void>.delayed(Duration.zero);

    await container.read(githubFeedProvider.notifier).setTeam('team-hidden');

    final state = container.read(githubFeedProvider);
    expect(state.teamId, isNull);
    expect(state.errorMessage, isNull);
    expect(state.items, isNotEmpty);
    expect(api.feedCalls.last.containsKey('teamId'), isFalse);
  });
}
