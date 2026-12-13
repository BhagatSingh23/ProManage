import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/notifications/local_notifications.dart';
import 'package:promanage_app/core/storage/local_file_store.dart';

/// Remembers the user's "desktop alerts" switch between app runs.
abstract class AlertsPreferenceStorage {
  /// Null when the user never changed the switch.
  Future<bool?> readEnabled();
  Future<void> writeEnabled(bool value);
}

/// Keeps the switch in the app-data folder. It needs no keychain access, so it
/// never shows a password prompt.
class FileAlertsPreferenceStorage implements AlertsPreferenceStorage {
  static const _alertsEnabledKey = 'alerts_enabled';

  final LocalFileStore _store;

  FileAlertsPreferenceStorage([LocalFileStore? store])
    : _store = store ?? LocalFileStore();

  @override
  Future<bool?> readEnabled() async {
    final value = await _store.read(_alertsEnabledKey);
    if (value == null) return null;
    return value.trim() == 'true';
  }

  @override
  Future<void> writeEnabled(bool value) =>
      _store.write(_alertsEnabledKey, '$value');
}

class NotificationPermissionState {
  /// True when the operating system lets the app show alerts.
  final bool granted;

  /// True when the user wants alerts on this device (the Settings switch).
  final bool enabled;

  /// True after the app asked the user in this app run.
  final bool askedThisRun;

  final bool busy;

  /// True when the saved switch value has been read.
  final bool loaded;

  /// True after the operating system permission was read on this device.
  final bool permissionChecked;

  const NotificationPermissionState({
    this.granted = false,
    this.enabled = true,
    this.askedThisRun = false,
    this.busy = false,
    this.loaded = false,
    this.permissionChecked = false,
  });

  NotificationPermissionState copyWith({
    bool? granted,
    bool? enabled,
    bool? askedThisRun,
    bool? busy,
    bool? loaded,
    bool? permissionChecked,
  }) {
    return NotificationPermissionState(
      granted: granted ?? this.granted,
      enabled: enabled ?? this.enabled,
      askedThisRun: askedThisRun ?? this.askedThisRun,
      busy: busy ?? this.busy,
      loaded: loaded ?? this.loaded,
      permissionChecked: permissionChecked ?? this.permissionChecked,
    );
  }
}

/// Asks the operating system for notification permission on behalf of the user,
/// and stores the on/off switch from the Settings screen.
class NotificationPermissionController
    extends Notifier<NotificationPermissionState> {
  @override
  NotificationPermissionState build() {
    Future.microtask(_loadPreference);
    return const NotificationPermissionState();
  }

  LocalNotifications get _notifications => ref.read(localNotificationsProvider);

  AlertsPreferenceStorage get _prefs =>
      ref.read(alertsPreferenceStorageProvider);

  Future<void> _loadPreference() async {
    try {
      final stored = await _prefs.readEnabled();
      state = state.copyWith(enabled: stored ?? state.enabled, loaded: true);
    } catch (_) {
      state = state.copyWith(loaded: true);
    }
  }

  /// True when the app should show the "Turn on notifications" prompt.
  Future<bool> shouldAsk() async {
    if (state.askedThisRun || state.granted || !state.enabled) {
      return false;
    }
    await _notifications.initialize();
    if (!_notifications.isAvailable) {
      // No notification channel on this platform (or in tests): do not ask.
      return false;
    }
    final granted = await _notifications.hasPermission();
    if (granted) {
      state = state.copyWith(granted: true);
      return false;
    }
    return true;
  }

  void markAsked() {
    state = state.copyWith(askedThisRun: true);
  }

  /// Reads the current operating system permission again.
  Future<void> refreshPermission() async {
    await _notifications.initialize();
    if (!_notifications.isAvailable) return;
    final granted = await _notifications.hasPermission();
    state = state.copyWith(granted: granted, permissionChecked: true);
  }

  Future<bool> request() async {
    if (state.busy) {
      return state.granted;
    }
    state = state.copyWith(busy: true);
    final granted = await _notifications.requestPermission();
    state = state.copyWith(busy: false, granted: granted, askedThisRun: true);
    return granted;
  }

  /// The Settings switch. Turning it on keeps the user's choice and also asks
  /// the system for permission. If the system says no, the switch stays on and
  /// the Settings screen explains how to allow alerts.
  Future<void> setEnabled(bool value) async {
    state = state.copyWith(enabled: value);
    try {
      await _prefs.writeEnabled(value);
    } catch (_) {
      // The switch still works for this run.
    }
    if (!value) return;

    await request();
    await refreshPermission();
  }
}

final alertsPreferenceStorageProvider = Provider<AlertsPreferenceStorage>((
  ref,
) {
  return FileAlertsPreferenceStorage();
});

final notificationPermissionProvider =
    NotifierProvider<
      NotificationPermissionController,
      NotificationPermissionState
    >(NotificationPermissionController.new);
