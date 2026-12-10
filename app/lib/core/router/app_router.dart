import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:promanage_app/core/widgets/app_shell.dart';
import 'package:promanage_app/core/widgets/state_views.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/activation_screen.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/auth/presentation/login_screen.dart';
import 'package:promanage_app/features/auth/presentation/password_reset_screen.dart';
import 'package:promanage_app/features/chat/presentation/chat_room_screen.dart';
import 'package:promanage_app/features/chat/presentation/chats_screen.dart';
import 'package:promanage_app/features/dashboard/presentation/dashboard_screen.dart';
import 'package:promanage_app/features/employees/presentation/employee_detail_screen.dart';
import 'package:promanage_app/features/employees/presentation/employees_screen.dart';
import 'package:promanage_app/features/github/presentation/github_screen.dart';
import 'package:promanage_app/features/notifications/presentation/notifications_screen.dart';
import 'package:promanage_app/features/projects/presentation/projects_screen.dart';
import 'package:promanage_app/features/settings/presentation/settings_screen.dart';
import 'package:promanage_app/features/tasks/presentation/task_detail_screen.dart';
import 'package:promanage_app/features/tasks/presentation/tasks_screen.dart';
import 'package:promanage_app/features/teams/presentation/hierarchy_screen.dart';
import 'package:promanage_app/features/teams/presentation/team_detail_screen.dart';
import 'package:promanage_app/features/teams/presentation/teams_screen.dart';

const Set<String> _publicAuthRoutes = {
  '/login',
  '/activate',
  '/reset-password',
};

GoRouter createAppRouter(Ref ref, {String initialLocation = '/dashboard'}) {
  final refreshListenable = ref.watch(authRouterNotifierProvider);
  String? pendingRedirectTarget;

  return GoRouter(
    initialLocation: initialLocation,
    refreshListenable: refreshListenable,
    redirect: (context, state) {
      final authStatus = ref.read(authControllerProvider).status;
      final location = state.matchedLocation;

      if (authStatus == AuthStatus.initializing) {
        if (_publicAuthRoutes.contains(location)) {
          return null;
        }
        if (location != '/splash' && location != '/') {
          pendingRedirectTarget = state.uri.toString();
        }
        return location == '/splash' ? null : '/splash';
      }
      if (authStatus == AuthStatus.unauthenticated) {
        pendingRedirectTarget = null;
        return _publicAuthRoutes.contains(location) ? null : '/login';
      }
      if (_publicAuthRoutes.contains(location) ||
          location == '/splash' ||
          location == '/') {
        final target = pendingRedirectTarget ?? '/dashboard';
        pendingRedirectTarget = null;
        return target;
      }
      return null;
    },
    routes: [
      GoRoute(
        path: '/splash',
        builder: (_, _) => const Scaffold(
          body: LoadingStateView(message: 'Restoring session...'),
        ),
      ),
      GoRoute(path: '/login', builder: (_, _) => const LoginScreen()),
      GoRoute(path: '/activate', builder: (_, _) => const ActivationScreen()),
      GoRoute(
        path: '/reset-password',
        builder: (_, _) => const PasswordResetScreen(),
      ),
      ShellRoute(
        builder: (context, state, child) =>
            AppShell(currentLocation: state.matchedLocation, child: child),
        routes: [
          GoRoute(
            path: '/dashboard',
            builder: (_, _) => const DashboardScreen(),
          ),
          GoRoute(
            path: '/projects',
            builder: (_, _) => const ProjectsScreen(),
          ),
          GoRoute(
            path: '/teams',
            builder: (_, _) => const TeamsScreen(),
          ),
          GoRoute(
            path: '/teams/:teamId',
            builder: (_, state) => TeamDetailScreen(
              teamId: state.pathParameters['teamId']!,
            ),
          ),
          GoRoute(
            path: '/hierarchy',
            builder: (_, _) => const HierarchyScreen(),
          ),
          GoRoute(
            path: '/employees',
            builder: (_, _) => const EmployeesScreen(),
          ),
          GoRoute(
            path: '/employees/:employeeId',
            builder: (_, state) => EmployeeDetailScreen(
              employeeId: state.pathParameters['employeeId']!,
            ),
          ),
          GoRoute(
            path: '/tasks',
            builder: (_, _) => const TasksScreen(),
          ),
          GoRoute(
            path: '/tasks/:taskId',
            builder: (_, state) => TaskDetailScreen(
              taskId: state.pathParameters['taskId']!,
            ),
          ),
          GoRoute(
            path: '/chats',
            builder: (_, _) => const ChatsScreen(),
          ),
          GoRoute(
            path: '/chats/:roomId',
            builder: (_, state) => ChatRoomScreen(
              roomId: state.pathParameters['roomId']!,
            ),
          ),
          GoRoute(
            path: '/github',
            builder: (_, _) => const GithubScreen(),
          ),
          GoRoute(
            path: '/notifications',
            builder: (_, _) => const NotificationsScreen(),
          ),
          GoRoute(
            path: '/settings',
            builder: (_, _) => const SettingsScreen(),
          ),
          GoRoute(
            path: '/admin/audit',
            redirect: (_, _) {
              final user = ref.read(authControllerProvider).user;
              return user?.isPm == true ? null : '/dashboard';
            },
            builder: (_, _) => const SettingsScreen(initialTab: 2),
          ),
          GoRoute(
            path: '/admin/dlq',
            redirect: (_, _) {
              final user = ref.read(authControllerProvider).user;
              return user?.isPm == true ? null : '/dashboard';
            },
            builder: (_, _) => const SettingsScreen(initialTab: 3),
          ),
        ],
      ),
    ],
  );
}

final appRouterProvider = Provider<GoRouter>((ref) {
  return createAppRouter(ref);
});
