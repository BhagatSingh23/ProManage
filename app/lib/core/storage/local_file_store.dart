import 'dart:io';

/// Small text store in the user's app-data folder.
///
/// It keeps settings and (in debug builds) the session token out of the macOS
/// keychain, so the app never asks for the login password while you develop.
class LocalFileStore {
  LocalFileStore({String? directory}) : _directoryOverride = directory;

  final String? _directoryOverride;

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
    final xdg = Platform.environment['XDG_CONFIG_HOME'];
    if (xdg != null) return '$xdg/promanage';
    final home = Platform.environment['HOME'];
    return home == null ? null : '$home/.config/promanage';
  }

  Future<File?> _file(String name) async {
    final base = _directoryOverride ?? defaultDirectory();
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
