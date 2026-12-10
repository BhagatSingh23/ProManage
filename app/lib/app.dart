import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/router/app_router.dart';
import 'package:promanage_app/core/theme/app_theme.dart';
import 'package:promanage_app/features/chat/presentation/chat_controller.dart';
import 'package:promanage_app/features/notifications/presentation/notification_controller.dart';

class ProManageApp extends ConsumerStatefulWidget {
  const ProManageApp({super.key});

  @override
  ConsumerState<ProManageApp> createState() => _ProManageAppState();
}

class _ProManageAppState extends ConsumerState<ProManageApp>
    with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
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
      routerConfig: router,
    );
  }
}
