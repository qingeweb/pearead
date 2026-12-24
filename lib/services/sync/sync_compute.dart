import 'dart:convert';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';

import '../../models/library_backup.dart';
import 'sync_document.dart';
import 'sync_snapshot.dart';

/// 同步配置在本地 Hive 里的完整解析结果。
typedef PreparedSyncProfile = ({
  String actor,
  SyncDocument document,
  SyncSnapshot baseline,
  int sequence,
  String published,
  DateTime? lastSuccess,
  bool upstreamEstablished,
  Map<String, dynamic>? pending,
  Map<String, String> slotFingerprints,
});

/// 合并 + 指纹 + 槽位编码整段放进后台计算，低配机上不阻塞 UI 线程。
({SyncDocument merged, SyncSlot outgoing, String fingerprint,
  Uint8List bytes, int sequence}) prepareSyncPublish(
  SyncDocument local,
  List<SyncSlot> slots,
  String actor,
  int sequence,
) {
  final merged = local.copy();
  for (final slot in slots) {
    merged.merge(slot.document, lenient: true);
  }
  var next = sequence;
  for (final slot in slots) {
    if (slot.device == actor && slot.sequence > next) next = slot.sequence;
  }
  final outgoing = SyncSlot(actor, next + 1, merged.copy());
  final fingerprint = sha256
      .convert(utf8.encode(syncJson(outgoing.document.toJson())))
      .toString();
  return (
    merged: merged,
    outgoing: outgoing,
    fingerprint: fingerprint,
    bytes: outgoing.encode(),
    sequence: next,
  );
}

/// 对本地持久化的同步状态做完整校验与归一化（必须在后台执行：
/// 2MB+ 的 CRDT 文档解码 + 4 次规范 JSON 序列化在低配机上可达数秒）。
PreparedSyncProfile? readProfileState(Object? raw, String errorMessage) {
  if (raw == null) return null;
  if (raw is! String) {
    throw FormatException(errorMessage);
  }
  final decoded = jsonDecode(raw);
  if (decoded is! Map) {
    throw FormatException(errorMessage);
  }
  final saved = Map<String, dynamic>.from(decoded);
  final actor = saved['actor'];
  if (actor is! String || !syncActorPattern.hasMatch(actor)) {
    throw const FormatException('设备身份无效');
  }
  final document = saved['document'];
  if (document is! Map) {
    throw FormatException(errorMessage);
  }
  final normalizedBaseline = readValidatedSnapshot(
    saved['baseline'],
    errorMessage,
  );
  final sequence = saved['sequence'];
  final published = saved['published'];
  if (sequence is! int ||
      sequence < 0 ||
      sequence > 9007199254740991 ||
      published is! String) {
    throw FormatException(errorMessage);
  }
  final timestamp = saved['lastSuccess'];
  if (timestamp != null &&
      (timestamp is! int ||
          timestamp < -8640000000000000 ||
          timestamp > 8640000000000000)) {
    throw const FormatException('同步记录时间无效');
  }
  final savedPending = saved['pending'];
  final normalizedPending = savedPending == null
      ? null
      : readValidatedSnapshot(savedPending, '同步记录待提交状态损坏');
  final parsedDocument = SyncDocument.fromJson(
    Map<String, dynamic>.from(document),
  );
  final documentSnapshot = SyncSnapshot.fromDocument(parsedDocument);
  if (syncJson(documentSnapshot.values) != syncJson(parsedDocument.visible)) {
    throw const FormatException('同步记录来源或内容无效');
  }
  return (
    actor: actor,
    document: parsedDocument,
    baseline: normalizedBaseline,
    sequence: sequence,
    published: published,
    lastSuccess: timestamp == null
        ? null
        : DateTime.fromMillisecondsSinceEpoch(timestamp),
    upstreamEstablished: saved['upstreamEstablished'] == true,
    pending: normalizedPending == null
        ? null
        : Map<String, dynamic>.from(normalizedPending.values),
    slotFingerprints: saved['slotFingerprints'] is Map
        ? Map<String, String>.from(
            (saved['slotFingerprints'] as Map).map(
              (key, value) => MapEntry(key.toString(), value.toString()),
            ),
          )
        : const {},
  );
}

SyncSnapshot readValidatedSnapshot(Object? raw, String errorMessage) {
  if (raw is! Map) {
    throw FormatException(errorMessage);
  }
  final values = <String, Map<String, dynamic>>{};
  for (final entry in raw.entries) {
    if (entry.key is! String || entry.value is! Map) {
      throw FormatException(errorMessage);
    }
    values[entry.key as String] = Map<String, dynamic>.from(
      entry.value as Map,
    );
  }
  final snapshot = SyncSnapshot(values);
  for (final entry in snapshot.values.entries) {
    SyncSnapshot.validateKey(entry.key, entry.value);
  }
  final normalized = SyncSnapshot.fromBackup(snapshot.toBackup());
  if (syncJson(normalized.values) != syncJson(snapshot.values)) {
    throw FormatException(errorMessage);
  }
  return normalized;
}

String encodePreparedProfile(
  PreparedSyncProfile prepared, {
  required bool includeUpstream,
}) => jsonEncode({
  'actor': prepared.actor,
  'sequence': prepared.sequence,
  'published': prepared.published,
  'document': prepared.document.toJson(),
  'baseline': prepared.baseline.values,
  'lastSuccess': prepared.lastSuccess?.millisecondsSinceEpoch,
  if (includeUpstream) 'upstreamEstablished': prepared.upstreamEstablished,
  'pending': ?prepared.pending,
  'slotFingerprints': prepared.slotFingerprints,
});

SyncSnapshot snapshotFromBackup(LibraryBackup backup) =>
    SyncSnapshot.fromBackup(backup);

({Map<String, SyncSlot> slots, Set<String> failed, Map<String, String> reasons})
    decodeSlots(
  List<String> ordered,
  Map<String, Uint8List?> raw,
) {
  final slots = <String, SyncSlot>{};
  final reasons = <String, String>{};
  for (final name in ordered) {
    final actor = name.substring(0, 32);
    final bytes = raw[name];
    if (bytes == null) {
      reasons[name] = 'empty';
      continue;
    }
    try {
      final slot = SyncSlot.decode(bytes, name);
      if ((slots[actor]?.sequence ?? 0) < slot.sequence) slots[actor] = slot;
    } catch (e) {
      final magic = bytes.length >= 2
          ? '${bytes[0].toRadixString(16).padLeft(2, '0')}'
              '${bytes[1].toRadixString(16).padLeft(2, '0')}'
          : '-';
      final detail = '$e'.replaceAll('\n', ' ');
      // 旧协议残留槽（如 fqapp.multi-device-sync）内容完整但格式不兼容，
      // 重新下载不会改变结果，单独标记以便跳过重试并从云端清理。
      final incompatible = e is FormatException &&
          detail.contains('同步文件格式不兼容');
      reasons[name] = '${incompatible ? 'incompatible:' : ''}'
          '${e.runtimeType}: '
          '${detail.length > 200 ? detail.substring(0, 200) : detail} '
          '(bytes=${bytes.length}, magic=$magic)';
    }
  }
  final failed = <String>{};
  for (final name in reasons.keys) {
    final actor = name.substring(0, 32);
    if (!slots.containsKey(actor)) failed.add(actor);
  }
  return (slots: slots, failed: failed, reasons: reasons);
}

String documentVersion(SyncDocument document) =>
    syncJson(document.toJson());

({SyncDocument document, SyncSnapshot snapshot}) reconcileWebDav(
  SyncDocument merged,
  SyncDocument local,
) {
  merged.merge(local, lenient: true);
  return (document: merged, snapshot: SyncSnapshot.fromDocument(merged));
}

/// Null means the merged records are already present in local storage.
LibraryBackup? prepareMergedApply(
  SyncSnapshot desired,
  SyncSnapshot baseline,
) {
  if (syncJson(desired.values) == syncJson(baseline.values)) return null;
  // lite版旧版本写回的 h|book| 可能缺少 chapterId / positionVersion；
  // 主程序阅读器在 chapterId 不匹配时会强制回到本章第一页。
  // 用本设备 baseline 的定位锚点补回缺失字段，避免同步后进度回退到章首。
  final patched = <String, Map<String, dynamic>>{...desired.values};
  for (final entry in patched.entries) {
    if (!entry.key.startsWith('h|book|')) continue;
    final value = entry.value;
    final base = baseline.values[entry.key];
    if (value['chapterId'] == null && base?['chapterId'] is String) {
      patched[entry.key] = {
        ...value,
        'chapterId': base!['chapterId'],
        if (value['positionVersion'] == null && base['positionVersion'] != null)
          'positionVersion': base['positionVersion'],
      };
    }
  }
  return SyncSnapshot(patched).toBackup();
}

({SyncSnapshot current, Map<String, Map<String, dynamic>?> changes})
    diffLocalCapture(
  SyncSnapshot current,
  SyncSnapshot baseline,
  Map<String, dynamic>? pending,
) {
  final previous = Map<String, Map<String, dynamic>>.of(baseline.values);
  if (pending != null) {
    for (final key in {...previous.keys, ...pending.keys}) {
      if (syncJson(current.values[key]) == syncJson(pending[key])) {
        final value = pending[key];
        if (value == null) {
          previous.remove(key);
        } else {
          previous[key] = Map<String, dynamic>.from(value as Map);
        }
      }
    }
  }
  return (
    current: current,
    changes: <String, Map<String, dynamic>?>{
      for (final key in {...current.values.keys, ...previous.keys})
        if (syncJson(current.values[key]) != syncJson(previous[key]))
          key: current.values[key],
    },
  );
}
