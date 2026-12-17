import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/notifications/presentation/notification_controller.dart';
import 'package:promanage_app/features/notifications/presentation/notification_permission_controller.dart';

class NavItem {
  final String label;
  final String route;
  final IconData icon;

  const NavItem({required this.label, required this.route, required this.icon});
}

const List<NavItem> kSidebarItems = [
  NavItem(
    label: 'Dashboard',
    route: '/dashboard',
    icon: Icons.dashboard_outlined,
  ),
  NavItem(label: 'Projects', route: '/projects', icon: Icons.folder_outlined),
  NavItem(label: 'Teams', route: '/teams', icon: Icons.groups_outlined),
  NavItem(label: 'Employees', route: '/employees', icon: Icons.badge_outlined),
  NavItem(label: 'Tasks', route: '/tasks', icon: Icons.check_box_outlined),
  NavItem(label: 'Chats', route: '/chats', icon: Icons.chat_bubble_outline),
  NavItem(label: 'GitHub Activity', route: '/github', icon: Icons.code),
  NavItem(
    label: 'Notifications',
    route: '/notifications',
    icon: Icons.notifications_outlined,
  ),
  NavItem(label: 'Settings', route: '/settings', icon: Icons.settings_outlined),
];

const List<NavItem> kMobileBottomItems = [
  NavItem(
    label: 'Dashboard',
    route: '/dashboard',
    icon: Icons.dashboard_outlined,
  ),
  NavItem(label: 'Projects', route: '/projects', icon: Icons.folder_outlined),
  NavItem(label: 'Chats', route: '/chats', icon: Icons.chat_bubble_outline),
  // "Alerts" keeps the phone label short so it does not wrap or lift the tab.
  NavItem(
    label: 'Alerts',
    route: '/notifications',
    icon: Icons.notifications_outlined,
  ),
];

/// Phone sections that do not fit in the bottom bar.
///
/// They open from the "More" tab, because a phone screen has no room for all
/// nine sections that the desktop sidebar shows.
const List<NavItem> kMobileMoreItems = [
  NavItem(label: 'Teams', route: '/teams', icon: Icons.groups_outlined),
  NavItem(label: 'Employees', route: '/employees', icon: Icons.badge_outlined),
  NavItem(label: 'Tasks', route: '/tasks', icon: Icons.check_box_outlined),
  NavItem(label: 'GitHub Activity', route: '/github', icon: Icons.code),
  NavItem(label: 'Settings', route: '/settings', icon: Icons.settings_outlined),
];

class AppShell extends ConsumerStatefulWidget {
  final String currentLocation;
  final Widget child;

  const AppShell({
    super.key,
    required this.currentLocation,
    required this.child,
  });

  @override
  ConsumerState<AppShell> createState() => _AppShellState();
}

class _AppShellState extends ConsumerState<AppShell> {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _maybeAskForNotificationPermission();
    });
  }

  Future<void> _maybeAskForNotificationPermission() async {
    if (!mounted) return;
    final auth = ref.read(authControllerProvider);
    if (auth.status != AuthStatus.authenticated) return;
    final permissions = ref.read(notificationPermissionProvider.notifier);
    final shouldAsk = await permissions.shouldAsk();
    if (!shouldAsk || !mounted) return;

    permissions.markAsked();
    final enable = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        key: const Key('notification_permission_dialog'),
        title: const Text('Turn on notifications?'),
        content: const Text(
          'ProManage can alert you on this device for new tasks, chat '
          'messages and team updates. You can change this later in your '
          'system settings.',
        ),
        actions: [
          TextButton(
            key: const Key('notification_permission_later_button'),
            onPressed: () => Navigator.of(dialogContext).pop(false),
            child: const Text('Not now'),
          ),
          FilledButton(
            key: const Key('notification_permission_enable_button'),
            onPressed: () => Navigator.of(dialogContext).pop(true),
            child: const Text('Enable'),
          ),
        ],
      ),
    );
    if (enable != true || !mounted) return;

    final granted = await ref
        .read(notificationPermissionProvider.notifier)
        .request();
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(
          granted
              ? 'Notifications are on.'
              : 'Notifications are off. You can turn them on in your system '
                    'settings.',
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final isDesktop = MediaQuery.sizeOf(context).width >= 720;
    final authState = ref.watch(authControllerProvider);
    final user = authState.user;
    final theme = Theme.of(context);

    final notifications = ref.watch(notificationsControllerProvider);
    final unreadNotifications = notifications.unreadCount;
    final unreadChats = notifications.items
        .where((n) => n.isUnread && n.kind == 'CHAT_MESSAGE')
        .length;

    int badgeFor(String route) {
      return switch (route) {
        '/notifications' => unreadNotifications,
        '/chats' => unreadChats,
        _ => 0,
      };
    }

    Widget withBadge(Widget icon, int count) {
      return _UnreadBadge(count: count, child: icon);
    }

    Widget buildSidebarContent({required bool closeDrawerOnTap}) {
      return SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 16, 8, 8),
              child: Row(
                children: [
                  Container(
                    width: 36,
                    height: 36,
                    decoration: BoxDecoration(
                      color: theme.colorScheme.primary,
                      borderRadius: BorderRadius.circular(10),
                    ),
                    child: Icon(
                      Icons.hub_outlined,
                      size: 20,
                      color: theme.colorScheme.onPrimary,
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      'ProManage',
                      style: theme.textTheme.titleLarge?.copyWith(
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                  IconButton(
                    tooltip: 'Toggle theme',
                    onPressed: () =>
                        ref.read(themeModeProvider.notifier).toggle(),
                    icon: const Icon(Icons.brightness_6_outlined, size: 20),
                  ),
                ],
              ),
            ),
            if (user != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 16, 10),
                child: Row(
                  children: [
                    CircleAvatar(
                      radius: 16,
                      backgroundColor: theme.colorScheme.secondaryContainer,
                      child: Text(
                        (user.fullName?.isNotEmpty == true
                                ? user.fullName!
                                : user.email)
                            .substring(0, 1)
                            .toUpperCase(),
                        style: theme.textTheme.labelLarge?.copyWith(
                          color: theme.colorScheme.onSecondaryContainer,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        '${user.email} (${user.globalRole})',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: theme.textTheme.bodySmall?.copyWith(
                          color: theme.colorScheme.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            const Divider(),
            Expanded(
              child: ListView(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                children: kSidebarItems.map((item) {
                  final selected = widget.currentLocation.startsWith(
                    item.route,
                  );
                  return Padding(
                    padding: const EdgeInsets.symmetric(vertical: 2),
                    child: ListTile(
                      key: Key('nav_${item.route}'),
                      leading: withBadge(Icon(item.icon), badgeFor(item.route)),
                      title: Text(item.label),
                      selected: selected,
                      selectedTileColor: theme.colorScheme.secondaryContainer,
                      shape: RoundedRectangleBorder(
                        borderRadius: BorderRadius.circular(10),
                      ),
                      onTap: () {
                        if (closeDrawerOnTap) {
                          Navigator.of(context).pop();
                        }
                        context.go(item.route);
                      },
                    ),
                  );
                }).toList(),
              ),
            ),
            const Divider(),
            Padding(
              padding: const EdgeInsets.all(12),
              child: ListTile(
                key: const Key('nav_logout'),
                leading: const Icon(Icons.logout),
                title: const Text('Sign Out'),
                shape: RoundedRectangleBorder(
                  borderRadius: BorderRadius.circular(10),
                ),
                onTap: () async {
                  if (closeDrawerOnTap) {
                    Navigator.of(context).pop();
                  }
                  await ref.read(authControllerProvider.notifier).logout();
                },
              ),
            ),
          ],
        ),
      );
    }

    if (isDesktop) {
      return Scaffold(
        body: Row(
          children: [
            SizedBox(
              width: 248,
              child: Material(
                color: theme.colorScheme.surfaceContainerLow,
                child: buildSidebarContent(closeDrawerOnTap: false),
              ),
            ),
            const VerticalDivider(width: 1),
            Expanded(child: widget.child),
          ],
        ),
      );
    }

    final bottomIdx = kMobileBottomItems.indexWhere(
      (item) => widget.currentLocation.startsWith(item.route),
    );
    final moreIdx = kMobileMoreItems.indexWhere(
      (item) => widget.currentLocation.startsWith(item.route),
    );
    final moreTabIndex = kMobileBottomItems.length;
    final selectedIdx = bottomIdx >= 0
        ? bottomIdx
        : (moreIdx >= 0 ? moreTabIndex : 0);

    Future<void> openMoreSheet() async {
      await showModalBottomSheet<void>(
        context: context,
        showDragHandle: true,
        builder: (sheetContext) => SafeArea(
          child: ListView(
            shrinkWrap: true,
            children: [
              for (final item in kMobileMoreItems)
                ListTile(
                  key: Key('more_${item.route}'),
                  leading: withBadge(Icon(item.icon), badgeFor(item.route)),
                  title: Text(item.label),
                  selected: widget.currentLocation.startsWith(item.route),
                  onTap: () {
                    Navigator.of(sheetContext).pop();
                    context.go(item.route);
                  },
                ),
              const Divider(),
              ListTile(
                key: const Key('more_logout'),
                leading: const Icon(Icons.logout),
                title: const Text('Sign Out'),
                onTap: () {
                  Navigator.of(sheetContext).pop();
                  ref.read(authControllerProvider.notifier).logout();
                },
              ),
            ],
          ),
        ),
      );
    }

    return Scaffold(
      drawer: Drawer(child: buildSidebarContent(closeDrawerOnTap: true)),
      body: widget.child,
      bottomNavigationBar: NavigationBar(
        key: const Key('mobile_nav_bar'),
        selectedIndex: selectedIdx,
        indicatorColor: bottomIdx >= 0 || moreIdx >= 0
            ? null
            : Colors.transparent,
        onDestinationSelected: (index) {
          if (index == moreTabIndex) {
            openMoreSheet();
            return;
          }
          context.go(kMobileBottomItems[index].route);
        },
        destinations: [
          ...kMobileBottomItems.map(
            (item) => NavigationDestination(
              key: Key('mobile_tab_${item.route}'),
              icon: withBadge(Icon(item.icon), badgeFor(item.route)),
              label: item.label,
            ),
          ),
          const NavigationDestination(
            key: Key('mobile_more_tab'),
            icon: Icon(Icons.more_horiz),
            label: 'More',
          ),
        ],
      ),
    );
  }
}

/// Small red counter shown on top of a navigation icon.
class _UnreadBadge extends StatelessWidget {
  final int count;
  final Widget child;

  const _UnreadBadge({required this.count, required this.child});

  @override
  Widget build(BuildContext context) {
    if (count <= 0) {
      return child;
    }
    final theme = Theme.of(context);
    return Stack(
      clipBehavior: Clip.none,
      children: [
        child,
        Positioned(
          right: -8,
          top: -6,
          child: Container(
            key: const Key('nav_unread_badge'),
            padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
            constraints: const BoxConstraints(minWidth: 16),
            decoration: BoxDecoration(
              color: theme.colorScheme.error,
              borderRadius: BorderRadius.circular(9),
            ),
            child: Text(
              count > 99 ? '99+' : '$count',
              textAlign: TextAlign.center,
              style: TextStyle(
                color: theme.colorScheme.onError,
                fontSize: 10,
                fontWeight: FontWeight.w700,
                height: 1.3,
              ),
            ),
          ),
        ),
      ],
    );
  }
}
