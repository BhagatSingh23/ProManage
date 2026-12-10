import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';

/// Plain-text rendering of a `GITHUB` chat message with structured metadata.
/// Only `https://github.com/...` links are offered; the app has no URL
/// launcher, so the action copies the link for the user.
class GithubMessageBubble extends StatelessWidget {
  final ChatMessage message;

  const GithubMessageBubble({super.key, required this.message});

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final github = message.github;
    final scheme = theme.colorScheme;

    return Container(
      constraints: const BoxConstraints(maxWidth: 520),
      margin: const EdgeInsets.symmetric(vertical: 6),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: scheme.secondaryContainer.withValues(alpha: 0.55),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: scheme.outlineVariant),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.code, size: 16, color: scheme.primary),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  github?.repoFullName ?? 'GitHub',
                  style: theme.textTheme.labelMedium?.copyWith(
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              if (github?.eventName != null)
                Container(
                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                  decoration: BoxDecoration(
                    color: scheme.surfaceContainerHighest,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Text(
                    github!.eventName!,
                    style: theme.textTheme.labelSmall,
                  ),
                ),
            ],
          ),
          const SizedBox(height: 6),
          Text(message.body, key: const Key('github_message_body')),
          Wrap(
            spacing: 6,
            runSpacing: 4,
            children: [
              if (github?.actorName != null || github?.actorLogin != null)
                _MetaText(
                  icon: Icons.person_outline,
                  label: github?.actorName ?? github?.actorLogin ?? '',
                ),
              if (github?.branch != null)
                _MetaText(icon: Icons.alt_route, label: github!.branch!),
              if (github?.tag != null)
                _MetaText(icon: Icons.sell_outlined, label: github!.tag!),
              if (github?.prNumber != null)
                _MetaText(
                  icon: Icons.call_merge,
                  label: 'PR #${github!.prNumber}',
                ),
            ],
          ),
          if (github?.prTitle != null) ...[
            const SizedBox(height: 4),
            Text(
              github!.prTitle!,
              style: theme.textTheme.bodySmall,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
            ),
          ],
          if (github?.hasSafeLink == true) ...[
            const SizedBox(height: 4),
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton.icon(
                key: const Key('github_message_open_link'),
                style: TextButton.styleFrom(
                  visualDensity: VisualDensity.compact,
                  padding: EdgeInsets.zero,
                ),
                onPressed: () async {
                  await Clipboard.setData(ClipboardData(text: github!.url!));
                  if (context.mounted) {
                    ScaffoldMessenger.of(context).showSnackBar(
                      const SnackBar(content: Text('GitHub link copied.')),
                    );
                  }
                },
                icon: const Icon(Icons.link, size: 16),
                label: const Text('Copy GitHub link'),
              ),
            ),
          ],
        ],
      ),
    );
  }
}

class _MetaText extends StatelessWidget {
  final IconData icon;
  final String label;

  const _MetaText({required this.icon, required this.label});

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Icon(icon, size: 13, color: theme.colorScheme.onSurfaceVariant),
        const SizedBox(width: 3),
        Text(
          label,
          style: theme.textTheme.labelSmall?.copyWith(
            color: theme.colorScheme.onSurfaceVariant,
          ),
        ),
      ],
    );
  }
}
