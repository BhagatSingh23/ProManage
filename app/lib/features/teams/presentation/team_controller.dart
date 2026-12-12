import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/paged_list_state.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/teams/data/team_api.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

class IncludeArchivedNotifier extends Notifier<bool> {
  @override
  bool build() => false;

  void setIncludeArchived(bool value) {
    state = value;
  }
}

final includeArchivedTeamsProvider =
    NotifierProvider<IncludeArchivedNotifier, bool>(
      IncludeArchivedNotifier.new,
    );

final teamsListProvider = FutureProvider<List<TeamSummary>>((ref) async {
  final auth = ref.watch(authControllerProvider);
  if (auth.status != AuthStatus.authenticated) {
    return const [];
  }
  final includeArchived = ref.watch(includeArchivedTeamsProvider);
  final api = ref.read(teamApiProvider);
  final all = <TeamSummary>[];
  var page = 0;
  while (true) {
    final res = await api.listTeams(
      includeArchived: includeArchived,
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

class TeamsPagedNotifier extends AsyncNotifier<PagedListState<TeamSummary>> {
  static const int pageSize = 50;

  @override
  Future<PagedListState<TeamSummary>> build() async {
    final auth = ref.watch(authControllerProvider);
    if (auth.status != AuthStatus.authenticated) {
      return const PagedListState();
    }
    final includeArchived = ref.watch(includeArchivedTeamsProvider);
    final res = await ref
        .read(teamApiProvider)
        .listTeams(includeArchived: includeArchived, page: 0, size: pageSize);
    return PagedListState<TeamSummary>(
      items: res.items,
      page: res.page,
      totalElements: res.totalElements,
      totalPages: res.totalPages,
    );
  }

  Future<void> loadMore() async {
    final current = state.value;
    if (current == null || current.isLoadingMore || !current.hasMore) {
      return;
    }
    state = AsyncData(
      current.copyWith(isLoadingMore: true, clearLoadMoreError: true),
    );
    try {
      final includeArchived = ref.read(includeArchivedTeamsProvider);
      final res = await ref
          .read(teamApiProvider)
          .listTeams(
            includeArchived: includeArchived,
            page: current.page + 1,
            size: pageSize,
          );
      state = AsyncData(
        current.copyWith(
          items: [...current.items, ...res.items],
          page: res.page,
          totalElements: res.totalElements,
          totalPages: res.totalPages,
          isLoadingMore: false,
        ),
      );
    } on ApiException catch (e) {
      state = AsyncData(
        current.copyWith(isLoadingMore: false, loadMoreError: e.displayMessage),
      );
    } catch (e) {
      state = AsyncData(
        current.copyWith(isLoadingMore: false, loadMoreError: e.toString()),
      );
    }
  }
}

final teamsPagedProvider =
    AsyncNotifierProvider<TeamsPagedNotifier, PagedListState<TeamSummary>>(
      TeamsPagedNotifier.new,
    );

final teamDetailProvider = FutureProvider.family<TeamDetail, String>((
  ref,
  teamId,
) async {
  return ref.read(teamApiProvider).getTeam(teamId);
});

final hierarchyProvider = FutureProvider<ProjectHierarchy?>((ref) async {
  final auth = ref.watch(authControllerProvider);
  if (auth.status != AuthStatus.authenticated) {
    return null;
  }
  return ref.read(teamApiProvider).getHierarchy();
});
