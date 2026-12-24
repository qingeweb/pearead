import 'platform_channel.dart';
import 'dart:convert';

import 'package:flutter/services.dart';

import '../models/fanqie_library_capture.dart';
import '../models/fanqie_library_import.dart';
import '../models/media_item.dart';
import '../models/shelf_identity.dart';
import 'api_client.dart';
import 'backend_transport.dart';
import 'library_store.dart';
import 'shelf_group_store.dart';
import 'shelf_store.dart';

class FanqieImportPreview {
  final List<Map<String, dynamic>> records;
  final int matched;
  final int unresolved;
  final int skipped;
  final Set<String> shelfIds;
  final bool hasShelfSource;
  final bool shelfSourceFailed;
  // 番茄账号的分类投影：官方 group_id -> 名称，书 id -> group_id 集合。
  // 只做传递，落库发生在 merge()。
  final Map<String, String> groupNames;
  final Map<String, Set<String>> bookGroups;

  const FanqieImportPreview(
    this.records,
    this.matched,
    this.unresolved,
    this.skipped, {
    this.shelfIds = const {},
    this.hasShelfSource = false,
    this.shelfSourceFailed = false,
    this.groupNames = const {},
    this.bookGroups = const {},
  });

  List<Map<String, dynamic>> get shelfRecords => [
    for (final record in records)
      if (shelfIds.contains(record['id'])) record,
  ];

  int get shelfCount => shelfRecords.length;

  List<Map<String, dynamic>> get previewRecords => [
    for (final record in records)
      if (shelfIds.contains(record['id'])) record,
    for (final record in records)
      if (!shelfIds.contains(record['id'])) record,
  ];
}

class FanqieLibraryImportService {
  static const _files = AppMethodChannel('pearead/library_backup');

  Future<FanqieImportPreview> prepare(
    FanqieLibraryCapture capture,
    BackendRequest request,
    void Function(String) progress, {
    // 仅测试注入；生产缺省走 ApiClient.directoryChapters。
    Future<List<List<Chapter>>> Function(String bookId)? directoryLoader,
  }) async {
    final parser = FanqieLibraryImport();
    void checkCancelled() {
      if (request.isCancelled) throw BackendRequestAborted('请求已取消');
    }

    if (capture.parts.isEmpty) {
      for (final source in capture.sources) {
        parser.addSource(source);
      }
    } else {
      var totalBytes = 0;
      for (final name in capture.parts.toSet()) {
        checkCancelled();
        final bytes = await _files.invokeMethod<Uint8List>(
          'readFanqieCapturePart',
          {'name': name},
        );
        if (bytes == null) throw const FormatException('原始分卷缺失，未导入');
        totalBytes += bytes.length;
        if (totalBytes > 128 * 1024 * 1024) {
          throw const FormatException('采集分卷总量超过 128 MB，未导入');
        }
        final part = jsonDecode(utf8.decode(bytes));
        if (part is! Map ||
            part['format'] != 'pearead.fanqie-library-part' ||
            part['version'] != 1 ||
            part['sources'] is! List) {
          throw const FormatException('原始分卷格式不兼容，未导入');
        }
        for (final source in part['sources'] as List) {
          if (source is! Map<String, dynamic>) {
            throw const FormatException('原始响应格式不兼容，未导入');
          }
          parser.addSource(source);
        }
      }
    }
    final records = parser.records;
    if (records.length > 10000) throw const FormatException('小说超过 10000 本，未导入');
    var matched = 0;
    var unresolved = 0;
    var done = 0;
    final load = directoryLoader ?? ApiClient.instance.directoryChapters;
    await ApiClient.instance.withCancellation(request, () async {
      // 有界并发：最多 4 个目录请求同时在途，避免对一万本书一次性发起请求
      // 风暴，同时比原来的串行快一个数量级。第一个请求失败（取消或超时）后
      // 不再领取新书，等在途请求收尾再把错误抛给调用方。
      const maxConcurrent = 4;
      var next = 0;
      (Object, StackTrace)? failure;
      Future<void> worker() async {
        while (failure == null) {
          final index = next++;
          if (index >= records.length) return;
          try {
            checkCancelled();
            final record = records[index];
            progress('解析小说 ${++done}/${records.length}，已匹配 $matched 个章节');
            final chapterId = record['chapterId'];
            if (chapterId == null) continue;
            final chapters = (await load(
              record['id'] as String,
            )).expand((volume) => volume).toList();
            if (resolveFanqieChapter(record, chapters)) {
              matched++;
            } else {
              unresolved++;
            }
          } on BackendRequestAborted catch (error, stack) {
            failure ??= (error, stack);
            return;
          } on Exception {
            // Keep the stable chapter ID. The normal reader resolves it again
            // against the current directory when this book is opened.
            unresolved++;
          }
        }
      }

      await Future.wait([for (var i = 0; i < maxConcurrent; i++) worker()]);
      if (failure case (final error, final stack)) {
        Error.throwWithStackTrace(error, stack);
      }
    });
    checkCancelled();
    return FanqieImportPreview(
      records,
      matched,
      unresolved,
      parser.skipped,
      shelfIds: parser.shelfIds,
      hasShelfSource: parser.hasShelfSource,
      shelfSourceFailed: parser.shelfSourceFailed,
      groupNames: parser.groupNames,
      bookGroups: parser.bookGroups,
    );
  }

  Future<({int shelf, int history, int groups, int assignments})> merge(
    FanqieImportPreview preview,
  ) async {
    final shelfRecords = preview.shelfRecords;
    if (shelfRecords.isNotEmpty && !ShelfStore.instance.isReady) {
      throw StateError('书架尚未初始化');
    }
    final history = await LibraryStore.instance.mergeFanqie(preview.records);
    final shelf = shelfRecords.isEmpty
        ? 0
        : await ShelfStore.instance.mergeFanqie([
            for (final record in shelfRecords)
              ShelfRecord(
                item: MediaItem(
                  id: record['id'] as String,
                  title: (record['title'] as String).isEmpty
                      ? '未知作品'
                      : record['title'] as String,
                  cover: record['cover'] as String,
                  author: record['author'] as String,
                  ep: record['ep'] as String? ?? '',
                  kind: 'book',
                  badge: '',
                ),
                addedAt: DateTime.fromMillisecondsSinceEpoch(
                  record['time'] as int,
                ),
              ),
          ]);
    // 分类合并：失败不回滚已完成的书架/历史导入（-1 表示失败）。
    // 用 at=0 而不是 DateTime.now()：mergeBackup 只填空、不覆盖已有项，
    // 时间戳恒为最小值既满足 >=0 校验，又不会推高本地分类时钟，重复导入幂等。
    var groups = 0;
    var assignments = 0;
    try {
      final merged = await _mergeGroups(preview);
      groups = merged.groups;
      assignments = merged.assignments;
    } catch (_) {
      groups = -1;
    }
    return (
      shelf: shelf,
      history: history,
      groups: groups,
      assignments: assignments,
    );
  }

  /// 把番茄账号分类投影成 [ShelfGroupStore] 的 organization 文档并合并。
  /// 官方 group_id 是 19 位数字，不符合本地 `g<hex>-<n>` 形状，需确定性映射。
  Future<ShelfGroupMerge> _mergeGroups(FanqieImportPreview preview) async {
    if (preview.groupNames.isEmpty) return (groups: 0, assignments: 0);
    const at = 0;
    final localId = <String, String>{};
    final usedIds = <String>{};
    // 排序后处理：哈希极少数碰撞时谁拿到基础 id 也必须稳定，重复导入不能
    // 在两个 id 之间来回切换。后缀加在哈希段里，始终满足 g<hex>-<n> 形状。
    final officialIds = preview.groupNames.keys.toList()..sort();
    for (final gid in officialIds) {
      var id = _storeGroupId(gid);
      var salt = 1;
      while (!usedIds.add(id)) {
        id = _storeGroupId(gid, salt++);
      }
      localId[gid] = id;
    }
    final organization = <String, dynamic>{
      'version': 1,
      'groups': {
        for (final entry in preview.groupNames.entries)
          localId[entry.key]: <String, dynamic>{
            'name': entry.value.trim().substring(
              0,
              entry.value.trim().length > 30 ? 30 : entry.value.trim().length,
            ),
            'at': at,
            'deleted': false,
          },
      },
      'assignments': {
        for (final book in preview.bookGroups.entries)
          for (final gid in book.value)
            ShelfIdentity.contentKeyFor('book', book.key): <String, dynamic>{
              'group': localId[gid],
              'at': at,
            },
      },
    };
    return ShelfGroupStore.instance.mergeBackup(organization);
  }

  /// 官方数字 group_id -> 本地合法分类 id（`g<hex>-0`）。
  /// 用 FNV-1a 变体做确定性哈希：同一官方 id 每次得到同一本地 id，
  /// 且无前导零、只含小写十六进制，满足 ShelfGroupStore 的形状校验。
  /// [salt] 只用于碰撞后的稳定重哈希，不参与正常路径。
  static String _storeGroupId(String officialId, [int salt = 0]) {
    var hash = 0x811c9dc5;
    for (final code in officialId.codeUnits) {
      hash ^= code;
      hash = (hash * 0x01000193) & 0xffffffff;
    }
    if (salt > 0) {
      hash ^= salt;
      hash = (hash * 0x01000193) & 0xffffffff;
    }
    return 'g${hash.toRadixString(16).padLeft(8, '0')}-0';
  }
}
