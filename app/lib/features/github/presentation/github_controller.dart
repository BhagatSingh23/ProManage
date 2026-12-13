import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/data/github_models.dart';
import 'package:promanage_app/features/teams/data/team_api.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

class GithubFeedState {
  final List<GithubFeedItem> items;
  final bool isLoading;
  final bool isLoadingMore;
  final bool hasMore;
  final String? nextCursor;
  final String? errorMessage;
  final String? teamId;
  final String? eventType;
  final String scope; // all | unassigned

  const GithubFeedState({
    this.items = const [],
    this.isLoading = false,
    this.isLoadingMore = false,
    this.hasMore = false,
    this.nextCursor,
    this.errorMessage,
    this.teamId,
    this.eventType,
    this.scope = 'all',
  });

  GithubFeedState copyWith({
    List<GithubFeedItem>? items,
    bool? isLoading,
    bool? isLoadingMore,
    bool? hasMore,
    String? nextCursor,
    bool clearCursor = false,
    String? errorMessage,
    bool clearError = false,
    String? teamId,
    bool clearTeam = false,
    String? eventType,
    bool clearEventType = false,
    String? scope,
  }) {
    return GithubFeedState(
      items: items ?? this.items,
      isLoading: isLoading ?? this.isLoading,
      isLoadingMore: isLoadingMore ?? this.isLoadingMore,
      hasMore: hasMore ?? this.hasMore,
      nextCursor: clearCursor ? null : (nextCursor ?? this.nextCursor),
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
      teamId: clearTeam ? null : (teamId ?? this.teamId),
      eventType: clearEventType ? null : (eventType ?? this.eventType),
      scope: scope ?? this.scope,
    );
  }
}

class GithubFeedController extends Notifier<GithubFeedState> {
  @override
  GithubFeedState build() {
    // Start clean when another user signs in. A filter or an activity item that
    // belonged to the previous account must never stay on screen.
    ref.watch(authControllerProvider.select((s) => s.user?.id));

    // A member can only read the activity of their own teams. Drop a team
    // filter that the current user cannot see, instead of showing the server
    // error "Team not found." on the screen.
    ref.listen(githubTeamsProvider, (_, next) {
      final teams = next.asData?.value;
      final selected = state.teamId;
      if (teams == null || selected == null) return;
      if (teams.any((team) => team.id == selected)) return;
      state = state.copyWith(clearTeam: true);
      Future.microtask(loadFirstPage);
    });

    Future.microtask(loadFirstPage);
    return const GithubFeedState(isLoading: true);
  }

  GithubApi get _api => ref.read(githubApiProvider);

  Future<void> loadFirstPage() async {
    state = state.copyWith(isLoading: true, clearError: true, clearCursor: true);
    try {
      final page = await _api.feed(
        teamId: state.teamId,
        eventType: state.eventType,
        scope: state.scope == 'unassigned' ? 'unassigned' : null,
        limit: 30,
      );
      state = state.copyWith(
        items: page.items,
        hasMore: page.hasMore,
        nextCursor: page.nextCursor,
        isLoading: false,
      );
    } on ApiException catch (e) {
      if (e.statusCode == 404 && state.teamId != null) {
        // The selected team is not visible to this user any more. Show all of
        // their activity instead of a dead end.
        state = state.copyWith(clearTeam: true);
        return loadFirstPage();
      }
      state = state.copyWith(isLoading: false, errorMessage: e.displayMessage);
    } catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.toString());
    }
  }

  Future<void> loadMore() async {
    if (state.isLoadingMore || !state.hasMore || state.nextCursor == null) {
      return;
    }
    state = state.copyWith(isLoadingMore: true);
    try {
      final page = await _api.feed(
        teamId: state.teamId,
        eventType: state.eventType,
        scope: state.scope == 'unassigned' ? 'unassigned' : null,
        before: state.nextCursor,
        limit: 30,
      );
      state = state.copyWith(
        items: [...state.items, ...page.items],
        hasMore: page.hasMore,
        nextCursor: page.nextCursor,
        isLoadingMore: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoadingMore: false, errorMessage: e.displayMessage);
    }
  }

  Future<void> setTeam(String? teamId) async {
    state = teamId == null
        ? state.copyWith(clearTeam: true)
        : state.copyWith(teamId: teamId);
    await loadFirstPage();
  }

  Future<void> setEventType(String? eventType) async {
    state = eventType == null
        ? state.copyWith(clearEventType: true)
        : state.copyWith(eventType: eventType);
    await loadFirstPage();
  }

  Future<void> setScope(String scope) async {
    state = state.copyWith(scope: scope);
    await loadFirstPage();
  }
}

final githubFeedProvider =
    NotifierProvider<GithubFeedController, GithubFeedState>(
      GithubFeedController.new,
    );

class GithubConnectionsNotifier extends AsyncNotifier<List<GithubConnection>> {
  @override
  Future<List<GithubConnection>> build() {
    return ref.read(githubApiProvider).listConnections();
  }

  GithubApi get _api => ref.read(githubApiProvider);

  Future<void> reload() async {
    state = const AsyncLoading();
    state = await AsyncValue.guard(() => _api.listConnections());
  }

  Future<CreatedGithubConnection> create({
    required String name,
    bool notifyUnassignedRepoEvents = false,
  }) async {
    final created = await _api.createConnection(
      name: name,
      notifyUnassignedRepoEvents: notifyUnassignedRepoEvents,
    );
    await reload();
    return created;
  }

  Future<void> updateStatus(String connectionId, String status) async {
    await _api.updateConnection(connectionId, status: status);
    await reload();
  }

  Future<void> delete(String connectionId) async {
    await _api.deleteConnection(connectionId);
    await reload();
  }

  Future<String> rotateSecret(String connectionId) async {
    final secret = await _api.rotateSecret(connectionId);
    await reload();
    return secret;
  }
}

final githubConnectionsProvider =
    AsyncNotifierProvider<GithubConnectionsNotifier, List<GithubConnection>>(
      GithubConnectionsNotifier.new,
    );

final githubRepositoriesProvider =
    FutureProvider.family<List<GithubRepository>, String>((ref, connectionId) {
      return ref.read(githubApiProvider).listRepositories(connectionId);
    });

final githubMappingsProvider =
    FutureProvider.family<List<GithubMapping>, String>((ref, repositoryId) {
      return ref.read(githubApiProvider).listMappings(repositoryId);
    });

final githubTeamsProvider = FutureProvider<List<TeamSummary>>((ref) async {
  // Fetch again for each signed-in user: a project manager sees every team,
  // a member sees only their own teams.
  ref.watch(authControllerProvider.select((s) => s.user?.id));
  final api = ref.read(teamApiProvider);
  final all = <TeamSummary>[];
  var page = 0;
  while (true) {
    final res = await api.listTeams(
      includeArchived: true,
      page: page,
      size: 100,
    );
    all.addAll(res.items);
    if (page + 1 >= res.totalPages || res.items.isEmpty) {
      break;
    }
    page++;
  }
  return all;
});
