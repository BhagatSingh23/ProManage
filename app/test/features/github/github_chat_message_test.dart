import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';
import 'package:promanage_app/features/chat/presentation/github_message_bubble.dart';

ChatMessage _githubMessage({String? url}) {
  return ChatMessage(
    messageId: 'm1',
    roomId: 'r1',
    seq: 3,
    senderType: 'GITHUB',
    senderName: 'GitHub',
    body: 'Alice pushed 2 commits to main',
    github: ChatGithubMetadata(
      repoFullName: 'acme/backend',
      eventName: 'push',
      branch: 'main',
      actorLogin: 'alice',
      actorName: 'Alice',
      prNumber: 12,
      url: url,
    ),
    createdAt: DateTime.utc(2026, 12, 9),
  );
}

void main() {
  testWidgets('GITHUB bubble shows repo, event and body', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: GithubMessageBubble(
            message: _githubMessage(url: 'https://github.com/acme/backend/commit/abc'),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('acme/backend'), findsOneWidget);
    expect(find.text('push'), findsOneWidget);
    expect(find.byKey(const Key('github_message_body')), findsOneWidget);
    expect(find.text('Alice pushed 2 commits to main'), findsOneWidget);
    expect(find.text('Alice'), findsOneWidget);
    expect(find.text('main'), findsOneWidget);
    expect(find.text('PR #12'), findsOneWidget);
    expect(find.byKey(const Key('github_message_open_link')), findsOneWidget);
  });

  testWidgets('GITHUB bubble hides the link action for a non-GitHub URL', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: GithubMessageBubble(
            message: _githubMessage(url: 'https://example.com/hook'),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('github_message_open_link')), findsNothing);
  });

  test('ChatMessage parses GITHUB metadata and exposes isGithub', () {
    final message = ChatMessage.fromJson({
      'messageId': 'm1',
      'roomId': 'r1',
      'seq': 7,
      'senderType': 'GITHUB',
      'senderName': 'GitHub',
      'body': 'Alice pushed 2 commits to main',
      'createdAt': '2026-12-09T10:00:00Z',
      'github': {
        'repoFullName': 'acme/backend',
        'eventName': 'push',
        'branch': 'main',
        'prNumber': 12,
        'url': 'https://github.com/acme/backend/commit/abc',
        'actorName': 'Alice',
      },
    });

    expect(message.isGithub, isTrue);
    expect(message.github!.repoFullName, 'acme/backend');
    expect(message.github!.prNumber, 12);
    expect(message.github!.hasSafeLink, isTrue);
  });

  test('ChatMessage without metadata is not GITHUB', () {
    final message = ChatMessage.fromJson({
      'messageId': 'm2',
      'roomId': 'r1',
      'seq': 8,
      'senderType': 'SYSTEM',
      'body': 'Room created',
      'createdAt': '2026-12-09T10:00:00Z',
    });
    expect(message.isGithub, isFalse);
    expect(message.github, isNull);
  });
}
