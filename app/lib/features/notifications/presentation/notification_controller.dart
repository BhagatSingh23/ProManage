import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/features/auth/domain/auth_state.dart';
import 'package:promanage_app/features/auth/presentation/auth_controller.dart';
import 'package:promanage_app/features/notifications/data/notification_api.dart';
import 'package:promanage_app/features/notifications/data/notification_models.dart';

class NotificationsState {
  final List<AppNotification> items;
  final int unreadCount;
  final bool unreadOnly;
  final bool isLoading;
  final String? errorMessage;

  const NotificationsState({
    this.items = const [],
    this.unreadCount = 0,
    this.unreadOnly = false,
    this.isLoading = false,
    this.errorMessage,
  });

  NotificationsState copyWith({
    List<AppNotification>? items,
    int? unreadCount,
    bool? unreadOnly,
    bool? isLoading,
    String? errorMessage,
    bool clearError = false,
  }) {
    return NotificationsState(
      items: items ?? this.items,
      unreadCount: unreadCount ?? this.unreadCount,
      unreadOnly: unreadOnly ?? this.unreadOnly,
      isLoading: isLoading ?? this.isLoading,
      errorMessage: clearError ? null : (errorMessage ?? this.errorMessage),
    );
  }
}

class NotificationsController extends Notifier<NotificationsState> {
  Timer? _pollTimer;
  String? _loadedUserId;

  @override
  NotificationsState build() {
    final auth = ref.watch(authControllerProvider);
    ref.onDispose(() {
      _pollTimer?.cancel();
      _pollTimer = null;
    });

    final userId = auth.user?.id;
    if (auth.status == AuthStatus.authenticated && userId != null) {
      if (_loadedUserId != userId) {
        _loadedUserId = userId;
        _pollTimer?.cancel();
        _pollTimer = Timer.periodic(const Duration(seconds: 30), (_) => load());
        Future.microtask(load);
        return const NotificationsState(isLoading: true);
      }
      return state;
    } else {
      _loadedUserId = null;
      _pollTimer?.cancel();
      _pollTimer = null;
      return const NotificationsState();
    }
  }

  NotificationApi get _api => ref.read(notificationApiProvider);

  void setUnreadOnly(bool value) {
    state = state.copyWith(unreadOnly: value);
    load();
  }

  Future<void> load() async {
    state = state.copyWith(isLoading: true, clearError: true);
    try {
      final page = await _api.listNotifications(unreadOnly: state.unreadOnly);
      state = state.copyWith(
        items: page.items,
        unreadCount: page.unreadCount,
        isLoading: false,
      );
    } on ApiException catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.detail);
    } catch (e) {
      state = state.copyWith(isLoading: false, errorMessage: e.toString());
    }
  }

  Future<void> markRead(String notificationId) async {
    try {
      final updated = await _api.markRead(notificationId);
      final nextItems = state.unreadOnly
          ? state.items.where((n) => n.id != notificationId).toList()
          : [
              for (final n in state.items)
                if (n.id == notificationId) updated else n,
            ];
      final nextUnread = nextItems.where((n) => n.isUnread).length;
      state = state.copyWith(items: nextItems, unreadCount: nextUnread);
    } catch (_) {
      // Non-fatal
    }
  }

  Future<void> markAllRead() async {
    try {
      await _api.markAllRead();
      final now = DateTime.now().toUtc();
      state = state.copyWith(
        items: state.unreadOnly
            ? const []
            : [for (final n in state.items) n.copyWith(readAt: now)],
        unreadCount: 0,
      );
    } catch (_) {
      // Non-fatal
    }
  }
}

final notificationsControllerProvider =
    NotifierProvider<NotificationsController, NotificationsState>(
      NotificationsController.new,
    );
