import 'dart:async';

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
  final void Function(String route)? onTapRoute;
  bool _initialized = false;
  int _nextId = 1;

  PluginLocalNotifications({this.onTapRoute});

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
        groupName: 'ProManage',
      );
      await _plugin.initialize(
        settings: const InitializationSettings(
          android: android,
          iOS: darwin,
          macOS: darwin,
          linux: linux,
          windows: windows,
        ),
        onDidReceiveNotificationResponse: (response) {
          final payload = response.payload;
          if (payload != null && payload.isNotEmpty) {
            onTapRoute?.call(payload);
          }
        },
      );
      _initialized = true;
      // A tap on a notification can also start the app from closed.
      try {
        final launch = await _plugin.getNotificationAppLaunchDetails();
        final payload = launch?.notificationResponse?.payload;
        if (launch?.didNotificationLaunchApp == true &&
            payload != null &&
            payload.isNotEmpty) {
          onTapRoute?.call(payload);
        }
      } catch (_) {
        // Launch details are not available on every platform.
      }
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
      // Show alerts even while the app is in the foreground.
      iOS: DarwinNotificationDetails(
        presentAlert: true,
        presentBanner: true,
        presentList: true,
        presentSound: true,
        presentBadge: true,
      ),
      macOS: DarwinNotificationDetails(
        presentAlert: true,
        presentBanner: true,
        presentList: true,
        presentSound: true,
        presentBadge: true,
      ),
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

/// Delivers the route stored in a tapped OS notification to the app, also
/// when the app was closed and the tap started it.
class NotificationTapBus {
  final StreamController<String> _controller =
      StreamController<String>.broadcast();
  String? _pendingRoute;

  Stream<String> get stream => _controller.stream;

  void emit(String route) {
    if (route.isEmpty) return;
    if (_controller.hasListener) {
      _controller.add(route);
    } else {
      _pendingRoute = route;
    }
  }

  String? takePending() {
    final route = _pendingRoute;
    _pendingRoute = null;
    return route;
  }

  void dispose() {
    _controller.close();
  }
}

final notificationTapBusProvider = Provider<NotificationTapBus>((ref) {
  final bus = NotificationTapBus();
  ref.onDispose(bus.dispose);
  return bus;
});

final localNotificationsProvider = Provider<LocalNotifications>((ref) {
  final bus = ref.watch(notificationTapBusProvider);
  final notifier = PluginLocalNotifications(onTapRoute: bus.emit);
  notifier.initialize();
  return notifier;
});
