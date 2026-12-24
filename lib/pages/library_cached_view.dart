import 'dart:async';
import 'dart:io';

import 'package:material_ui/material_ui.dart';

import '../models/media_item.dart';
import '../services/api_client.dart';
import '../services/book_txt_export.dart';
import '../services/cached_library.dart';
import '../services/chapter_cache_store.dart';
import '../services/library_store.dart';
import '../services/plugin_manager.dart';
import '../services/reader_chapter_order.dart';
import '../widgets/settings/settings_widgets.dart';
import '../widgets/shelf/shelf_cover_image.dart';
import '../widgets/shelf/shelf_empty.dart';
import '../widgets/shelf/shelf_kind_filter.dart';
import '../widgets/wenku/src/dock_layout.dart';
import 'audio_page.dart';
import 'cached_book_reader.dart';
import 'player_page.dart';

class LibraryCachedView extends StatefulWidget {
  const LibraryCachedView({
    super.key,
    required this.library,
    this.active = true,
    this.onBrowse,
    this.readerStore,
    this.emptyBuilder,
  });
  final CachedLibrary library;
  final bool active;
  final VoidCallback? onBrowse;
  final ReaderStore? readerStore;
  final WidgetBuilder? emptyBuilder;

  @override
  State<LibraryCachedView> createState() => _LibraryCachedViewState();
}

class _LibraryCachedViewState extends State<LibraryCachedView>
    with WidgetsBindingObserver {
  CachedLibrarySnapshot? _snapshot;
  String? _kind;
  bool _failed = false;
  bool _refreshing = false;
  bool _pending = false;
  bool _opening = false;
  bool _clearing = false;
  BookTxtExport? _export;
  String? _exportBookId;
  final Set<String> _deleting = {};

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    widget.library.changes.addListener(_changed);
    _pending = true;
  }

  bool get _visible =>
      widget.active &&
      TickerMode.valuesOf(context).enabled &&
      (ModalRoute.isCurrentOf(context) ?? true);

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (_pending && _visible) unawaited(_reload());
  }

  @override
  void didUpdateWidget(covariant LibraryCachedView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && !oldWidget.active) {
      _kind = null;
      unawaited(_reload());
    }
  }

  void _changed() {
    _pending = true;
    if (_visible && !_opening) unawaited(_reload());
  }

  @override
  void dispose() {
    widget.library.changes.removeListener(_changed);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) unawaited(_reload());
  }

  Future<void> _reload() async {
    if (!_visible || _opening) {
      _pending = true;
      return;
    }
    if (_refreshing) {
      _pending = true;
      return;
    }
    _refreshing = true;
    do {
      _pending = false;
      try {
        final snapshot = await widget.library.load();
        if (mounted) {
          setState(() {
            _snapshot = snapshot;
            _failed = false;
          });
        }
      } catch (_) {
        if (mounted) setState(() => _failed = true);
      }
    } while (mounted && _pending && _visible && !_opening);
    _refreshing = false;
  }

  void _message(String message) {
    if (mounted) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(SnackBar(content: Text(message)));
    }
  }

  /// 「已缓存」列表行上的下载导出：先按目录逐章下载缺失章节，再导出整本 TXT。
  /// 与阅读页/缓存详情页共用 [BookTxtExport] 与 [PlatformTxtSink]，保存位置和
  /// 结果提示完全一致。
  Future<void> _startTxtExport(CachedContent entry) async {
    if (_export != null || entry.item.kind != 'book') return;
    final bookId = entry.item.id;
    final title = entry.item.title;
    final export = BookTxtExport(
      directoryLoader: (id) async {
        try {
          if (PluginManager.instance.sourceSeparationEnabled) {
            final plugin = PluginManager.instance.resolvePluginForItemSource(
              'fanqie',
            );
            if (plugin == null || !plugin.supportsChapters) {
              throw StateError('默认官方书源插件未启用');
            }
            final list = await PluginManager.instance.chapters(plugin, id);
            return list
                .map(
                  (c) =>
                      Chapter(itemId: c.chapterId, title: c.title, volumeName: c.volume),
                )
                .toList(growable: false);
          }
          final volumes = await ApiClient.instance.directoryChapters(id);
          return [for (final volume in volumes) ...volume];
        } catch (_) {
          // 离线/目录失败时至少导出已缓存章节，不让按钮完全不可用。
          return entry.chapters;
        }
      },
      chapterLoader: (chapter) async {
        final cached = await widget.library.novels.read(
          bookId: bookId,
          chapterId: chapter.itemId,
        );
        if (cached != null &&
            exportChapterBody(cached, chapterTitle: chapter.title) != null) {
          return cached;
        }
        if (PluginManager.instance.sourceSeparationEnabled) {
          final plugin = PluginManager.instance.resolvePluginForItemSource(
            'fanqie',
          );
          if (plugin == null || !plugin.supportsContent) {
            throw StateError('此章节未缓存，且默认官方书源插件未启用');
          }
          final res = await PluginManager.instance.content(
            plugin,
            bookId,
            chapter.itemId,
          );
          return res.paragraphs.join('\n');
        }
        return ApiClient.instance.contentText(chapter.itemId);
      },
      sink: const PlatformTxtSink(),
    );
    export.addListener(_onExportChanged);
    _export = export;
    _exportBookId = bookId;
    setState(() {});
    await export.start(bookId: bookId, title: title);
  }

  void _onExportChanged() {
    final export = _export;
    if (export == null) return;
    final state = export.value;
    if (!state.running) {
      export.removeListener(_onExportChanged);
      _export = null;
      _exportBookId = null;
      final message = state.message;
      Future<void>.microtask(export.dispose);
      if (mounted) {
        setState(() {});
        if (message != null) _showExportResult(message);
      }
      return;
    }
    if (mounted) setState(() {});
  }

  Future<void> _showExportResult(String message) async {
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('TXT 导出结果'),
        content: Text('$message\n\n可在系统「下载」目录中找到导出的 TXT 文件'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('知道了'),
          ),
          TextButton(
            onPressed: () async {
              Navigator.pop(dialogContext);
              final opened = await PlatformTxtSink.openDownloads();
              if (!opened && mounted) {
                _message('未能打开下载目录，请到系统文件管理器的「下载」中查看');
              }
            },
            child: const Text('查看下载目录'),
          ),
        ],
      ),
    );
  }

  Future<void> _delete(CachedContent entry) async {
    if (_clearing || _deleting.contains(entry.key)) return;
    final confirmed = await showSettingsConfirmDialog(
      context: context,
      title: '删除《${entry.item.title}》的缓存',
      message: entry.item.kind == 'book'
          ? '只清理缓存正文、插图和目录。${entry.pinned ? '其中包含你手动固定下载的章节，也会一并删除。' : ''}阅读历史、书架和导入原书会保留。'
          : '已下载的 ${entry.progress}会从设备删除，联网后可重新缓存。${entry.downloading ? '相关下载任务会先停止。' : ''}${entry.toneId == null ? '' : '只删除当前音色的音频，章节正文缓存不受影响。'}',
      confirmLabel: '删除',
      destructive: true,
    );
    if (!confirmed || !mounted) return;
    setState(() => _deleting.add(entry.key));
    try {
      await widget.library.remove(entry);
      await _reload();
    } catch (_) {
      _message('清理失败，请重试');
    } finally {
      if (mounted) setState(() => _deleting.remove(entry.key));
    }
  }

  Future<void> _clearSelectedKind() async {
    final kind = _kind;
    if (kind == null || _clearing) return;
    final label = ShelfKindFilter.labels[kind] ?? '此类';
    final confirmed = await showSettingsConfirmDialog(
      context: context,
      title: '清空$label缓存',
      message: '删除当前类别的缓存文件与缓存目录；固定下载也会删除，相关进行中的任务会停止。书架、阅读进度和导入原书会保留。',
      confirmLabel: '清空',
      destructive: true,
    );
    if (!confirmed || !mounted) return;
    setState(() => _clearing = true);
    try {
      await widget.library.clearKind(kind);
      await _reload();
    } catch (_) {
      _message('清理失败，请重试');
    } finally {
      if (mounted) setState(() => _clearing = false);
    }
  }

  Future<void> _clearAll() async {
    if (_clearing) return;
    final confirmed = await showSettingsConfirmDialog(
      context: context,
      title: '清空全部离线缓存',
      message: '删除小说、听书、短剧和漫剧缓存，包括固定下载；相关进行中的任务会停止。书架、阅读进度和导入原书会保留。',
      confirmLabel: '全部清空',
      destructive: true,
    );
    if (!confirmed || !mounted) return;
    setState(() => _clearing = true);
    try {
      await widget.library.clearAll();
      await _reload();
    } catch (_) {
      _message('清理失败，请重试');
    } finally {
      if (mounted) setState(() => _clearing = false);
    }
  }

  Future<void> _open(CachedContent previous) async {
    if (_opening || _deleting.contains(previous.key)) return;
    _opening = true;
    try {
      // Recheck on tap: another page or the OS may have removed the files.
      final latest = await widget.library.load();
      if (!mounted) return;
      setState(() => _snapshot = latest);
      final matches = latest.entries.where((e) => e.key == previous.key);
      if (matches.isEmpty) {
        _message('缓存已失效，请重新下载');
        return;
      }
      final entry = matches.first;
      final item = entry.item;
      if (item.kind == 'book') {
        final opened = await openCachedBook(
          context,
          book: CachedBook(
            id: item.id,
            title: item.title,
            cover: item.cover,
            chapters: entry.chapters,
          ),
          cache: widget.library.novels,
          readerStore: widget.readerStore,
          startAtFirstCachedChapter: true,
        );
        if (!opened) _message('缓存章节无法打开，请从目录选择已缓存章节');
      } else {
        var audioStartIndex = entry.firstCachedIndex;
        if (item.kind == 'audio') {
          await ReaderChapterOrder.instance.load();
          if (!mounted) return;
          final orderedIndex = ReaderChapterOrder.instance
              .firstMatchingSourceIndex(
                item.id,
                entry.chapters,
                (chapter) => entry.cachedIds.contains(chapter.itemId),
              );
          if (orderedIndex >= 0) audioStartIndex = orderedIndex;
        }
        await Navigator.push<void>(
          context,
          MaterialPageRoute(
            builder: (_) => item.kind == 'audio'
                ? AudioPage(
                    bookId: item.id,
                    title: item.title,
                    cover: item.cover,
                    chapters: entry.chapters,
                    startIndex: audioStartIndex,
                    initialToneId: entry.toneId,
                    resumeSession: false,
                    historyStore: widget.readerStore,
                    downloadStore: widget.library.audio,
                    voicesLoader: () async => const [],
                    sourceLoaderToneId: entry.toneId,
                    sourceLoader: (id, {toneId}) async {
                      final chapter = await widget.library.audio.chapter(
                        id,
                        toneId: entry.toneId!,
                      );
                      if (chapter == null ||
                          File(chapter.filePath).statSync().size !=
                              chapter.bytes) {
                        throw StateError('该章节未缓存');
                      }
                      return chapter.toSource();
                    },
                  )
                : PlayerPage(
                    bookId: item.id,
                    title: item.title,
                    cover: item.cover,
                    kind: item.kind,
                    eps: entry.chapters,
                    startIndex: entry.firstCachedIndex,
                    shortSeries: true,
                    historyStore: widget.readerStore,
                    store: widget.library.videos,
                  ),
          ),
        );
      }
    } catch (_) {
      _message('无法打开缓存，请重试');
    } finally {
      _opening = false;
      if (mounted) await _reload();
    }
  }

  @override
  Widget build(BuildContext context) {
    final snapshot = _snapshot;
    final entries =
        snapshot?.entries
            .where((entry) => _kind == null || entry.item.kind == _kind)
            .toList() ??
        const <CachedContent>[];
    return RefreshIndicator(
      onRefresh: _reload,
      child: CustomScrollView(
        key: const PageStorageKey('library-cached-scroll'),
        physics: const AlwaysScrollableScrollPhysics(),
        slivers: [
          if (_failed)
            SliverToBoxAdapter(
              child: TextButton(
                onPressed: _reload,
                child: const Text('无法读取缓存，点击重试'),
              ),
            ),
          if (snapshot != null && snapshot.failedKinds.isNotEmpty)
            SliverToBoxAdapter(
              child: TextButton(
                onPressed: _reload,
                child: Text('${snapshot.failedKinds.join('、')}缓存读取失败，点击重试'),
              ),
            ),
          if (snapshot == null)
            SliverFillRemaining(
              hasScrollBody: false,
              child: Center(
                child: _failed
                    ? const Text('离线缓存暂不可用')
                    : const CircularProgressIndicator(),
              ),
            )
          else ...[
            SliverPadding(
              padding: const EdgeInsets.fromLTRB(24, 12, 24, 0),
              sliver: SliverToBoxAdapter(
                child: ShelfKindFilter(
                  selected: _kind,
                  includeHiddenKinds: true,
                  onChanged: (kind) => setState(() => _kind = kind),
                ),
              ),
            ),
            SliverToBoxAdapter(
              child: Padding(
                key: const ValueKey('library-cached-summary'),
                padding: const EdgeInsets.fromLTRB(24, 14, 24, 0),
                child: Text(
                  '全部缓存 · ${snapshot.entries.length} 项 · ${formatCacheBytes(snapshot.bytes)}',
                  style: Theme.of(context).textTheme.bodyMedium,
                ),
              ),
            ),
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(24, 8, 24, 0),
                child: Wrap(
                  spacing: 8,
                  children: [
                    if (_kind != null)
                      OutlinedButton.icon(
                        onPressed: _clearing ? null : _clearSelectedKind,
                        icon: const Icon(Icons.delete_outline),
                        label: Text('清空${ShelfKindFilter.labels[_kind]}'),
                      ),
                    TextButton.icon(
                      onPressed: _clearing ? null : _clearAll,
                      icon: const Icon(Icons.delete_sweep_outlined),
                      label: const Text('清空全部缓存'),
                    ),
                  ],
                ),
              ),
            ),
            if (_kind != null && entries.isEmpty)
              SliverFillRemaining(
                hasScrollBody: false,
                child: Center(
                  child: Text('暂无已缓存的${ShelfKindFilter.labels[_kind]}'),
                ),
              )
            else if (snapshot.entries.isEmpty &&
                !_failed &&
                snapshot.failedKinds.isEmpty)
              SliverFillRemaining(
                hasScrollBody: false,
                child:
                    widget.emptyBuilder?.call(context) ??
                    ShelfCachedEmptyState(onBrowse: widget.onBrowse),
              )
            else
              for (final group in ShelfKindFilter.labels.entries)
                if (group.key != null &&
                    entries.any((e) => e.item.kind == group.key)) ...[
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(24, 16, 24, 8),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            group.value,
                            style: Theme.of(context).textTheme.titleMedium,
                          ),
                          Text(
                            '${snapshot.entries.where((entry) => entry.item.kind == group.key).length} 项 · ${formatCacheBytes(snapshot.entries.where((entry) => entry.item.kind == group.key).fold<int>(0, (sum, entry) => sum + entry.bytes))}',
                            style: Theme.of(context).textTheme.bodySmall,
                          ),
                        ],
                      ),
                    ),
                  ),
                  SliverList.builder(
                    itemCount: entries
                        .where((e) => e.item.kind == group.key)
                        .length,
                    itemBuilder: (context, index) => _row(
                      entries
                          .where((e) => e.item.kind == group.key)
                          .elementAt(index),
                    ),
                  ),
                ],
            SliverToBoxAdapter(
              child: SizedBox(height: DockLayout.scrollPaddingOf(context) + 24),
            ),
          ],
        ],
      ),
    );
  }

  Widget _row(CachedContent entry) => ListTile(
    key: ValueKey('cached-${entry.key}'),
    contentPadding: const EdgeInsets.symmetric(horizontal: 24, vertical: 6),
    leading: ShelfCoverImage(
      item: entry.item,
      width: 42,
      height: 56,
      radius: 5,
    ),
    title: Text(entry.item.title, maxLines: 2, overflow: TextOverflow.ellipsis),
    subtitle: Text(
      '已缓存 ${entry.progress} · ${formatCacheBytes(entry.bytes)}${entry.pinned ? ' · 固定下载' : ''}${entry.downloading ? ' · 下载中' : ''}${entry.toneId == null ? '' : '\n音色 ${entry.toneId}'}${entry.typeUnknown ? '\n旧缓存未记录类型（短剧/漫剧）' : ''}',
    ),
    onTap: _clearing ? null : () => _open(entry),
    trailing: Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (entry.item.kind == 'book') ...[
          if (_exportBookId == entry.key)
            IconButton(
              key: ValueKey('export-cached-${entry.key}'),
              tooltip: '正在下载并导出 TXT',
              onPressed: null,
              icon: SizedBox.square(
                dimension: 20,
                child: CircularProgressIndicator(
                  value: _export?.value.total == null ||
                          _export!.value.total == 0
                      ? null
                      : _export!.value.completed / _export!.value.total!,
                  strokeWidth: 2,
                ),
              ),
            )
          else
            IconButton(
              key: ValueKey('export-cached-${entry.key}'),
              tooltip: '下载并导出 TXT',
              onPressed: _clearing || _export != null
                  ? null
                  : () => _startTxtExport(entry),
              icon: const Icon(Icons.download_outlined),
            ),
        ],
        IconButton(
          key: ValueKey('delete-cached-${entry.key}'),
          tooltip: '删除缓存',
          icon: const Icon(Icons.delete_outline),
          onPressed: _clearing || _deleting.contains(entry.key)
              ? null
              : () => _delete(entry),
        ),
      ],
    ),
  );
}
