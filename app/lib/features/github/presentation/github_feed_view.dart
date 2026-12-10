import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/data/github_models.dart';
import 'package:promanage_app/features/github/presentation/github_controller.dart';
import 'package:promanage_app/features/teams/data/team_models.dart';

class GithubFeedView extends ConsumerWidget {
  const GithubFeedView({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final state = ref.watch(githubFeedProvider);
    final notifier = ref.read(githubFeedProvider.notifier);
    final isPm = ref.watch(authControllerProvider).user?.isPm ?? false;
    final teamsAsync = ref.watch(githubTeamsProvider);
    final theme = Theme.of(context);

    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
          child: Wrap(
            spacing: 12,
            runSpacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              DropdownButton<String?>(
                key: const Key('github_feed_team_filter'),
                value: state.teamId,
                hint: const Text('All teams'),
                items: [
                  const DropdownMenuItem<String?>(
                    value: null,
                    child: Text('All teams'),
                  ),
                  for (final team in teamsAsync.asData?.value ?? const <TeamSummary>[])
                    DropdownMenuItem<String?>(
                      value: team.id,
                      child: Text(team.name),
                    ),
                ],
                onChanged: (value) => notifier.setTeam(value),
              ),
              DropdownButton<String?>(
                key: const Key('github_feed_event_filter'),
                value: state.eventType,
                hint: const Text('All events'),
                items: [
                  const DropdownMenuItem<String?>(
                    value: null,
                    child: Text('All events'),
                  ),
                  for (final type in kGithubEventTypes)
                    DropdownMenuItem<String?>(
                      value: type,
                      child: Text(githubEventLabel(type)),
                    ),
                ],
                onChanged: (value) => notifier.setEventType(value),
              ),
              if (isPm)
                SegmentedButton<String>(
                  key: const Key('github_feed_scope_filter'),
                  showSelectedIcon: false,
                  segments: const [
                    ButtonSegment(value: 'all', label: Text('All events')),
                    ButtonSegment(
                      value: 'unassigned',
                      label: Text('Unassigned'),
                    ),
                  ],
                  selected: {state.scope},
                  onSelectionChanged: (selection) =>
                      notifier.setScope(selection.first),
                ),
            ],
          ),
        ),
        if (state.scope == 'unassigned')
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
            child: Align(
              alignment: Alignment.centerLeft,
              child: Text(
                'Events from repositories that are not mapped to a team. Only project managers see this view.',
                style: theme.textTheme.bodySmall,
              ),
            ),
          ),
        const Divider(height: 1),
        Expanded(
          child: switch ((state.isLoading, state.errorMessage, state.items.isEmpty)) {
            (true, _, true) => const LoadingStateView(
              message: 'Loading GitHub activity...',
            ),
            (false, final String err, true) => ErrorStateView(
              message: err,
              onRetry: notifier.loadFirstPage,
            ),
            (false, _, true) => EmptyStateView(
              icon: Icons.code_off,
              title: state.scope == 'unassigned'
                  ? 'No unassigned events'
                  : 'No GitHub activity yet',
              subtitle: state.scope == 'unassigned'
                  ? 'Events from repositories with no team mapping appear here.'
                  : 'Push, pull request and workflow events from mapped repositories appear here.',
            ),
            _ => RefreshIndicator(
              onRefresh: notifier.loadFirstPage,
              child: ListView.separated(
                padding: const EdgeInsets.all(16),
                itemCount: state.items.length + (state.hasMore ? 1 : 0),
                separatorBuilder: (_, _) => const SizedBox(height: 8),
                itemBuilder: (context, index) {
                  if (index == state.items.length) {
                    return Center(
                      child: TextButton(
                        key: const Key('github_feed_load_more'),
                        onPressed: state.isLoadingMore
                            ? null
                            : notifier.loadMore,
                        child: Text(
                          state.isLoadingMore ? 'Loading...' : 'Load more',
                        ),
                      ),
                    );
                  }
                  return _FeedItemCard(item: state.items[index]);
                },
              ),
            ),
          },
        ),
      ],
    );
  }
}

class _FeedItemCard extends StatelessWidget {
  final GithubFeedItem item;

  const _FeedItemCard({required this.item});

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(Icons.code, size: 18, color: theme.colorScheme.primary),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    item.repoFullName ?? 'Unknown repository',
                    style: theme.textTheme.titleSmall,
                  ),
                ),
                _StatusChip(status: item.status),
              ],
            ),
            const SizedBox(height: 6),
            Text(item.summary, style: theme.textTheme.bodyMedium),
            const SizedBox(height: 8),
            Wrap(
              spacing: 6,
              runSpacing: 6,
              crossAxisAlignment: WrapCrossAlignment.center,
              children: [
                Chip(
                  visualDensity: VisualDensity.compact,
                  label: Text(githubEventLabel(item.eventName)),
                ),
                if (item.teamName != null)
                  Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text(item.teamName!),
                  ),
                if (item.actorName != null || item.actorLogin != null)
                  Chip(
                    visualDensity: VisualDensity.compact,
                    avatar: const Icon(Icons.person_outline, size: 14),
                    label: Text(item.actorName ?? item.actorLogin!),
                  ),
                if (item.branch != null)
                  Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text(item.branch!),
                  ),
                if (item.tag != null)
                  Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text(item.tag!),
                  ),
                if (item.branchCreate)
                  const Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text('branch created'),
                  ),
                if (item.branchDelete)
                  const Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text('branch deleted'),
                  ),
                if (item.forcePush)
                  const Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text('force push'),
                  ),
                if (item.conclusion != null)
                  Chip(
                    visualDensity: VisualDensity.compact,
                    label: Text('result: ${item.conclusion}'),
                  ),
              ],
            ),
            if (item.prTitle != null) ...[
              const SizedBox(height: 6),
              Text(
                item.prNumber == null
                    ? item.prTitle!
                    : 'PR #${item.prNumber}: ${item.prTitle}',
                style: theme.textTheme.bodySmall,
              ),
            ],
            const SizedBox(height: 6),
            Text(
              _formatTime(item.occurredAt),
              style: theme.textTheme.labelSmall?.copyWith(
                color: theme.colorScheme.onSurfaceVariant,
              ),
            ),
          ],
        ),
      ),
    );
  }

  static String _formatTime(DateTime time) {
    final local = time.toLocal();
    String two(int value) => value.toString().padLeft(2, '0');
    return '${local.year}-${two(local.month)}-${two(local.day)} '
        '${two(local.hour)}:${two(local.minute)}';
  }
}

class _StatusChip extends StatelessWidget {
  final String status;

  const _StatusChip({required this.status});

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final (Color bg, Color fg, String label) = switch (status) {
      'UNASSIGNED' => (scheme.tertiaryContainer, scheme.onTertiaryContainer, 'Unassigned'),
      'SKIPPED_TEAM_ARCHIVED' => (
        scheme.surfaceContainerHighest,
        scheme.onSurfaceVariant,
        'Skipped',
      ),
      _ => (scheme.primaryContainer, scheme.onPrimaryContainer, 'Delivered'),
    };
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(12),
      ),
      child: Text(
        label,
        style: Theme.of(context).textTheme.labelSmall?.copyWith(
          color: fg,
          fontWeight: FontWeight.w600,
        ),
      ),
    );
  }
}
