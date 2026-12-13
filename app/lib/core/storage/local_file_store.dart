import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:path_provider/path_provider.dart';

/// Small text store in the user's app-data folder.
///
/// It keeps settings and (in debug builds) the session token out of the
/// keychain, so the app never asks for the login password while you develop.
class LocalFileStore {
  LocalFileStore({String? directory}) : _directoryOverride = directory;

  final String? _directoryOverride;

  /// Folder for desktop platforms, read from the environment.
  static String? defaultDirectory() {
    if (Platform.isMacOS) {
      final home = Platform.environment['HOME'];
      return home == null
          ? null
          : '$home/Library/Application Support/ProManage';
    }
    if (Platform.isWindows) {
      final appData = Platform.environment['APPDATA'];
      return appData == null ? null : '$appData\\ProManage';
    }
    if (Platform.isLinux) {
      final xdg = Platform.environment['XDG_CONFIG_HOME'];
      if (xdg != null) return '$xdg/promanage';
      final home = Platform.environment['HOME'];
      return home == null ? null : '$home/.config/promanage';
    }
    return null;
  }

  /// Phones and tablets have no `HOME`, so they use the folder the app
  /// package owns.
  Future<String?> _baseDirectory() async {
    if (_directoryOverride != null) return _directoryOverride;
    if (Platform.isAndroid || Platform.isIOS) {
      try {
        final dir = await getApplicationSupportDirectory();
        return dir.path;
      } catch (error) {
        debugPrint('Could not find the app data folder: $error');
        return null;
      }
    }
    return defaultDirectory();
  }

  Future<File?> _file(String name) async {
    final base = await _baseDirectory();
    if (base == null) return null;
    try {
      final dir = Directory(base);
      if (!await dir.exists()) {
        await dir.create(recursive: true);
      }
      return File('${dir.path}/$name');
    } catch (_) {
      return null;
    }
  }

  Future<String?> read(String name) async {
    final file = await _file(name);
    if (file == null) return null;
    try {
      if (!await file.exists()) return null;
      return await file.readAsString();
    } catch (_) {
      return null;
    }
  }

  Future<void> write(String name, String value) async {
    final file = await _file(name);
    if (file == null) return;
    try {
      await file.writeAsString(value, flush: true);
    } catch (_) {
      // The app keeps the value in memory for this run.
    }
  }

  Future<void> delete(String name) async {
    final file = await _file(name);
    if (file == null) return;
    try {
      if (await file.exists()) await file.delete();
    } catch (_) {
      // Nothing to delete.
    }
  }
}
