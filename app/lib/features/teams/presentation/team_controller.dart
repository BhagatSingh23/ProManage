import 'package:flutter_riverpod/flutter_riverpod.dart';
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
  final page = await ref
      .read(teamApiProvider)
      .listTeams(includeArchived: includeArchived, size: 100);
  return page.items;
});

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
