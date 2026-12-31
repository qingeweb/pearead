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
///
/// 指纹与槽位编码复用同一次全文档规范 JSON 序列化：旧实现先后调用
/// `syncJson(document.toJson())` 与 `outgoing.encode()`，对数 MB 的 CRDT
/// 文档等于把最贵的排序序列化做了两遍。
({SyncDocument merged, SyncSnapshot snapshot, SyncSlot outgoing,
  String fingerprint, Uint8List bytes, int sequence}) prepareSyncPublish(
  SyncDocument local,
  List<SyncSlot> slots,
  String actor,
  int sequence,
) {
  final merged = local.copy();
  for (final slot in slots) {
    merged.merge(slot.document, lenient: true);
  }
  merged.pruneStaleActors(actor);
  var next = sequence;
  for (final slot in slots) {
    if (slot.device == actor && slot.sequence > next) next = slot.sequence;
  }
  // merged 之后只读，outgoing 与本机 _document 共享同一份文档即可，
  // 省掉低配机上对整份 CRDT 的又一次全量拷贝。
  final outgoing = SyncSlot(actor, next + 1, merged);
  final documentJson = syncDocumentJson(merged);
  final fingerprint = sha256.convert(utf8.encode(documentJson)).toString();
  return (
    merged: merged,
    snapshot: SyncSnapshot.fromDocument(merged),
    outgoing: outgoing,
    fingerprint: fingerprint,
    bytes: outgoing.encode(documentJson: documentJson),
    sequence: next,
  );
}

/// 轻量比较两份 CRDT 文档是否一致，避免在主线程对整份文档做两次
/// `syncJson(toJson())` 规范序列化（阅读/同步时可直接导致界面卡顿）。
bool sameSyncDocument(SyncDocument a, SyncDocument b) {
  if (identical(a, b)) return true;
  if (a.vector.length != b.vector.length ||
      a.records.length != b.records.length) {
    return false;
  }
  for (final e in a.vector.entries) {
    if (b.vector[e.key] != e.value) return false;
  }
  for (final e in a.records.entries) {
    final other = b.records[e.key];
    if (other == null || other.length != e.value.length) return false;
    for (var i = 0; i < e.value.length; i++) {
      final x = e.value[i], y = other[i];
      if (x.dot != y.dot ||
          x.wall != y.wall ||
          syncJson(x.value) != syncJson(y.value)) {
        return false;
      }
    }
  }
  return true;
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

String encodeBaselineValues(Map<String, dynamic> values) =>
    syncJson(values);

({String? documentJson, String? baselineJson}) encodeProfileStrings(
  PreparedSyncProfile prepared, {
  required bool needDocument,
  required bool needBaseline,
}) => (
  documentJson: needDocument ? syncDocumentJson(prepared.document) : null,
  baselineJson: needBaseline ? encodeBaselineValues(prepared.baseline.values) : null,
);

String encodePreparedProfile(
  PreparedSyncProfile prepared, {
  required bool includeUpstream,
  String? documentJson,
  String? baselineJson,
}) {
  final out = StringBuffer('{"actor":${syncJson(prepared.actor)},'
      '"sequence":${prepared.sequence},'
      '"published":${syncJson(prepared.published)},'
      '"document":${documentJson ?? syncDocumentJson(prepared.document)},'
      '"baseline":${baselineJson ?? syncJson(prepared.baseline.values)},'
      '"lastSuccess":${prepared.lastSuccess?.millisecondsSinceEpoch},');
  if (includeUpstream) out.write('"upstreamEstablished":true,');
  if (prepared.pending != null) out.write('"pending":${syncJson(prepared.pending)},');
  out.write('"slotFingerprints":${syncJson(prepared.slotFingerprints)}}');
  return out.toString();
}

SyncSnapshot snapshotFromBackup(LibraryBackup backup) =>
    SyncSnapshot.fromBackup(backup);

String _decodeFailureReason(String name, Uint8List bytes, Object e) {
  final magic = bytes.length >= 2
      ? '${bytes[0].toRadixString(16).padLeft(2, '0')}'
          '${bytes[1].toRadixString(16).padLeft(2, '0')}'
      : '-';
  final detail = '$e'.replaceAll('\n', ' ');
  // 旧协议残留槽（如 fqapp.multi-device-sync）内容完整但格式不兼容，
  // 重新下载不会改变结果，单独标记以便跳过重试并从云端清理。
  final incompatible = e is FormatException &&
      detail.contains('同步文件格式不兼容');
  return '${incompatible ? 'incompatible:' : ''}'
      '${e.runtimeType}: '
      '${detail.length > 200 ? detail.substring(0, 200) : detail} '
      '(bytes=${bytes.length}, magic=$magic)';
}

/// 解压解码 + CRDT 合并 + 指纹/快照/槽位编码一次在后台 worker 内完成。
///
/// 旧实现先让 worker 解码 3 份完整 CRDT 文档回传主线程，再连同本地文档
/// 一起发回 worker 合并；每次跨 isolate 传递都要深拷贝数 MB 的对象图，
/// 低配 RK3566 上仅这一项就能拖慢数十秒并推高内存峰值。融合后跨 isolate
/// 只传压缩后的原始字节（几百 KB）与最终合并结果，且每份槽位解码后即可回收。
({SyncDocument merged, SyncSnapshot snapshot, SyncSlot outgoing,
  String fingerprint, Uint8List bytes, int sequence,
  String documentJson, String? baselineJson,
  Map<String, String> reasons}) decodeMergePublish(
  SyncDocument local,
  List<String> ordered,
  Map<String, Uint8List?> raw,
  String actor,
  int sequence, {
  Map<String, dynamic>? baselineValues,
}) {
  final merged = local.copy();
  final reasons = <String, String>{};
  final seenSequence = <String, int>{};
  for (final name in ordered) {
    final bytes = raw[name];
    if (bytes == null) {
      reasons[name] = 'empty';
      continue;
    }
    try {
      final slot = SyncSlot.decode(bytes, name);
      final slotActor = name.substring(0, 32);
      if ((seenSequence[slotActor] ?? 0) >= slot.sequence) continue;
      merged.merge(slot.document, lenient: true);
      seenSequence[slotActor] = slot.sequence;
      if (slot.device == actor && slot.sequence > sequence) {
        sequence = slot.sequence;
      }
    } catch (e) {
      reasons[name] = _decodeFailureReason(name, bytes, e);
    }
  }
  merged.pruneStaleActors(actor);
  final outgoing = SyncSlot(actor, sequence + 1, merged);
  final documentJson = syncDocumentJson(merged);
  final fingerprint = sha256.convert(utf8.encode(documentJson)).toString();
  return (
    merged: merged,
    snapshot: SyncSnapshot.fromDocument(merged),
    outgoing: outgoing,
    fingerprint: fingerprint,
    bytes: outgoing.encode(documentJson: documentJson),
    sequence: sequence,
    documentJson: documentJson,
    baselineJson:
        baselineValues == null ? null : encodeBaselineValues(baselineValues),
    reasons: reasons,
  );
}

/// 仅把重试下载成功的新槽合并进上一轮结果，避免低配机为 1~2 个补下槽
/// 重新解压、解码、合并并序列化全部旧槽（小方糕日志中该段可达 30~40s）。
({SyncDocument merged, SyncSnapshot snapshot, SyncSlot outgoing,
  String fingerprint, Uint8List bytes, int sequence,
  String documentJson, String? baselineJson,
  Map<String, String> reasons}) mergeAdditionalSlots(
  SyncDocument base,
  List<String> ordered,
  Map<String, Uint8List?> raw,
  String actor,
  int sequence, {
  Map<String, dynamic>? baselineValues,
}) {
  final merged = base.copy();
  final reasons = <String, String>{};
  final seenSequence = <String, int>{};
  for (final name in ordered) {
    final bytes = raw[name];
    if (bytes == null) {
      reasons[name] = 'empty';
      continue;
    }
    try {
      final slot = SyncSlot.decode(bytes, name);
      final slotActor = name.substring(0, 32);
      if ((seenSequence[slotActor] ?? 0) >= slot.sequence) continue;
      merged.merge(slot.document, lenient: true);
      seenSequence[slotActor] = slot.sequence;
      if (slot.device == actor && slot.sequence > sequence) {
        sequence = slot.sequence;
      }
    } catch (e) {
      reasons[name] = _decodeFailureReason(name, bytes, e);
    }
  }
  merged.pruneStaleActors(actor);
  final outgoing = SyncSlot(actor, sequence + 1, merged);
  final documentJson = syncDocumentJson(merged);
  final fingerprint = sha256.convert(utf8.encode(documentJson)).toString();
  return (
    merged: merged,
    snapshot: SyncSnapshot.fromDocument(merged),
    outgoing: outgoing,
    fingerprint: fingerprint,
    bytes: outgoing.encode(documentJson: documentJson),
    sequence: sequence,
    documentJson: documentJson,
    baselineJson:
        baselineValues == null ? null : encodeBaselineValues(baselineValues),
    reasons: reasons,
  );
}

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
      reasons[name] = _decodeFailureReason(name, bytes, e);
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
    syncDocumentJson(document);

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
