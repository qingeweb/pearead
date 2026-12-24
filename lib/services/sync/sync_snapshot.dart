import 'dart:convert';
import 'dart:typed_data';

import 'package:crypto/crypto.dart';

import '../../models/backup_extras.dart';
import '../../models/library_backup.dart';
import '../../models/reader_marks_backup.dart';
import '../../models/shelf_identity.dart';
import '../../models/text_replacement_rule.dart';
import '../reader_bookmark_store.dart';
import '../reader_underline_store.dart';
import '../shelf_group_store.dart';
import 'sync_document.dart';

class SyncSnapshot {
  SyncSnapshot(this.values);
  final Map<String, Map<String, dynamic>> values;

  static const _hex64 = r'^[0-9a-f]{64}$';
  static final _hex64Pattern = RegExp(_hex64);
  static final _idPattern = RegExp(r'^[a-zA-Z0-9_-]{1,128}$');
  static final _rtIdPattern = RegExp(r'^[a-zA-Z0-9_:/-]{1,160}$');
  static final _ruleOrPkgIdPattern = RegExp(r'^[a-zA-Z0-9_.:-]{1,128}$');
  static const _kinds = {'book', 'audio', 'video', 'manju', 'manga'};

  /// 主题与短剧入口不跨设备同步：墨水屏和手机/平板需各自独立设置。
  /// 本地备份与快照回滚仍保留主题，此处只过滤同步快照记录。
  static bool isExcludedSyncKey(String key) =>
      key.startsWith('th|') ||
      key.startsWith('thp|') ||
      key == 'st|drama_feature_enabled';

  // These snapshots merge the portable Fanqie records. The WebDAV exchange
  // preserves other sources in the shared backup.
  static bool _legacySource(Map<dynamic, dynamic> record) =>
      record['source'] == null || record['source'] == ShelfIdentity.fanqie;

  static String _hashKey(String rawKey) =>
      sha256.convert(utf8.encode(rawKey)).toString();

  factory SyncSnapshot.fromBackup(LibraryBackup backup) {
    final raw = backup.toJson();
    final values = <String, Map<String, dynamic>>{};

    for (final item in raw['shelf'] as List) {
      final v = Map<String, dynamic>.from(item as Map);
      if (!_legacySource(v)) continue;
      values['s|${v['kind']}|${v['seriesId'] ?? v['id']}'] = v;
    }
    for (final item in raw['history'] as List) {
      final v = Map<String, dynamic>.from(item as Map);
      if (!_legacySource(v)) continue;
      values['h|${v['kind']}|${v['id']}'] = v;
    }
    for (final item in raw['watched'] as List) {
      for (final e in (item['episodes'] as Map).entries) {
        values['w|${item['id']}|${e.key}'] = {'at': e.value};
      }
    }

    // 1. Reading statistics (one record per book/media id).
    if (backup.readingStats case final stats? when !stats.isEmpty) {
      for (final entry in stats.days.entries) {
        if (!ReadingStatsBackup.isPortableId(entry.key) ||
            entry.value.isEmpty) {
          continue;
        }
        final sortedDays = entry.value.keys.toList()..sort();
        final kind = stats.kinds[entry.key];
        values['rt|${entry.key}'] = {
          'days': {for (final k in sortedDays) k: entry.value[k]},
          'kind': ?kind,
        };
      }
    }

    // 2. Shelf groups & assignments.
    if (backup.groups.isNotEmpty) {
      final rawGroups = backup.groups['groups'];
      if (rawGroups is Map) {
        for (final entry in rawGroups.entries) {
          if (entry.key is! String || entry.value is! Map) continue;
          values['gp|${entry.key}'] = Map<String, dynamic>.from(
            entry.value as Map,
          );
        }
      }
      final rawAssignments = backup.groups['assignments'];
      if (rawAssignments is Map) {
        for (final entry in rawAssignments.entries) {
          if (entry.key is! String || entry.value is! Map) continue;
          values['ga|${entry.key}'] = Map<String, dynamic>.from(
            entry.value as Map,
          );
        }
      }
    }

    // 3. Reading marks (portable non-local bookmarks & underlines).
    if (backup.readingMarks case final marks? when !marks.isEmpty) {
      for (final bookmark in marks.bookmarks) {
        if (bookmark.bookId.startsWith('local_')) continue;
        values['bm|${_hashKey(bookmark.key)}'] = bookmark.toMap();
      }
      for (final underline in marks.paragraphs) {
        if (underline.bookId.startsWith('local_')) continue;
        values['up|${_hashKey(underline.key)}'] = underline.toMap();
      }
      for (final range in marks.selections) {
        if (range.bookId.startsWith('local_')) continue;
        values['ur|${_hashKey(range.key)}'] = range.toMap();
      }
    }

    // 4. Text replacement rules.
    if (backup.textReplacements case final tr? when !tr.isEmpty) {
      values['trm|enabled'] = {'enabled': tr.enabled};
      for (final rule in tr.rules) {
        if (_ruleOrPkgIdPattern.hasMatch(rule.id)) {
          values['tr|${rule.id}'] = rule.toJson();
        }
      }
    }

    // 5. Portable settings allowlist (themes & drama entry excluded).
    if (backup.settings case final st? when !st.isEmpty) {
      for (final entry in st.values.entries) {
        if (portableSettingsAllowlist.contains(entry.key)) {
          values['st|${entry.key}'] = {'v': entry.value};
        }
      }
    }

    values.removeWhere((key, _) => isExcludedSyncKey(key));
    return SyncSnapshot(values);
  }

  Map<String, Map<String, dynamic>> domain(String prefix) => {
    for (final e in values.entries)
      if (e.key.startsWith(prefix)) e.key: e.value,
  };

  bool sameDomain(SyncSnapshot other, String prefix) =>
      syncJson(domain(prefix)) == syncJson(other.domain(prefix));

  void replaceDomain(SyncSnapshot other, String prefix) {
    values.removeWhere((k, _) => k.startsWith(prefix));
    values.addAll(other.domain(prefix));
  }

  static void validateKey(String key, Map<String, dynamic>? value) {
    final parts = key.split('|');
    if (parts.isEmpty) throw const FormatException('同步记录标识无效');
    final tag = parts[0];
    if (tag == 's' || tag == 'h' || tag == 'w') {
      if (parts.length != 3 ||
          !_idPattern.hasMatch(parts[2]) ||
          (tag == 'w'
              ? !_idPattern.hasMatch(parts[1])
              : !_kinds.contains(parts[1]))) {
        throw const FormatException('同步记录标识无效');
      }
      if (value == null) return;
      if (tag == 'w') {
        final at = value['at'];
        if (at is! int || at < 0 || at > 8640000000000000) {
          throw const FormatException('已看记录时间无效');
        }
      } else if (value['kind'] != parts[1] ||
          (tag == 's' ? value['seriesId'] ?? value['id'] : value['id']) !=
              parts[2]) {
        throw const FormatException('同步记录内容与标识不一致');
      }
      return;
    }

    if (parts.length != 2 || parts[1].isEmpty) {
      throw const FormatException('同步记录标识无效');
    }
    final id = parts[1];
    switch (tag) {
      case 'rt':
        if (!_rtIdPattern.hasMatch(id) ||
            !ReadingStatsBackup.isPortableId(id)) {
          throw const FormatException('阅读统计同步标识无效');
        }
      case 'gp':
        if (id.length > 80 || id.startsWith('_')) {
          throw const FormatException('分组同步标识无效');
        }
      case 'ga':
        if (ShelfIdentity.parseContentKey(id) == null) {
          throw const FormatException('分组归属同步标识无效');
        }
      case 'bm':
      case 'up':
      case 'ur':
        if (!_hex64Pattern.hasMatch(id)) {
          throw const FormatException('阅读标记同步标识无效');
        }
      case 'tr':
        if (!_ruleOrPkgIdPattern.hasMatch(id)) {
          throw const FormatException('替换规则同步标识无效');
        }
      case 'trm':
        if (id != 'enabled') throw const FormatException('替换规则状态标识无效');
      case 'th':
        if (id != 'meta') throw const FormatException('主题设置同步标识无效');
      case 'thp':
        if (!_ruleOrPkgIdPattern.hasMatch(id)) {
          throw const FormatException('主题包同步标识无效');
        }
      case 'st':
        // 旧云端快照可能残留短剧入口记录，放行校验但在同步时忽略。
        if (!portableSettingsAllowlist.contains(id) &&
            id != 'drama_feature_enabled') {
          throw const FormatException('设置项同步标识无效');
        }
      default:
        throw const FormatException('同步记录标识无效');
    }
  }

  factory SyncSnapshot.fromDocument(SyncDocument document) {
    for (final e in document.records.entries) {
      for (final v in e.value) {
        validateKey(e.key, v.value);
      }
    }
    final result = SyncSnapshot({
      for (final entry in document.visible.entries)
        if ((!entry.key.startsWith('s|') && !entry.key.startsWith('h|') ||
                _legacySource(entry.value)) &&
            !isExcludedSyncKey(entry.key))
          entry.key: entry.value,
    });
    // Reuse the portable-backup validator before any remote data reaches Hive.
    return SyncSnapshot.fromBackup(result.toBackup());
  }

  LibraryBackup toBackup() {
    final watched = <String, Map<String, int>>{};
    for (final e in values.entries.where((e) => e.key.startsWith('w|'))) {
      final p = e.key.split('|');
      (watched[p[1]] ??= {})[p[2]] = e.value['at'] as int;
    }

    // Reading stats.
    final statDays = <String, Map<String, double>>{};
    final statKinds = <String, String>{};
    for (final e in values.entries.where((e) => e.key.startsWith('rt|'))) {
      final bookId = e.key.substring(3);
      final rawDays = e.value['days'];
      if (rawDays is Map) {
        final days = <String, double>{};
        for (final d in rawDays.entries) {
          if (d.key is String && d.value is num) {
            days[d.key as String] = (d.value as num).toDouble();
          }
        }
        if (days.isNotEmpty) statDays[bookId] = days;
      }
      final kind = e.value['kind'];
      if (kind is String && kind.isNotEmpty) statKinds[bookId] = kind;
    }
    final stats = ReadingStatsBackup.capture(days: statDays, kinds: statKinds);

    // Shelf groups & assignments.
    final groupMap = <String, dynamic>{};
    for (final e in values.entries.where((e) => e.key.startsWith('gp|'))) {
      groupMap[e.key.substring(3)] = Map<String, dynamic>.from(e.value);
    }
    final assignmentMap = <String, dynamic>{};
    for (final e in values.entries.where((e) => e.key.startsWith('ga|'))) {
      final groupRef = e.value['group'];
      if (groupRef == ShelfGroupStore.unfiled ||
          (groupRef is String &&
              groupMap[groupRef] is Map &&
              (groupMap[groupRef] as Map)['deleted'] != true)) {
        assignmentMap[e.key.substring(3)] = Map<String, dynamic>.from(e.value);
      }
    }
    final groups = groupMap.isEmpty && assignmentMap.isEmpty
        ? const <String, dynamic>{}
        : ShelfGroupStore.portableOrganization({
            'version': 1,
            'groups': groupMap,
            'assignments': assignmentMap,
          });

    // Reading marks.
    final bookmarks = <ReaderBookmark>[
      for (final e in values.entries.where((e) => e.key.startsWith('bm|')))
        ?ReaderBookmark.fromMap(e.value),
    ];
    final paragraphs = <ReaderUnderline>[
      for (final e in values.entries.where((e) => e.key.startsWith('up|')))
        ?ReaderUnderline.fromMap(e.value),
    ];
    final selections = <ReaderRangeUnderline>[
      for (final e in values.entries.where((e) => e.key.startsWith('ur|')))
        ?ReaderRangeUnderline.fromMap(e.value),
    ];
    final marks = ReaderMarksBackup(
      bookmarks: bookmarks,
      paragraphs: paragraphs,
      selections: selections,
    );

    // Text replacement rules.
    final rules = <TextReplacementRule>[];
    final trEntries =
        values.entries.where((e) => e.key.startsWith('tr|')).toList()
          ..sort((a, b) => a.key.compareTo(b.key));
    for (final e in trEntries) {
      rules.add(TextReplacementRule.fromJson(e.value));
    }
    final trEnabled = values['trm|enabled']?['enabled'] as bool? ?? true;
    final replacements = rules.isEmpty
        ? null
        : TextReplacementsBackup(enabled: trEnabled, rules: rules);

    // Settings (themes and the short-drama entry are excluded from sync).
    final settingsMap = <String, Object>{};
    for (final e in values.entries.where((e) => e.key.startsWith('st|'))) {
      final key = e.key.substring(3);
      final val = e.value['v'];
      if (portableSettingsAllowlist.contains(key) && val != null) {
        if (val is List) {
          settingsMap[key] = [for (final item in val) item.toString()];
        } else {
          settingsMap[key] = val;
        }
      }
    }
    final settingsBackup = PortableSettingsBackup(values: settingsMap);

    final raw = <String, dynamic>{
      'format': 'pearead.library-backup',
      'version': 1,
      'createdAt': 0,
      'shelf': domain('s|').values.toList(),
      'history': domain('h|').values.toList(),
      'watched': [
        for (final e in watched.entries) {'id': e.key, 'episodes': e.value},
      ],
      'excludedLocalRecords': 0,
      if (groups.isNotEmpty) 'groups': groups,
      if (!marks.isEmpty) 'readingMarks': marks.toJson(),
      if (!stats.isEmpty) 'readingStats': stats.toJson(),
      if (replacements != null && !replacements.isEmpty)
        'textReplacements': replacements.toJson(),
      if (!settingsBackup.isEmpty) 'settings': settingsBackup.toJson(),
    };
    return LibraryBackup.decode(
      Uint8List.fromList(utf8.encode(jsonEncode(raw))),
    );
  }
}
