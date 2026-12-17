import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/projects/presentation/project_controller.dart';

class ProjectsScreen extends ConsumerStatefulWidget {
  const ProjectsScreen({super.key});

  @override
  ConsumerState<ProjectsScreen> createState() => _ProjectsScreenState();
}

class _ProjectsScreenState extends ConsumerState<ProjectsScreen> {
  final _formKey = GlobalKey<FormState>();
  final _nameController = TextEditingController();
  final _slugController = TextEditingController();
  final _descriptionController = TextEditingController();
  bool _slugEditedManually = false;
  bool _isSubmitting = false;
  String? _submitError;

  @override
  void dispose() {
    _nameController.dispose();
    _slugController.dispose();
    _descriptionController.dispose();
    super.dispose();
  }

  void _onNameChanged(String value) {
    if (_slugEditedManually) return;
    final generated = value
        .toLowerCase()
        .replaceAll(RegExp(r'[^a-z0-9]+'), '-')
        .replaceAll(RegExp(r'^-+|-+$'), '');
    _slugController.text = generated;
  }

  Future<void> _submitCreateProject() async {
    if (!(_formKey.currentState?.validate() ?? false)) return;
    setState(() {
      _isSubmitting = true;
      _submitError = null;
    });
    try {
      await ref
          .read(currentProjectProvider.notifier)
          .createProject(
            name: _nameController.text.trim(),
            slug: _slugController.text.trim(),
            description: _descriptionController.text.trim(),
          );
    } on ApiException catch (e) {
      setState(() => _submitError = e.displayMessage);
    } catch (_) {
      setState(() => _submitError = 'Failed to create project.');
    } finally {
      if (mounted) {
        setState(() => _isSubmitting = false);
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final user = ref.watch(authControllerProvider).user;
    final projectAsync = ref.watch(currentProjectProvider);
    final theme = Theme.of(context);

    return Scaffold(
      appBar: AppBar(
        title: const Text('Projects'),
        actions: [
          IconButton(
            tooltip: 'Refresh',
            onPressed: () => ref.read(currentProjectProvider.notifier).reload(),
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: projectAsync.when(
        loading: () => const LoadingStateView(message: 'Loading project...'),
        error: (err, _) => ErrorStateView(
          message: err is ApiException ? err.displayMessage : err.toString(),
          onRetry: () => ref.read(currentProjectProvider.notifier).reload(),
        ),
        data: (project) {
          if (project != null) {
            return ListView(
              padding: EdgeInsets.all(
                MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
              ),
              children: [
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(project.name, style: theme.textTheme.headlineSmall),
                        const SizedBox(height: 8),
                        Chip(label: Text('Slug: ${project.slug}')),
                        const SizedBox(height: 12),
                        Text(
                          project.description?.isNotEmpty == true
                              ? project.description!
                              : 'No project description provided.',
                        ),
                        const Divider(height: 32),
                        Text(
                          'Project ID: ${project.id}',
                          style: theme.textTheme.bodySmall,
                        ),
                        if (project.pm != null)
                          Text(
                            'Project Manager: ${project.pm!.fullName ?? project.pm!.email} (${project.pm!.email})',
                            style: theme.textTheme.bodySmall,
                          ),
                      ],
                    ),
                  ),
                ),
              ],
            );
          }

          if (user?.isPm != true) {
            return const EmptyStateView(
              icon: Icons.lock_outline,
              title: 'No Active Project',
              subtitle:
                  'Only a Project Manager can initialize the deployment project.',
            );
          }

          return SingleChildScrollView(
            padding: EdgeInsets.all(
              MediaQuery.sizeOf(context).width < 600 ? 16 : 24,
            ),
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 520),
                child: Card(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Form(
                      key: _formKey,
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.stretch,
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(
                            'Create Deployment Project',
                            style: theme.textTheme.headlineSmall,
                          ),
                          const SizedBox(height: 8),
                          Text(
                            'You will be assigned as the Project Manager and added to the project directory.',
                            style: theme.textTheme.bodyMedium,
                          ),
                          const SizedBox(height: 16),
                          if (_submitError != null) ...[
                            Container(
                              padding: const EdgeInsets.all(12),
                              decoration: BoxDecoration(
                                color: theme.colorScheme.errorContainer,
                                borderRadius: BorderRadius.circular(8),
                              ),
                              child: Text(
                                _submitError!,
                                style: TextStyle(
                                  color: theme.colorScheme.onErrorContainer,
                                ),
                              ),
                            ),
                            const SizedBox(height: 12),
                          ],
                          TextFormField(
                            key: const Key('project_name_field'),
                            controller: _nameController,
                            onChanged: _onNameChanged,
                            decoration: const InputDecoration(
                              labelText: 'Project Name',
                              hintText: 'ProManage Core',
                            ),
                            validator: (v) => (v == null || v.trim().isEmpty)
                                ? 'Project name is required'
                                : null,
                          ),
                          const SizedBox(height: 12),
                          TextFormField(
                            key: const Key('project_slug_field'),
                            controller: _slugController,
                            onChanged: (_) => _slugEditedManually = true,
                            decoration: const InputDecoration(
                              labelText: 'Slug',
                              hintText: 'promanage-core',
                            ),
                            validator: (v) {
                              final s = v?.trim() ?? '';
                              if (s.length < 2 ||
                                  !RegExp(r'^[a-z0-9]+(?:-[a-z0-9]+)*$')
                                      .hasMatch(s)) {
                                return 'Lowercase letters, numbers, and hyphens only';
                              }
                              return null;
                            },
                          ),
                          const SizedBox(height: 12),
                          TextFormField(
                            key: const Key('project_description_field'),
                            controller: _descriptionController,
                            maxLines: 3,
                            decoration: const InputDecoration(
                              labelText: 'Description (optional)',
                            ),
                          ),
                          const SizedBox(height: 20),
                          FilledButton(
                            key: const Key('create_project_submit_button'),
                            onPressed: _isSubmitting
                                ? null
                                : _submitCreateProject,
                            child: _isSubmitting
                                ? const SizedBox(
                                    height: 20,
                                    width: 20,
                                    child: CircularProgressIndicator(
                                      strokeWidth: 2,
                                    ),
                                  )
                                : const Text('Create Project'),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
            ),
          );
        },
      ),
    );
  }
}
