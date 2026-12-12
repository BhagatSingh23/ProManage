import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';

class NavItem {
  final String label;
  final String route;
  final IconData icon;

  const NavItem({
    required this.label,
    required this.route,
    required this.icon,
  });
}

const List<NavItem> kSidebarItems = [
  NavItem(label: 'Dashboard', route: '/dashboard', icon: Icons.dashboard_outlined),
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
  NavItem(label: 'Dashboard', route: '/dashboard', icon: Icons.dashboard_outlined),
  NavItem(label: 'Projects', route: '/projects', icon: Icons.folder_outlined),
  NavItem(label: 'Chats', route: '/chats', icon: Icons.chat_bubble_outline),
  NavItem(
    label: 'Notifications',
    route: '/notifications',
    icon: Icons.notifications_outlined,
  ),
];

class AppShell extends ConsumerWidget {
  final String currentLocation;
  final Widget child;

  const AppShell({
    super.key,
    required this.currentLocation,
    required this.child,
  });

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final isDesktop = MediaQuery.sizeOf(context).width >= 720;
    final authState = ref.watch(authControllerProvider);
    final user = authState.user;
    final theme = Theme.of(context);

    Widget buildSidebarContent({required bool closeDrawerOnTap}) {
      return SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 16, 16, 8),
              child: Row(
                children: [
                  Icon(Icons.hub_outlined, color: theme.colorScheme.primary),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      'ProManage',
                      style: theme.textTheme.titleLarge?.copyWith(
                        fontWeight: FontWeight.w600,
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
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
                child: Align(
                  alignment: Alignment.centerLeft,
                  child: Text(
                    '${user.email} (${user.globalRole})',
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: theme.colorScheme.onSurfaceVariant,
                    ),
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ),
            const Divider(),
            Expanded(
              child: ListView(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                children: kSidebarItems.map((item) {
                  final selected = currentLocation.startsWith(item.route);
                  return Padding(
                    padding: const EdgeInsets.symmetric(vertical: 2),
                    child: ListTile(
                      key: Key('nav_${item.route}'),
                      leading: Icon(item.icon),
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
            Expanded(child: child),
          ],
        ),
      );
    }

    final bottomIdx = kMobileBottomItems.indexWhere(
      (item) => currentLocation.startsWith(item.route),
    );
    return Scaffold(
      drawer: Drawer(
        child: buildSidebarContent(closeDrawerOnTap: true),
      ),
      body: child,
      bottomNavigationBar: NavigationBar(
        key: const Key('mobile_nav_bar'),
        selectedIndex: bottomIdx >= 0 ? bottomIdx : 0,
        indicatorColor: bottomIdx >= 0 ? null : Colors.transparent,
        onDestinationSelected: (index) {
          context.go(kMobileBottomItems[index].route);
        },
        destinations: kMobileBottomItems
            .map(
              (item) => NavigationDestination(
                icon: Icon(item.icon),
                label: item.label,
              ),
            )
            .toList(),
      ),
    );
  }
}
