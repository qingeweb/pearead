import 'dart:convert';
import 'dart:io' as io;
import 'dart:typed_data';
import 'package:crypto/crypto.dart';

/// Deterministic JSON is shared by integrity checks and local change detection.
///
/// 直接在 StringBuffer 上输出规范 JSON，不再递归构造整棵排序后的中间
/// Map/List 树再交给 jsonEncode。低配机（如 RK3566）上整份 CRDT 文档往往
/// 数 MB，每轮同步会调用十余次；省掉中间对象分配可把序列化耗时压低数倍，
/// 输出与 `jsonEncode(_sorted(value))` 逐字节一致。
String syncJson(Object? value) {
  final buffer = StringBuffer();
  _writeCanonicalJson(value, buffer);
  return buffer.toString();
}

/// 直接输出与 `syncJson(document.toJson())` 逐字节一致的规范文档 JSON，
/// 不构造整棵 `toJson()` 中间 Map/List 树。低配机每轮同步要序列化多份
/// 完整 CRDT 文档，省掉中间对象能显著降低峰值内存与 CPU 时间。
String syncDocumentJson(SyncDocument document) {
  final out = StringBuffer();
  out.write('{"records":{');
  final recordKeys = document.records.keys.toList()..sort();
  for (var i = 0; i < recordKeys.length; i++) {
    if (i > 0) out.write(',');
    final key = recordKeys[i];
    _writeJsonString(key, out);
    out.write(':[');
    final versions = document.records[key]!;
    for (var j = 0; j < versions.length; j++) {
      if (j > 0) out.write(',');
      final v = versions[j];
      out.write('{"actor":');
      _writeJsonString(v.actor, out);
      out.write(',"counter":');
      out.write(v.counter);
      out.write(',"seen":');
      _writeCanonicalJson(v.seen, out);
      out.write(',"value":');
      _writeCanonicalJson(v.value, out);
      out.write(',"wall":');
      out.write(v.wall);
      out.write('}');
    }
    out.write(']');
  }
  out.write('},"vector":');
  _writeCanonicalJson(document.vector, out);
  out.write('}');
  return out.toString();
}

void _writeCanonicalJson(Object? value, StringBuffer out) {
  if (value == null) {
    out.write('null');
  } else if (value is String) {
    _writeJsonString(value, out);
  } else if (value is num || value is bool) {
    out.write(jsonEncode(value));
  } else if (value is Map) {
    final keys = value.keys.map((e) => e.toString()).toList()..sort();
    out.write('{');
    for (var i = 0; i < keys.length; i++) {
      if (i > 0) out.write(',');
      _writeJsonString(keys[i], out);
      out.write(':');
      _writeCanonicalJson(value[keys[i]], out);
    }
    out.write('}');
  } else if (value is List) {
    out.write('[');
    for (var i = 0; i < value.length; i++) {
      if (i > 0) out.write(',');
      _writeCanonicalJson(value[i], out);
    }
    out.write(']');
  } else {
    // 交给 jsonEncode 抛出与原先一致的 JsonUnsupportedObjectError。
    out.write(jsonEncode(value));
  }
}

void _writeJsonString(String s, StringBuffer out) {
  out.write('"');
  var start = 0;
  for (var i = 0; i < s.length; i++) {
    final code = s.codeUnitAt(i);
    if (code == 0x22 || code == 0x5c || code < 0x20) {
      if (i > start) out.write(s.substring(start, i));
      out.write(switch (code) {
        0x22 => r'\"',
        0x5c => r'\\',
        0x08 => r'\b',
        0x0c => r'\f',
        0x0a => r'\n',
        0x0d => r'\r',
        0x09 => r'\t',
        _ => '\\u${code.toRadixString(16).padLeft(4, '0')}',
      });
      start = i + 1;
    }
  }
  if (start < s.length) out.write(s.substring(start));
  out.write('"');
}

/// 同步记录的"业务时间"——冲突裁决 [SyncDocument.visible] 所用的 wall。
///
/// 阅读进度用 time、书架用 addedAt、已看剧集用 at。它代表"内容真正发生的
/// 时刻"，必须让本机捕获与云端导入共用同一套取值，否则后点同步的设备会
/// 用 [DateTime.now] 盖掉云端较早的真实进度，导致阅读进度倒退。
/// 没有业务时间的记录（删除 tombstone、设置等）返回 null，由调用方回退。
int? syncBusinessWall(Map<String, dynamic>? value) {
  final raw = value?['time'] ?? value?['addedAt'] ?? value?['at'];
  return raw is num ? raw.toInt() : null;
}

/// 从槽位原文切出 body 规范 JSON 与外层 sha256。
/// 返回 null 时由 [SyncSlot.decode] 回退到通用解析路径。
({String bodyJson, String digest})? _splitSlotOuter(String text) {
  const prefix = '{"body":';
  const suffix = ',"sha256":"';
  if (!text.startsWith(prefix) || !text.endsWith('"}')) return null;
  final tail = text.lastIndexOf(suffix);
  if (tail < prefix.length) return null;
  final digest = text.substring(tail + suffix.length, text.length - 2);
  if (digest.length != 64) return null;
  for (final code in digest.codeUnits) {
    final ok = (code >= 48 && code <= 57) ||
        (code >= 97 && code <= 102) ||
        (code >= 65 && code <= 70);
    if (!ok) return null;
  }
  return (bodyJson: text.substring(prefix.length, tail), digest: digest);
}

const syncMaxBytes = 32 * 1024 * 1024;

/// 同步目录里的人类可读清单文件名（仅展示，不参与 CRDT）。
const readableIndexFileName = '梨子阅读-设备与备份时间.txt';

final syncActorPattern = RegExp(r'^[a-f0-9]{32}$');
final syncSlotPattern = RegExp(r'^([a-f0-9]{32})\.([ab])\.json$');

class SyncVersion {
  SyncVersion(this.actor, this.counter, this.wall, this.seen, this.value);
  final String actor;
  final int counter, wall;
  final Map<String, int> seen;
  final Map<String, dynamic>? value;
  String get dot => '$actor:$counter';
  bool observes(SyncVersion other) => (seen[other.actor] ?? 0) >= other.counter;
  Map<String, dynamic> toJson() => {
    'actor': actor,
    'counter': counter,
    'wall': wall,
    'seen': seen,
    'value': value,
  };
  factory SyncVersion.fromJson(Map<String, dynamic> raw) {
    final actor = raw['actor'];
    final counter = raw['counter'], wall = raw['wall'];
    if (actor is! String ||
        !syncActorPattern.hasMatch(actor) ||
        counter is! int ||
        counter < 1 ||
        counter > 9007199254740991 ||
        wall is! int ||
        wall < 0 ||
        wall > 8640000000000000) {
      throw const FormatException('同步记录版本无效');
    }
    final seen = _vector(raw['seen']);
    if ((seen[actor] ?? 0) >= counter) {
      throw const FormatException('同步记录因果版本无效');
    }
    final value = raw['value'];
    if (value != null && value is! Map) {
      throw const FormatException('同步记录内容无效');
    }
    return SyncVersion(
      actor,
      counter,
      wall,
      seen,
      value == null ? null : Map<String, dynamic>.from(value as Map),
    );
  }
}

Map<String, int> _vector(Object? raw) {
  if (raw is! Map || raw.length > 512) {
    throw const FormatException('同步设备版本无效或设备过多');
  }
  final result = <String, int>{};
  for (final e in raw.entries) {
    if (e.key is! String ||
        !syncActorPattern.hasMatch(e.key as String) ||
        e.value is! int ||
        (e.value as int) < 0 ||
        (e.value as int) > 9007199254740991) {
      throw const FormatException('同步设备版本无效');
    }
    result[e.key as String] = e.value as int;
  }
  return result;
}

/// A causal multi-value register per entity. Concurrent deletes win over adds;
/// an explicit re-add after observing the deletion causally supersedes it.
/// Keep concurrent versions: discarding the apparent loser breaks associativity.
class SyncDocument {
  SyncDocument({
    Map<String, int>? vector,
    Map<String, List<SyncVersion>>? records,
  }) : vector = vector ?? {},
       records = records ?? {};
  final Map<String, int> vector;
  final Map<String, List<SyncVersion>> records;

  Map<String, Map<String, dynamic>> get visible => {
    for (final e in records.entries) e.key: ?_selected(e.value),
  };
  static Map<String, dynamic>? _selected(List<SyncVersion> versions) {
    if (versions.any((v) => v.value == null)) return null;
    final sorted = [...versions]
      ..sort((a, b) {
        final time = a.wall.compareTo(b.wall);
        return time != 0 ? time : a.dot.compareTo(b.dot);
      });
    return sorted.isEmpty ? null : sorted.last.value;
  }

  void change(
    String key,
    Map<String, dynamic>? value, {
    required String actor,
    required int wall,
  }) {
    if (!syncActorPattern.hasMatch(actor)) throw ArgumentError('actor');
    if ((!vector.containsKey(actor) && vector.length >= 512) ||
        (vector[actor] ?? 0) >= 9007199254740991) {
      throw const FormatException('同步设备数量或版本超过限制');
    }
    final context = Map<String, int>.from(vector);
    final next = (vector[actor] ?? 0) + 1;
    records[key] = [SyncVersion(actor, next, wall, context, value)];
    vector[actor] = next;
  }

  /// [lenient] 用于云端历史遗留的同一 dot(actor:counter) 不同内容冲突：
  /// 旧版本重复写序列可能留下两个同 dot 版本，严格合并会中断同步。
  /// 容错模式按 wall 较大者确定性择一（wall 相同再按 JSON 字典序），
  /// 与lite版 Crdt.Document.mergeLenient 保持同一规则。
  void merge(SyncDocument other, {bool lenient = false}) {
    final nextVector = Map<String, int>.from(vector);
    final nextRecords = Map<String, List<SyncVersion>>.from(records);
    for (final e in other.vector.entries) {
      if (e.value > (nextVector[e.key] ?? 0)) nextVector[e.key] = e.value;
    }
    if (nextVector.length > 512 ||
        {...records.keys, ...other.records.keys}.length > 400000) {
      throw const FormatException('同步设备或记录数量超过限制');
    }
    for (final e in other.records.entries) {
      final all = <String, SyncVersion>{};
      for (final v in [...?records[e.key], ...e.value]) {
        final prior = all[v.dot];
        if (prior != null) {
          final a = syncJson(prior.toJson());
          final b = syncJson(v.toJson());
          if (a == b) continue;
          if (!lenient) {
            throw const FormatException('同一设备版本出现不同内容，请更换设备身份');
          }
          if (v.wall > prior.wall || (v.wall == prior.wall && b.compareTo(a) > 0)) {
            all[v.dot] = v;
          }
          continue;
        }
        all[v.dot] = v;
      }
      // v 被观察到 <=> 存在 candidate 满足 candidate.seen[v.actor] >= v.counter，
      // 等价于所有 candidate 的 seen 最大值 >= v.counter。用 O(N·seen) 替代 O(N²)，
      // 多端并发记录较多时明显更快。
      final maxSeen = <String, int>{};
      for (final v in all.values) {
        for (final entry in v.seen.entries) {
          final prev = maxSeen[entry.key] ?? 0;
          if (entry.value > prev) maxSeen[entry.key] = entry.value;
        }
      }
      final frontier =
          all.values
              .where((v) => (maxSeen[v.actor] ?? 0) < v.counter)
              .toList()
            ..sort((a, b) => a.dot.compareTo(b.dot));
      if (frontier.length > 256) {
        throw const FormatException('同步记录并发版本过多');
      }
      nextRecords[e.key] = frontier;
    }
    vector
      ..clear()
      ..addAll(nextVector);
    records
      ..clear()
      ..addAll(nextRecords);
  }

  /// 清理不再被任何记录引用的历史设备计数，避免反复重装累积的旧 actor
  /// 把 vector 撑爆（>64 会直接导致多端合并失败、槽位被跳过）。
  void pruneStaleActors(String keepActor) {
    final used = <String>{keepActor};
    for (final versions in records.values) {
      for (final v in versions) {
        used.add(v.actor);
        used.addAll(v.seen.keys);
      }
    }
    vector.removeWhere((key, _) => !used.contains(key));
  }

  Map<String, dynamic> toJson() => {
    'vector': vector,
    'records': {
      for (final e in records.entries)
        e.key: e.value.map((v) => v.toJson()).toList(),
    },
  };
  /// 浅拷贝：SyncVersion 与 seen 向量在合并中只读，直接复用列表即可，
  /// 避免低配机上每次同步都把整份 CRDT 文档 JSON 序列化再解析一遍。
  SyncDocument copy() => SyncDocument(
        vector: Map<String, int>.from(vector),
        records: {
          for (final e in records.entries)
            e.key: List<SyncVersion>.of(e.value),
        },
      );
  factory SyncDocument.fromJson(Map<String, dynamic> raw) {
    final vector = _vector(raw['vector']);
    final records = raw['records'];
    if (records is! Map || records.length > 150000) {
      throw const FormatException('同步记录数量无效');
    }
    final result = <String, List<SyncVersion>>{};
    for (final e in records.entries) {
      if (e.key is! String ||
          (e.key as String).length > 300 ||
          e.value is! List ||
          (e.value as List).isEmpty ||
          (e.value as List).length > 64) {
        throw const FormatException('同步记录格式无效');
      }
      final values = (e.value as List)
          .map((v) => SyncVersion.fromJson(Map<String, dynamic>.from(v as Map)))
          .toList();
      for (final v in values) {
        if ((vector[v.actor] ?? 0) < v.counter ||
            v.seen.entries.any((e) => (vector[e.key] ?? 0) < e.value)) {
          throw const FormatException('同步记录缺少因果上下文');
        }
      }
      final dots = values.map((v) => v.dot).toSet();
      final maxSeen = <String, int>{};
      for (final v in values) {
        for (final entry in v.seen.entries) {
          final prev = maxSeen[entry.key] ?? 0;
          if (entry.value > prev) maxSeen[entry.key] = entry.value;
        }
      }
      if (dots.length != values.length ||
          values.any((v) => (maxSeen[v.actor] ?? 0) >= v.counter)) {
        throw const FormatException('同步记录因果前沿无效');
      }
      result[e.key as String] = values;
    }
    return SyncDocument(vector: vector, records: result);
  }
}

class SyncSlot {
  SyncSlot(this.device, this.sequence, this.document);
  final String device;
  final int sequence;
  final SyncDocument document;
  String get filename => '$device.${sequence.isEven ? 'a' : 'b'}.json';
  /// 生成与 `syncJson(body)` 逐字节一致的规范 body JSON。
  /// 传入已算好的 [documentJson] 可与指纹计算复用同一次全文档序列化。
  String canonicalBodyJson([String? documentJson]) {
    final docJson = documentJson ?? syncDocumentJson(document);
    return '{"device":${syncJson(device)},"document":$docJson,'
        '"format":"pearead.multi-device-sync","sequence":$sequence,"version":1}';
  }

  Uint8List encode({String? documentJson}) {
    // 外层固定为 {"body":...,"sha256":...}，与 syncJson 的键排序结果逐字节一致。
    final bodyJson = canonicalBodyJson(documentJson);
    final digest = sha256.convert(utf8.encode(bodyJson)).toString();
    final raw = utf8.encode('{"body":$bodyJson,"sha256":"$digest"}');
    if (raw.length > syncMaxBytes) {
      throw const FormatException('同步快照超过32MB，已保留本地记录');
    }
    // gzip 文件头 1f 8b 作为格式标识：旧明文快照可直接读取，新端两种都兼容。
    // 低配 RK3566 上 level 3 比默认 level 6 压缩快约 2.4 倍，体积仅多约 1%，
    // 且压缩级别不影响双端解压兼容性。
    final compressed = io.GZipCodec(level: 3).encode(raw);
    return compressed.length < raw.length
        ? Uint8List.fromList(compressed)
        : Uint8List.fromList(raw);
  }

  factory SyncSlot.decode(Uint8List bytes, String filename) {
    if (bytes.length > syncMaxBytes) throw const FormatException('同步文件过大');
    final isGzip = bytes.length >= 2 && bytes[0] == 0x1f && bytes[1] == 0x8b;
    final plain = isGzip ? io.gzip.decode(bytes) : bytes;
    if (plain.length > syncMaxBytes) {
      throw const FormatException('同步文件过大');
    }
    final text = utf8.decode(plain);
    // 槽位外层固定为 {"body":<规范 body>,"sha256":"<64位十六进制>"}。
    // 直接切出 body 原文做 sha256 校验，避免为了重算哈希把整份 CRDT
    // 文档再排序序列化一遍（低配机 decode 阶段的主要耗时点）。
    final split = _splitSlotOuter(text);
    final Map<String, dynamic> body;
    if (split != null) {
      final digest = sha256.convert(utf8.encode(split.bodyJson)).toString();
      if (digest != split.digest) {
        throw const FormatException('同步文件校验失败，可能尚未写完');
      }
      final parsed = jsonDecode(split.bodyJson);
      if (parsed is! Map) throw const FormatException('同步文件格式不兼容');
      body = Map<String, dynamic>.from(parsed);
    } else {
      // 兼容任何非固定外层排布的旧槽位。
      final outer = jsonDecode(text) as Map;
      final candidate = Map<String, dynamic>.from(outer['body'] as Map);
      if (sha256.convert(utf8.encode(syncJson(candidate))).toString() !=
          outer['sha256']) {
        throw const FormatException('同步文件校验失败，可能尚未写完');
      }
      body = candidate;
    }
    final device = body['device'], sequence = body['sequence'];
    if (body['format'] != 'pearead.multi-device-sync' ||
        body['version'] != 1 ||
        device is! String ||
        !syncActorPattern.hasMatch(device) ||
        sequence is! int ||
        sequence < 1 ||
        sequence > 9007199254740991) {
      throw const FormatException('同步文件格式不兼容');
    }
    final slot = SyncSlot(
      device,
      sequence,
      SyncDocument.fromJson(Map<String, dynamic>.from(body['document'] as Map)),
    );
    if (filename != slot.filename) throw const FormatException('同步文件身份不匹配');
    return slot;
  }
}
