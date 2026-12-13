import 'package:flutter/foundation.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

/// Shows alerts in the operating system notification centre (macOS, iOS,
/// Android, Linux, Windows).
abstract class LocalNotifications {
  /// True when this platform can show OS notifications right now.
  bool get isAvailable;

  Future<void> initialize();

  /// Asks the operating system for permission. Returns true when the app may
  /// show alerts.
  Future<bool> requestPermission();

  /// Returns true when the operating system already allows alerts for the app.
  Future<bool> hasPermission();

  Future<void> show({
    required String title,
    required String body,
    String? route,
  });
}

/// Used in tests and on platforms without a notification channel.
class NoopLocalNotifications implements LocalNotifications {
  @override
  bool get isAvailable => false;

  @override
  Future<void> initialize() async {}

  @override
  Future<bool> requestPermission() async => false;

  @override
  Future<bool> hasPermission() async => false;

  @override
  Future<void> show({
    required String title,
    required String body,
    String? route,
  }) async {}
}

class PluginLocalNotifications implements LocalNotifications {
  static const _channelId = 'promanage_alerts';
  static const _channelName = 'ProManage alerts';
  static const _channelDescription =
      'Tasks, chat messages and team updates from ProManage';

  final FlutterLocalNotificationsPlugin _plugin =
      FlutterLocalNotificationsPlugin();
  bool _initialized = false;
  int _nextId = 1;

  @override
  bool get isAvailable => _initialized;

  @override
  Future<void> initialize() async {
    if (_initialized) {
      return;
    }
    try {
      const darwin = DarwinInitializationSettings(
        requestAlertPermission: false,
        requestBadgePermission: false,
        requestSoundPermission: false,
      );
      const android = AndroidInitializationSettings('@mipmap/ic_launcher');
      const linux = LinuxInitializationSettings(defaultActionName: 'Open');
      const windows = WindowsInitializationSettings(
        appName: 'ProManage',
        appUserModelId: 'com.promanage.ProManage',
        guid: 'b7c3f2b0-9a1e-4c2d-8e6f-3a5b7c9d1e2f',
      );
      await _plugin.initialize(
        settings: const InitializationSettings(
          android: android,
          iOS: darwin,
          macOS: darwin,
          linux: linux,
          windows: windows,
        ),
      );
      _initialized = true;
    } catch (error) {
      debugPrint('Local notifications unavailable: $error');
    }
  }

  @override
  Future<bool> requestPermission() async {
    await initialize();
    try {
      switch (defaultTargetPlatform) {
        case TargetPlatform.macOS:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                MacOSFlutterLocalNotificationsPlugin
              >();
          return await impl?.requestPermissions(
                alert: true,
                badge: true,
                sound: true,
              ) ??
              false;
        case TargetPlatform.iOS:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                IOSFlutterLocalNotificationsPlugin
              >();
          return await impl?.requestPermissions(
                alert: true,
                badge: true,
                sound: true,
              ) ??
              false;
        case TargetPlatform.android:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                AndroidFlutterLocalNotificationsPlugin
              >();
          return await impl?.requestNotificationsPermission() ?? false;
        case TargetPlatform.linux:
        case TargetPlatform.windows:
          // These systems have no per-app permission prompt.
          return _initialized;
        default:
          return false;
      }
    } catch (error) {
      debugPrint('Notification permission request failed: $error');
      return false;
    }
  }

  @override
  Future<bool> hasPermission() async {
    await initialize();
    try {
      switch (defaultTargetPlatform) {
        case TargetPlatform.macOS:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                MacOSFlutterLocalNotificationsPlugin
              >();
          final options = await impl?.checkPermissions();
          return options?.isEnabled ?? false;
        case TargetPlatform.iOS:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                IOSFlutterLocalNotificationsPlugin
              >();
          final options = await impl?.checkPermissions();
          return options?.isEnabled ?? false;
        case TargetPlatform.android:
          final impl = _plugin
              .resolvePlatformSpecificImplementation<
                AndroidFlutterLocalNotificationsPlugin
              >();
          return await impl?.areNotificationsEnabled() ?? false;
        case TargetPlatform.linux:
        case TargetPlatform.windows:
          return true;
        default:
          return false;
      }
    } catch (error) {
      debugPrint('Notification permission check failed: $error');
      return false;
    }
  }

  @override
  Future<void> show({
    required String title,
    required String body,
    String? route,
  }) async {
    await initialize();
    if (!_initialized) {
      return;
    }
    const details = NotificationDetails(
      android: AndroidNotificationDetails(
        _channelId,
        _channelName,
        channelDescription: _channelDescription,
        importance: Importance.high,
        priority: Priority.high,
      ),
      iOS: DarwinNotificationDetails(),
      macOS: DarwinNotificationDetails(),
      linux: LinuxNotificationDetails(),
      windows: WindowsNotificationDetails(),
    );
    try {
      await _plugin.show(
        id: _nextId++,
        title: title,
        body: body,
        notificationDetails: details,
        payload: route,
      );
    } catch (error) {
      debugPrint('Could not show notification: $error');
    }
  }
}

final localNotificationsProvider = Provider<LocalNotifications>((ref) {
  final notifier = PluginLocalNotifications();
  notifier.initialize();
  return notifier;
});
