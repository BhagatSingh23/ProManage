import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/github/presentation/github_config_view.dart';
import 'package:promanage_app/features/github/presentation/github_feed_view.dart';

class GithubScreen extends ConsumerWidget {
  const GithubScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final isPm = ref.watch(authControllerProvider).user?.isPm ?? false;

    if (!isPm) {
      return DefaultTabController(
        length: 1,
        child: Scaffold(
          appBar: AppBar(
            title: const Text('GitHub Activity'),
            bottom: const TabBar(tabs: [Tab(text: 'Activity')]),
          ),
          body: const GithubFeedView(),
        ),
      );
    }

    return DefaultTabController(
      length: 2,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('GitHub Activity'),
          bottom: const TabBar(
            tabs: [
              Tab(text: 'Activity'),
              Tab(text: 'Configuration'),
            ],
          ),
        ),
        body: const TabBarView(
          children: [GithubFeedView(), GithubConfigView()],
        ),
      ),
    );
  }
}
