import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';

class DashboardScreen extends ConsumerWidget {
  const DashboardScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final authState = ref.watch(authControllerProvider);
    final projectAsync = ref.watch(currentProjectProvider);
    final user = authState.user;
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Dashboard'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () => ref.read(currentProjectProvider.notifier).reload(),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(24),
        children: [
          if (user != null)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Welcome, ${user.fullName?.isNotEmpty == true ? user.fullName : user.email}',
                      style: theme.textTheme.titleLarge,
                    ),
                    const SizedBox(height: 8),
                    Wrap(
                      spacing: 8,
                      runSpacing: 8,
                      children: [
                        Chip(label: Text('Role: ${user.globalRole}')),
                        Chip(label: Text('Status: ${user.status}')),
                        Chip(label: Text(user.email)),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          const SizedBox(height: 16),
          projectAsync.when(
            loading: () => const Padding(
              padding: EdgeInsets.symmetric(vertical: 32),
              child: LoadingStateView(message: 'Loading project...'),
            ),
            error: (err, _) => ErrorStateView(
              message: err is ApiException ? err.displayMessage : err.toString(),
              onRetry: () => ref.read(currentProjectProvider.notifier).reload(),
            ),
            data: (project) {
              if (project == null) {
                return EmptyStateView(
                  icon: Icons.folder_open_outlined,
                  title: 'No Project Created Yet',
                  subtitle: user?.isPm == true
                      ? 'Create your workspace project to start inviting engineers and organizing teams.'
                      : 'Your Project Manager has not initialized the project yet.',
                  action: user?.isPm == true
                      ? FilledButton.icon(
                          key: const Key('dashboard_create_project_button'),
                          onPressed: () => context.go('/projects'),
                          icon: const Icon(Icons.add),
                          label: const Text('Create Project'),
                        )
                      : null,
                );
              }

              return Card(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(
                            Icons.workspaces_outline,
                            color: theme.colorScheme.primary,
                          ),
                          const SizedBox(width: 8),
                          Text(
                            project.name,
                            style: theme.textTheme.titleLarge,
                          ),
                        ],
                      ),
                      const SizedBox(height: 8),
                      Text('Slug: ${project.slug}'),
                      if (project.description != null &&
                          project.description!.isNotEmpty) ...[
                        const SizedBox(height: 6),
                        Text(project.description!),
                      ],
                      if (project.pm != null) ...[
                        const SizedBox(height: 8),
                        Text(
                          'Project Manager: ${project.pm!.fullName ?? project.pm!.email} (${project.pm!.email})',
                          style: theme.textTheme.bodySmall,
                        ),
                      ],
                      const SizedBox(height: 12),
                      Wrap(
                        spacing: 8,
                        runSpacing: 8,
                        children: [
                          OutlinedButton(
                            onPressed: () => context.go('/projects'),
                            child: const Text('Open Project Overview'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/teams'),
                            child: const Text('Teams'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/hierarchy'),
                            child: const Text('Hierarchy'),
                          ),
                          OutlinedButton(
                            onPressed: () => context.go('/employees'),
                            child: const Text('Employees'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              );
            },
          ),
        ],
      ),
    );
  }
}
