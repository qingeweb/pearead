import 'dart:io';
import 'dart:typed_data';

import 'sync_transport.dart';

/// 本机目录传输：用于局域网同步服务把对端写入的 CRDT 槽位合并进本机数据，
/// 并把本机最新槽位暴露给同一 WiFi 下的其它设备。
final class LocalFolderTransport implements SyncTransport {
  LocalFolderTransport(this.root) : _dir = Directory(root);

  final String root;
  final Directory _dir;

  static final RegExp _namePattern = RegExp(r'^[A-Za-z0-9_.-]+\.(json|bin)$');

  File _file(String name) {
    checkSlotName(name);
    if (!_namePattern.hasMatch(name) || name.contains('..')) {
      throw const SyncFailure('同步文件名无效');
    }
    return File('${_dir.path}${Platform.pathSeparator}$name');
  }

  @override
  Future<void> prepare() async {
    await _dir.create(recursive: true);
  }

  @override
  Future<List<String>> list() async {
    if (!await _dir.exists()) return const [];
    final names = <String>[];
    await for (final entity in _dir.list()) {
      if (entity is File && _namePattern.hasMatch(entity.uri.pathSegments.last)) {
        names.add(entity.uri.pathSegments.last);
      }
    }
    names.sort();
    return names;
  }

  @override
  Future<Uint8List?> read(String name) async {
    final file = _file(name);
    if (!await file.exists()) return null;
    return file.readAsBytes();
  }

  @override
  Future<void> write(String name, Uint8List bytes) async {
    await prepare();
    final file = _file(name);
    final tmp = File('${file.path}.tmp');
    await tmp.writeAsBytes(bytes, flush: true);
    if (await file.exists()) await file.delete();
    await tmp.rename(file.path);
  }

  @override
  Future<bool> confirmedWrite(String name, Uint8List bytes) async {
    await write(name, bytes);
    return true;
  }

  @override
  Future<Map<String, DateTime>> updatedAt() async {
    final out = <String, DateTime>{};
    if (!await _dir.exists()) return out;
    await for (final entity in _dir.list()) {
      if (entity is File && _namePattern.hasMatch(entity.uri.pathSegments.last)) {
        out[entity.uri.pathSegments.last] = (await entity.stat()).modified.toUtc();
      }
    }
    return out;
  }

  @override
  Future<Map<String, String>> fingerprints() async {
    final out = <String, String>{};
    final times = await updatedAt();
    for (final entry in times.entries) {
      out[entry.key] = '${entry.value.microsecondsSinceEpoch}';
    }
    return out;
  }

  @override
  Future<void> delete(String name) async {
    final file = _file(name);
    if (await file.exists()) await file.delete();
  }

  @override
  void close() {}
}
