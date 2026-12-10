import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/widgets/status_badges.dart';
import 'package:promanage_app/features/github/data/github_api.dart';
import 'package:promanage_app/features/github/data/github_models.dart';
import 'package:promanage_app/features/github/presentation/github_controller.dart';

final RegExp _branchPattern = RegExp(r'^[A-Za-z0-9._?*/-]+$');

/// Splits a comma or newline separated list and validates it against the API rules.
String? validateBranchPatterns(String raw) {
  final parts = raw
      .split(RegExp(r'[,\n]'))
      .map((e) => e.trim())
      .where((e) => e.isNotEmpty)
      .toList();
  if (parts.length > 20) return 'At most 20 branch patterns are allowed.';
  for (final part in parts) {
    if (part.length > 100) return 'Pattern "$part" is longer than 100 characters.';
    if (!_branchPattern.hasMatch(part)) {
      return 'Pattern "$part" has characters that are not allowed.';
    }
    if (part.startsWith('/') || part.endsWith('/') || part.contains('//')) {
      return 'Pattern "$part" has an empty segment.';
    }
  }
  return null;
}

String? validateLabels(String raw) {
  final parts = raw
      .split(RegExp(r'[,\n]'))
      .map((e) => e.trim())
      .where((e) => e.isNotEmpty)
      .toList();
  if (parts.length > 20) return 'At most 20 labels are allowed.';
  for (final part in parts) {
    if (part.length > 100) return 'Label "$part" is longer than 100 characters.';
    for (final code in part.codeUnits) {
      if (code < 0x20 || code == 0x7f) {
        return 'Labels cannot contain control characters.';
      }
    }
  }
  return null;
}

List<String> splitList(String raw) => raw
    .split(RegExp(r'[,\n]'))
    .map((e) => e.trim())
    .where((e) => e.isNotEmpty)
    .toList();

Future<void> showGithubMappingEditor(
  BuildContext context,
  WidgetRef ref, {
  required String repositoryId,
  GithubMapping? existing,
}) async {
  final formKey = GlobalKey<FormState>();
  final patternsCtrl = TextEditingController(
    text: existing?.branchPatterns.join(', ') ?? '',
  );
  final labelsCtrl = TextEditingController(text: existing?.labels.join(', ') ?? '');
  final eventTypes = {...?existing?.eventTypes};
  String? teamId = existing?.teamId;
  var submitting = false;
  String? error;

  await showDialog<void>(
    context: context,
    builder: (dialogContext) => StatefulBuilder(
      builder: (context, setDialogState) => AlertDialog(
        title: Text(existing == null ? 'Add team mapping' : 'Edit team mapping'),
        content: SizedBox(
          width: 520,
          child: Form(
            key: formKey,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  if (error != null) InlineErrorBanner(message: error!),
                  ref.watch(githubTeamsProvider).when(
                    loading: () => const LinearProgressIndicator(),
                    error: (err, _) => Text(
                      err is ApiException ? err.displayMessage : err.toString(),
                    ),
                    data: (teams) => DropdownButtonFormField<String>(
                      key: const Key('github_mapping_team'),
                      initialValue: teamId,
                      decoration: const InputDecoration(labelText: 'Team'),
                      items: [
                        for (final team in teams)
                          DropdownMenuItem(
                            value: team.id,
                            child: Text(
                              team.status == 'ARCHIVED'
                                  ? '${team.name} (archived)'
                                  : team.name,
                            ),
                          ),
                      ],
                      validator: (value) =>
                          value == null ? 'Select a team' : null,
                      onChanged: existing != null
                          ? null
                          : (value) => setDialogState(() => teamId = value),
                    ),
                  ),
                  const SizedBox(height: 12),
                  Text(
                    'Event types (none selected = all supported events)',
                    style: Theme.of(context).textTheme.labelLarge,
                  ),
                  Wrap(
                    spacing: 4,
                    children: [
                      for (final type in kGithubEventTypes)
                        FilterChip(
                          key: Key('github_mapping_event_$type'),
                          label: Text(githubEventLabel(type)),
                          selected: eventTypes.contains(type),
                          onSelected: (selected) => setDialogState(() {
                            if (selected) {
                              eventTypes.add(type);
                            } else {
                              eventTypes.remove(type);
                            }
                          }),
                        ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  TextFormField(
                    key: const Key('github_mapping_branches'),
                    controller: patternsCtrl,
                    decoration: const InputDecoration(
                      labelText: 'Branch patterns',
                      hintText: 'main, release/*, feature/**',
                      helperText:
                          'Globs only: * inside a segment, ** across segments, ? one character.',
                    ),
                    validator: (value) =>
                        validateBranchPatterns(value ?? ''),
                  ),
                  const SizedBox(height: 10),
                  TextFormField(
                    key: const Key('github_mapping_labels'),
                    controller: labelsCtrl,
                    decoration: const InputDecoration(
                      labelText: 'Labels (pull requests only)',
                      hintText: 'bug, urgent',
                    ),
                    validator: (value) => validateLabels(value ?? ''),
                  ),
                ],
              ),
            ),
          ),
        ),
        actions: [
          if (existing != null)
            TextButton(
              key: const Key('github_mapping_delete'),
              onPressed: submitting
                  ? null
                  : () async {
                      setDialogState(() {
                        submitting = true;
                        error = null;
                      });
                      try {
                        await ref
                            .read(githubApiProvider)
                            .deleteMapping(repositoryId, existing.teamId);
                        ref.invalidate(githubMappingsProvider(repositoryId));
                        if (dialogContext.mounted) {
                          Navigator.of(dialogContext).pop();
                        }
                      } on ApiException catch (e) {
                        setDialogState(() {
                          submitting = false;
                          error = e.displayMessage;
                        });
                      }
                    },
              child: const Text('Delete'),
            ),
          TextButton(
            onPressed: submitting
                ? null
                : () => Navigator.of(dialogContext).pop(),
            child: const Text('Cancel'),
          ),
          FilledButton(
            key: const Key('github_mapping_save'),
            onPressed: submitting
                ? null
                : () async {
                    if (!(formKey.currentState?.validate() ?? false)) return;
                    if (teamId == null) return;
                    setDialogState(() {
                      submitting = true;
                      error = null;
                    });
                    try {
                      await ref
                          .read(githubApiProvider)
                          .upsertMapping(
                            repositoryId,
                            teamId!,
                            eventTypes: eventTypes.toList(),
                            branchPatterns: splitList(patternsCtrl.text),
                            labels: splitList(labelsCtrl.text),
                          );
                      ref.invalidate(githubMappingsProvider(repositoryId));
                      if (dialogContext.mounted) {
                        Navigator.of(dialogContext).pop();
                      }
                    } on ApiException catch (e) {
                      setDialogState(() {
                        submitting = false;
                        error = e.displayMessage;
                      });
                    }
                  },
            child: const Text('Save'),
          ),
        ],
      ),
    ),
  );
}
