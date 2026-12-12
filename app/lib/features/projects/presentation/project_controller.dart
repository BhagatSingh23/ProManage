import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/projects/data/project_api.dart';
import 'package:promanage_app/features/projects/data/project_models.dart';

class CurrentProjectNotifier extends AsyncNotifier<ProjectSummary?> {
  @override
  Future<ProjectSummary?> build() async {
    final auth = ref.watch(authControllerProvider);
    if (auth.status != AuthStatus.authenticated) {
      return null;
    }
    return ref.read(projectApiProvider).getCurrentProject();
  }

  Future<void> reload() async {
    state = const AsyncLoading();
    state = await AsyncValue.guard(
      () => ref.read(projectApiProvider).getCurrentProject(),
    );
  }

  Future<ProjectSummary> createProject({
    required String name,
    required String slug,
    String? description,
  }) async {
    final created = await ref
        .read(projectApiProvider)
        .createProject(name: name, slug: slug, description: description);
    state = AsyncData(created);
    await ref.read(authControllerProvider.notifier).refreshUser();
    return created;
  }

  Future<ProjectSummary> updateProject({
    String? name,
    String? description,
    bool clearDescription = false,
  }) async {
    final updated = await ref
        .read(projectApiProvider)
        .updateCurrentProject(
          name: name,
          description: description,
          clearDescription: clearDescription,
        );
    state = AsyncData(updated);
    return updated;
  }

  Future<ProjectSummary> transferPm(String targetEmployeeId) async {
    final updated = await ref
        .read(projectApiProvider)
        .transferPm(targetEmployeeId);
    state = AsyncData(updated);
    await ref.read(authControllerProvider.notifier).refreshUser();
    return updated;
  }
}

final currentProjectProvider =
    AsyncNotifierProvider<CurrentProjectNotifier, ProjectSummary?>(
      CurrentProjectNotifier.new,
    );
