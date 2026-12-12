import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_api.dart';
import 'package:promanage_app/features/dashboard/data/dashboard_models.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';

class DashboardIncludeArchivedNotifier extends Notifier<bool> {
  @override
  bool build() => false;

  void setValue(bool value) {
    state = value;
  }
}

final dashboardIncludeArchivedProvider =
    NotifierProvider<DashboardIncludeArchivedNotifier, bool>(
      DashboardIncludeArchivedNotifier.new,
    );

class DashboardSummaryNotifier extends AsyncNotifier<DashboardSummary?> {
  @override
  Future<DashboardSummary?> build() async {
    final auth = ref.watch(authControllerProvider);
    if (auth.status != AuthStatus.authenticated) {
      return null;
    }
    ref.watch(currentProjectProvider.select((v) => v.value?.id));
    final includeArchived = ref.watch(dashboardIncludeArchivedProvider);
    return ref
        .read(dashboardApiProvider)
        .getSummary(includeArchived: includeArchived);
  }

  Future<void> reload() async {
    final includeArchived = ref.read(dashboardIncludeArchivedProvider);
    state = const AsyncLoading();
    state = await AsyncValue.guard(
      () => ref
          .read(dashboardApiProvider)
          .getSummary(includeArchived: includeArchived),
    );
  }
}

final dashboardSummaryProvider =
    AsyncNotifierProvider<DashboardSummaryNotifier, DashboardSummary?>(
      DashboardSummaryNotifier.new,
    );
