import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/data/auth_models.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/data/github_models.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

class FakeAuthController extends AuthController {
  final AuthState initial;

  FakeAuthController(this.initial);

  @override
  AuthState build() => initial;
}

const pmAuthState = AuthState(
  status: AuthStatus.authenticated,
  user: UserSummary(
    id: 'pm-1',
    email: 'pm@test.local',
    globalRole: 'PM',
    status: 'ACTIVE',
  ),
);

const employeeAuthState = AuthState(
  status: AuthStatus.authenticated,
  user: UserSummary(
    id: 'u1',
    email: 'employee@test.local',
    globalRole: 'EMPLOYEE',
    status: 'ACTIVE',
  ),
);

TeamSummary githubTeamSummary({
  String id = 'team-1',
  String name = 'Core',
  String status = 'ACTIVE',
}) {
  return TeamSummary(
    id: id,
    projectId: 'p1',
    name: name,
    slug: name.toLowerCase(),
    status: status,
    memberCount: 3,
    createdAt: DateTime.utc(2026, 12, 9),
  );
}

GithubConnection githubConnection({
  String id = 'conn-1',
  String name = 'ProManage',
  String status = 'ACTIVE',
  bool secretUnreadable = false,
}) {
  return GithubConnection(
    id: id,
    projectId: 'p1',
    name: name,
    status: status,
    notifyUnassignedRepoEvents: true,
    secretUnreadable: secretUnreadable,
    webhookPath: '/api/v1/github/webhooks/$id',
    secretCreatedAt: DateTime.utc(2026, 12, 9),
    createdAt: DateTime.utc(2026, 12, 9),
    updatedAt: DateTime.utc(2026, 12, 9),
  );
}

GithubRepository githubRepository({
  String id = 'repo-1',
  String connectionId = 'conn-1',
  String fullName = 'acme/backend',
}) {
  return GithubRepository(
    id: id,
    connectionId: connectionId,
    githubRepoId: 42,
    fullName: fullName,
    createdAt: DateTime.utc(2026, 12, 9),
    updatedAt: DateTime.utc(2026, 12, 9),
  );
}

GithubMapping githubMapping({
  String id = 'map-1',
  String repositoryId = 'repo-1',
  String teamId = 'team-1',
  String? teamName = 'Core',
}) {
  return GithubMapping(
    id: id,
    projectId: 'p1',
    repositoryId: repositoryId,
    teamId: teamId,
    teamName: teamName,
    eventTypes: const ['push'],
    branchPatterns: const ['main'],
    labels: const [],
  );
}

GithubFeedItem githubFeedItem({
  String eventId = 'ev-1',
  String eventName = 'push',
  String summary = 'Alice pushed 2 commits to main',
  String status = 'DELIVERED',
  String? teamName = 'Core',
  String? branch = 'main',
  bool forcePush = false,
}) {
  return GithubFeedItem(
    eventId: eventId,
    deliveryId: 'delivery-$eventId',
    repositoryId: 'repo-1',
    githubRepoId: 42,
    repoFullName: 'acme/backend',
    teamId: teamName == null ? null : 'team-1',
    teamName: teamName,
    eventName: eventName,
    actorLogin: 'alice',
    actorName: 'Alice',
    branch: branch,
    branchCreate: false,
    branchDelete: false,
    forcePush: forcePush,
    summary: summary,
    status: status,
    occurredAt: DateTime.utc(2026, 12, 9, 10),
  );
}

class FakeGithubApi implements GithubApi {
  List<GithubConnection> connections;
  List<GithubRepository> repositories;
  List<GithubMapping> mappings;
  List<GithubFeedItem> feedItems;
  ApiException? error;
  String createdSecret = 'secret-once-123';

  final List<Map<String, dynamic>> feedCalls = [];

  /// Team ids that this user cannot see. The server answers 404 for them.
  final Set<String> hiddenTeamIds = {};
  final List<Map<String, dynamic>> upsertCalls = [];
  int listConnectionsCalls = 0;

  FakeGithubApi({
    List<GithubConnection>? connections,
    List<GithubRepository>? repositories,
    List<GithubMapping>? mappings,
    List<GithubFeedItem>? feedItems,
    this.error,
  }) : connections = connections ?? [],
       repositories = repositories ?? [],
       mappings = mappings ?? [],
       feedItems = feedItems ?? [];

  @override
  Future<List<GithubConnection>> listConnections() async {
    listConnectionsCalls++;
    if (error != null) throw error!;
    return List.of(connections);
  }

  @override
  Future<CreatedGithubConnection> createConnection({
    required String name,
    bool notifyUnassignedRepoEvents = false,
  }) async {
    final connection = githubConnection(
      id: 'conn-${connections.length + 1}',
      name: name,
    );
    connections = [...connections, connection];
    return CreatedGithubConnection(connection: connection, secret: createdSecret);
  }

  @override
  Future<GithubConnection> updateConnection(
    String connectionId, {
    String? name,
    String? status,
    bool? notifyUnassignedRepoEvents,
  }) async {
    final updated = githubConnection(id: connectionId, status: status ?? 'ACTIVE');
    connections = [
      for (final c in connections) if (c.id == connectionId) updated else c,
    ];
    return updated;
  }

  @override
  Future<void> deleteConnection(String connectionId) async {
    connections = connections.where((c) => c.id != connectionId).toList();
  }

  @override
  Future<String> rotateSecret(String connectionId) async => 'rotated-secret';

  @override
  Future<List<GithubRepository>> listRepositories(String connectionId) async {
    if (error != null) throw error!;
    return repositories.where((r) => r.connectionId == connectionId).toList();
  }

  @override
  Future<GithubRepository> addRepository(
    String connectionId, {
    required int githubRepoId,
    required String fullName,
  }) async {
    final repository = GithubRepository(
      id: 'repo-${repositories.length + 1}',
      connectionId: connectionId,
      githubRepoId: githubRepoId,
      fullName: fullName,
      createdAt: DateTime.utc(2026, 12, 9),
      updatedAt: DateTime.utc(2026, 12, 9),
    );
    repositories = [...repositories, repository];
    return repository;
  }

  @override
  Future<void> deleteRepository(String repositoryId) async {
    repositories = repositories.where((r) => r.id != repositoryId).toList();
  }

  @override
  Future<List<GithubMapping>> listMappings(String repositoryId) async {
    return mappings.where((m) => m.repositoryId == repositoryId).toList();
  }

  @override
  Future<GithubMapping> upsertMapping(
    String repositoryId,
    String teamId, {
    required List<String> eventTypes,
    required List<String> branchPatterns,
    required List<String> labels,
  }) async {
    upsertCalls.add({
      'repositoryId': repositoryId,
      'teamId': teamId,
      'eventTypes': eventTypes,
      'branchPatterns': branchPatterns,
      'labels': labels,
    });
    return githubMapping(repositoryId: repositoryId, teamId: teamId);
  }

  @override
  Future<void> deleteMapping(String repositoryId, String teamId) async {}

  @override
  Future<GithubFeedPage> feed({
    String? teamId,
    String? repositoryId,
    String? eventType,
    String? before,
    int limit = 50,
    String? scope,
  }) async {
    feedCalls.add({
      'teamId': ?teamId,
      'eventType': ?eventType,
      'before': ?before,
      'scope': ?scope,
      'limit': limit,
    });
    if (error != null) throw error!;
    if (teamId != null && hiddenTeamIds.contains(teamId)) {
      throw const ApiException(
        statusCode: 404,
        title: 'Not Found',
        detail: 'Team not found.',
      );
    }
    final filtered = feedItems.where((item) {
      if (scope == 'unassigned' && !item.isUnassigned) return false;
      if (eventType != null && item.eventName != eventType) return false;
      if (teamId != null && item.teamId != teamId) return false;
      return true;
    }).toList();
    return GithubFeedPage(items: filtered, hasMore: false);
  }
}
