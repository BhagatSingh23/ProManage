import 'dart:async';

import 'package:flutter/gestures.dart' show PointerDeviceKind;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/notifications/local_notifications.dart';
import 'package:promanage_app/core/router/app_router.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';
import 'package:promanage_app/features/notifications/presentation/notification_controller.dart';

class ProManageApp extends ConsumerStatefulWidget {
  const ProManageApp({super.key});

  @override
  ConsumerState<ProManageApp> createState() => _ProManageAppState();
}

class _ProManageAppState extends ConsumerState<ProManageApp>
    with WidgetsBindingObserver {
  StreamSubscription<String>? _notificationTapSub;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    final bus = ref.read(notificationTapBusProvider);
    _notificationTapSub = bus.stream.listen(_openNotificationRoute);
    final pending = bus.takePending();
    if (pending != null) {
      WidgetsBinding.instance.addPostFrameCallback(
        (_) => _openNotificationRoute(pending),
      );
    }
  }

  @override
  void dispose() {
    _notificationTapSub?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// Opens the screen linked to a notification the user tapped.
  void _openNotificationRoute(String route) {
    if (!mounted || !isSafeDeepLinkRoute(route)) return;
    if (ref.read(authControllerProvider).status != AuthStatus.authenticated) {
      return;
    }
    ref.read(appRouterProvider).go(route);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      ref.read(chatControllerProvider.notifier).onAppResumed();
      ref.read(notificationsControllerProvider.notifier).load();
    }
  }

  @override
  Widget build(BuildContext context) {
    final router = ref.watch(appRouterProvider);
    final themeMode = ref.watch(themeModeProvider);

    return MaterialApp.router(
      title: 'ProManage',
      debugShowCheckedModeBanner: false,
      theme: AppTheme.light(),
      darkTheme: AppTheme.dark(),
      themeMode: themeMode,
      scrollBehavior: const _AppScrollBehavior(),
      routerConfig: router,
    );
  }
}

/// Lets mouse drags scroll lists on laptops and desktops, like touch scroll.
class _AppScrollBehavior extends MaterialScrollBehavior {
  const _AppScrollBehavior();

  @override
  Set<PointerDeviceKind> get dragDevices => {
    ...super.dragDevices,
    PointerDeviceKind.mouse,
    PointerDeviceKind.trackpad,
    PointerDeviceKind.stylus,
  };
}
