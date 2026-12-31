import 'dart:async';

import 'package:flutter/services.dart' show Clipboard, ClipboardData;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_lucide/flutter_lucide.dart';

import '../models/media_item.dart';
import '../services/book_txt_export.dart';
import '../services/chapter_cache_store.dart';
import '../services/chapter_download.dart';
import '../services/reader_preferences.dart';
import 'app_ui/app_ui_scope.dart';
import 'home/home_sheet.dart';
import 'missing_illustration_chapters.dart';
import 'reader/reader_theme.dart';
import 'reader/settings/reader_settings_widgets.dart';
import 'shelf/shelf_feedback.dart';

/// 章节缓存面板的外壳：听书页用通用 HomeSheetFrame，阅读器用阅读设置面板
/// 那套 ReaderSettingsSheetFrame（配色跟随阅读背景 preset）。
enum ChapterCacheShell { home, reader }

/// Range picker for the reader, where picking a batch size still makes sense.
/// The detail page downloads the whole book without a sheet.
class ChapterCacheSheet extends StatefulWidget {
  final CachedBook book;
  final int currentIndex;
  final List<Chapter>? readingOrder;
  final bool includeCurrentChapter;
  final ChapterCache cache;
  final Future<String> Function(Chapter) loader;
  final void Function(Chapter chapter, String text)? onContentAvailable;

  /// 听书页传入的「离线音频」区块。
  ///
  /// 文本缓存与音频缓存是两件事（见 issue #81），所以由调用方组装；阅读器和
  /// 详情页不传这个参数时，面板保持原来的纯文本缓存形态。
  final Widget? extraSection;

  /// 外壳样式；默认听书页的 HomeSheetFrame。
  final ChapterCacheShell shell;

  /// [ChapterCacheShell.reader] 时使用的阅读配色。
  final ReaderThemePreset readerPreset;

  const ChapterCacheSheet({
    super.key,
    required this.book,
    required this.currentIndex,
    this.readingOrder,
    this.includeCurrentChapter = false,
    required this.cache,
    required this.loader,
    this.extraSection,
    this.onContentAvailable,
    this.shell = ChapterCacheShell.home,
    this.readerPreset = ReaderThemePreset.light,
  });

  @override
  State<ChapterCacheSheet> createState() => _ChapterCacheSheetState();
}

class _ChapterCacheSheetState extends State<ChapterCacheSheet> {
  Set<String> _cached = {};
  String? _cacheError;
  late final ChapterDownload _batch;
  ({OverlayState overlay, CapturedThemes themes})? _rootFeedbackScope;
  BookTxtExport? _export;
  BookTxtExportState? _lastExportResult;
  bool _includeIllustrations = false;
  bool _exportAfterDownload = false;
  bool get _supportsIllustrations =>
      widget.shell == ChapterCacheShell.reader &&
      widget.cache is ChapterCacheStore;
  String get _description => _includeIllustrations
      ? '从当前章开始，下载好的正文和插图可在断网时查看。'
      : (widget.includeCurrentChapter
            ? '从当前章节开始缓存，已有缓存会自动复用。'
            : '阅读过的章节会自动保存，也可提前缓存后续章节。');

  /// Stepped batch sizes offered next to the whole-book actions.
  // Note: 面板只留给阅读器，详情页点「下载」直接下整本 — 见
  // .agents/notes/implemented/feature/2026-09-20-offline-whole-book-download.md
  static const _presetCounts = [20, 50];

  List<Chapter> get _ordered => widget.readingOrder ?? widget.book.chapters;

  // Detail pages have not loaded the current chapter's body yet. The reader
  // already has it and keeps its existing "following chapters" behavior.
  // Note: .agents/notes/implemented/bug-fix/2026-09-17-persistent-data-and-web-cancellation.md
  int get _startIndex =>
      (widget.currentIndex +
              (widget.includeCurrentChapter || _includeIllustrations ? 0 : 1))
          .clamp(0, _ordered.length);

  Future<void> _start(int count, {bool pin = false}) => _batch.start(
    startIndex: _startIndex,
    count: count,
    pin: pin,
    includeIllustrations: _includeIllustrations,
  );

  /// 从当前章缓存到最后一章（保留，不被自动预算清理）。
  Future<void> _startRemaining(int remaining) =>
      _start(remaining, pin: true);

  /// 从第一章缓存到最后一章（整书，保留）。
  Future<void> _startWholeBook() => _batch.start(
    startIndex: 0,
    count: _ordered.length,
    pin: true,
    includeIllustrations: _includeIllustrations,
  );

  /// 一键「下载整书并导出 TXT」：先整书下载，完成后从第一章到最后一章导出。
  Future<void> _startWholeBookAndExport() async {
    if (_batch.value.running || _export != null) return;
    _exportAfterDownload = true;
    _lastExportResult = null;
    setState(() {});
    await _startWholeBook();
    if (!_exportAfterDownload) {
      // 用户点了停止缓存，或面板已关闭。
      return;
    }
    if (!mounted) return;
    _startExportTxt();
  }

  Widget _illustrationOption(bool running) => SwitchListTile(
    key: const ValueKey('chapter-cache-include-illustrations'),
    contentPadding: EdgeInsets.zero,
    title: const Text('同时下载插图'),
    subtitle: const Text('从当前章开始，正文和插图都会保留供离线阅读'),
    value: _includeIllustrations,
    onChanged: running
        ? null
        : (include) => setState(() => _includeIllustrations = include),
  );

  @override
  void initState() {
    super.initState();
    _rootFeedbackScope = captureRootFeedbackScope(context);
    _batch = ChapterDownload(
      cache: widget.cache,
      book: widget.book,
      readingOrder: widget.readingOrder,
      loader: widget.loader,
      onContentAvailable: widget.onContentAvailable,
    )..addListener(_onBatchChanged);
    _refresh();
  }

  @override
  void dispose() {
    // 点 X 关闭面板不停止缓存：只有主动点「停止缓存」才取消任务。
    // 进行中的批次转入后台继续下载，结束后用全局统一提示条告知完成。
    if (_batch.value.running) {
      final batch = _batch;
      final scope = _rootFeedbackScope;
      final title = widget.book.title;
      batch.removeListener(_onBatchChanged);
      void onFinished() {
        if (batch.value.running) return;
        batch.removeListener(onFinished);
        final state = batch.value;
        final message = state.message?.contains('缓存未完成') == true ||
                state.message?.contains('未开始') == true
            ? '缓存未完成：$title，检查网络后可重试'
            : '缓存完成：$title，已保存 ${state.completed} 章，可离线阅读';
        showRootFeedback(scope, message);
        Future.microtask(batch.dispose);
      }

      batch.addListener(onFinished);
    } else {
      _batch.dispose();
    }
    // But an export already saving must finish rather than be cut off.
    _export?.removeListener(_onExportChanged);
    super.dispose();
  }

  void _onBatchChanged() {
    if (!mounted) return;
    if (!_batch.value.running) {
      _cacheError = null;
      _refresh();
    }
    setState(() {});
  }

  Future<void> _refresh() async {
    try {
      final cached = await widget.cache.cachedChapterIds(widget.book.id);
      if (mounted) setState(() => _cached = cached);
    } catch (_) {
      if (mounted) setState(() => _cacheError = '无法读取缓存，请重试');
    }
  }

  void _cancel() {
    _exportAfterDownload = false;
    _batch.cancel();
    _export?.cancel();
    _refresh();
  }

  /// Exports the whole book (chapter 1 → last chapter) to a TXT file in
  /// Downloads. Cached chapters are reused; any gap is fetched through the
  /// reader's loader and written back to the cache so the file is complete.
  void _startExportTxt() {
    if (_export != null) return;
    final ordered = _ordered;
    if (ordered.isEmpty) return;
    late final BookTxtExport export;
    export = BookTxtExport(
      directoryLoader: (_) async => ordered,
      chapterLoader: (chapter) async {
        final cached = await widget.cache.read(
          bookId: widget.book.id,
          chapterId: chapter.itemId,
        );
        if (cached != null) return cached;
        final text = await widget.loader(chapter);
        try {
          await widget.cache.write(
            bookId: widget.book.id,
            chapterId: chapter.itemId,
            title: chapter.title,
            text: text,
            pinned: true,
          );
        } catch (_) {
          // A cache write failure must not lose an otherwise readable chapter.
        }
        return text;
      },
      sink: const PlatformTxtSink(),
    );
    export.addListener(_onExportChanged);
    _export = export;
    setState(() {});
    unawaited(export.start(bookId: widget.book.id, title: widget.book.title));
  }

  void _onExportChanged() {
    final export = _export;
    if (export == null) return;
    final state = export.value;
    if (!state.running) {
      export.removeListener(_onExportChanged);
      _export = null;
      _lastExportResult = state;
      final message = state.message;
      if (message != null && mounted) {
        _showExportResultDialog(state);
      }
      Future<void>.microtask(export.dispose);
    }
    if (mounted) setState(() {});
  }

  /// 导出结束后明确告知成功/失败与落盘路径，避免「不知道导出到哪、是否成功」。
  Future<void> _showExportResultDialog(BookTxtExportState state) async {
    final ok = state.target != null;
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Row(
          children: [
            Icon(
              ok ? LucideIcons.circle_check : LucideIcons.circle_alert,
              size: 20,
              color: ok ? Colors.green : Colors.red,
            ),
            const SizedBox(width: 8),
            Text(ok ? 'TXT 导出成功' : 'TXT 导出未完成'),
          ],
        ),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(state.message ?? '导出已结束'),
            if (ok) ...[
              const SizedBox(height: 8),
              const Text(
                '可在手机「文件管理 → 下载」中找到该文件，也可以点下方按钮直接打开目录。',
                style: TextStyle(fontSize: 12),
              ),
            ],
          ],
        ),
        actions: [
          if (ok) ...[
            TextButton(
              onPressed: () async {
                final path = state.target!.path;
                await Clipboard.setData(ClipboardData(text: path));
                if (dialogContext.mounted) {
                  Navigator.pop(dialogContext);
                }
                if (mounted) {
                  ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                    const SnackBar(
                      content: Text('已复制 TXT 保存路径'),
                      duration: Duration(seconds: 2),
                    ),
                  );
                }
              },
              child: const Text('复制路径'),
            ),
            TextButton(
              onPressed: () {
                unawaited(PlatformTxtSink.openDownloads());
                Navigator.pop(dialogContext);
              },
              child: const Text('查看下载目录'),
            ),
          ] else if (_ordered.isNotEmpty) ...[
            TextButton(
              onPressed: () {
                Navigator.pop(dialogContext);
                _lastExportResult = null;
                _startExportTxt();
              },
              child: const Text('重试'),
            ),
          ],
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: const Text('知道了'),
          ),
        ],
      ),
    );
  }

  /// 常驻的导出结果卡片：弹窗关掉后仍能看到保存位置，随时可再次打开目录。
  Widget _exportResultCard(bool classic) {
    final result = _lastExportResult;
    if (result == null || _export != null) return const SizedBox.shrink();
    final ok = result.target != null;
    final preset = widget.readerPreset;
    final textStyle = classic
        ? TextStyle(color: preset.textColor, fontSize: 13)
        : const TextStyle(fontSize: 13);
    final smallStyle = classic
        ? TextStyle(
            color: preset.textColor.withValues(alpha: 0.78), fontSize: 12)
        : const TextStyle(fontSize: 12);
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(12),
        border: Border.all(
          color: classic
              ? preset.borderColor
              : Theme.of(context).colorScheme.outline,
        ),
        color: classic
            ? preset.fieldColor
            : Theme.of(context).colorScheme.surfaceContainerLow,
      ),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  ok ? LucideIcons.circle_check : LucideIcons.circle_alert,
                  size: 16,
                  color: ok ? Colors.green : Colors.red,
                ),
                const SizedBox(width: 6),
                Text(ok ? 'TXT 已导出' : 'TXT 导出未完成', style: textStyle),
              ],
            ),
            const SizedBox(height: 4),
            Text(result.message ?? '', style: smallStyle),
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              children: [
                if (ok) ...[
                  TextButton(
                    onPressed: () async {
                      await Clipboard.setData(
                        ClipboardData(text: result.target!.path),
                      );
                      if (mounted) {
                        ScaffoldMessenger.maybeOf(context)?.showSnackBar(
                          const SnackBar(
                            content: Text('已复制 TXT 保存路径'),
                            duration: Duration(seconds: 2),
                          ),
                        );
                      }
                    },
                    child: Text('复制路径', style: smallStyle),
                  ),
                  TextButton(
                    onPressed: () =>
                        unawaited(PlatformTxtSink.openDownloads()),
                    child: Text('查看下载目录', style: smallStyle),
                  ),
                ] else ...[
                  TextButton(
                    onPressed: () {
                      _lastExportResult = null;
                      _startExportTxt();
                    },
                    child: Text('重新导出', style: smallStyle),
                  ),
                ],
              ],
            ),
          ],
        ),
      ),
    );
  }

  /// 整行主按钮：下载整本书并导出 TXT。下载阶段与导出阶段共用同一尺寸、
  /// 高度和圆角，避免面板里出现宽窄不一的按钮。
  Widget _exportAction(bool classic) {
    final export = _export;
    final state = export?.value;
    final batch = _batch.value;
    final preset = widget.readerPreset;
    final shape = RoundedRectangleBorder(borderRadius: BorderRadius.circular(12));
    final cs = Theme.of(context).colorScheme;
    final buttonStyle = FilledButton.styleFrom(
      minimumSize: const Size(0, 48),
      maximumSize: const Size(double.infinity, 48),
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 12),
      shape: shape,
      textStyle: const TextStyle(fontSize: 14, fontWeight: FontWeight.w600),
      foregroundColor: classic ? preset.textColor : cs.onPrimaryContainer,
      backgroundColor: classic ? preset.fieldColor : cs.primaryContainer,
      side: BorderSide(
        color: classic ? preset.borderColor : cs.outline,
      ),
    );
    final labelStyle = classic
        ? TextStyle(
            color: preset.textColor,
            fontSize: 14,
            fontWeight: FontWeight.w600,
          )
        : const TextStyle(fontSize: 14, fontWeight: FontWeight.w600);

    final String? progressText;
    final double? progressValue;
    final VoidCallback? onCancel;
    if (state != null) {
      progressText = state.writing
          ? '正在保存 TXT'
          : '正在导出 ${state.completed} / ${state.total} 章';
      progressValue = state.total == 0 || state.writing ? null : state.fraction;
      onCancel = state.canCancel ? export?.cancel : null;
    } else if (_exportAfterDownload && batch.running) {
      progressText = '正在下载 ${batch.completed} / ${batch.total} 章';
      progressValue = batch.fraction;
      onCancel = _cancel;
    } else {
      progressText = null;
      progressValue = null;
      onCancel = null;
    }

    if (progressText == null) {
      return SizedBox(
        height: 48,
        width: double.infinity,
        child: FilledButton.icon(
          key: const ValueKey('chapter-cache-export-txt'),
          style: buttonStyle,
          onPressed: _ordered.isEmpty ? null : _startWholeBookAndExport,
          icon: const Icon(LucideIcons.file_down, size: 18),
          label: const Text('下载整书并导出 TXT'),
        ),
      );
    }
    return DecoratedBox(
      decoration: BoxDecoration(
        color: classic
            ? preset.fieldColor
            : Theme.of(context).colorScheme.primaryContainer,
        borderRadius: BorderRadius.circular(12),
        border: classic ? Border.all(color: preset.borderColor) : null,
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
        child: Row(
          children: [
            Expanded(
              child: LinearProgressIndicator(value: progressValue),
            ),
            const SizedBox(width: 8),
            Text(
              progressText,
              style: labelStyle,
              overflow: TextOverflow.ellipsis,
            ),
            if (onCancel != null) ...[
              const SizedBox(width: 4),
              TextButton(
                onPressed: onCancel,
                style: TextButton.styleFrom(
                  foregroundColor: classic ? preset.textColor : null,
                  minimumSize: const Size(0, 32),
                  padding: const EdgeInsets.symmetric(horizontal: 8),
                ),
                child: Text('取消', style: labelStyle),
              ),
            ],
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final state = _batch.value;
    final ordered = _ordered;
    final remaining = ordered.length - _startIndex;
    final validIds = ordered.map((chapter) => chapter.itemId).toSet();
    final cachedCount = _cached.intersection(validIds).length;
    final children = _content(
      context,
      state: state,
      remaining: remaining,
      cachedCount: cachedCount,
    );
    switch (widget.shell) {
      case ChapterCacheShell.home:
        return HomeSheetFrame(title: '章节缓存', children: children);
      case ChapterCacheShell.reader:
        return ReaderSettingsSheetFrame(
          preset: widget.readerPreset,
          title: '章节缓存',
          closeTooltip: '关闭',
          scrollKey: const ValueKey('chapter-cache-scroll'),
          groupChildren: false,
          children: children,
        );
    }
  }

  List<Widget> _content(
    BuildContext context, {
    required ChapterDownloadState state,
    required int remaining,
    required int cachedCount,
  }) {
    final running = state.running;
    final message = state.message ?? _cacheError;
    final capacity = widget.cache.chapterCapacity;
    if (widget.shell == ChapterCacheShell.reader &&
        AppUiScope.isClassic(context)) {
      return [
        _classicContent(
          state: state,
          remaining: remaining,
          cachedCount: cachedCount,
          message: message,
          capacity: capacity,
        ),
      ];
    }
    return [
      Text(widget.book.title),
      const SizedBox(height: 6),
      Text('已缓存 $cachedCount / ${_ordered.length} 章'),
      const SizedBox(height: 16),
      Text(_description),
      if (_supportsIllustrations) _illustrationOption(running),
      const SizedBox(height: 16),
      if (remaining == 0)
        const Text('当前已是最后一章')
      else
        _cacheButtons(context, running: running, remaining: remaining),
      const SizedBox(height: 12),
      _exportAction(false),
      if (_lastExportResult != null) ...[
        const SizedBox(height: 12),
        _exportResultCard(false),
      ],
      if (running) ...[
        const SizedBox(height: 16),
        LinearProgressIndicator(value: state.fraction),
        const SizedBox(height: 8),
        Text('正在缓存 ${state.completed} / ${state.total} 章'),
        TextButton.icon(
          onPressed: _cancel,
          icon: const Icon(LucideIcons.circle_stop),
          label: const Text('停止缓存'),
        ),
      ],
      if (message != null) ...[const SizedBox(height: 12), Text(message)],
      if (!running && state.missingIllustrationChapters.isNotEmpty)
        MissingIllustrationChapters(
          chapters: state.missingIllustrationChapters,
          onRetry: () => unawaited(_batch.retryMissingIllustrations()),
        ),
      const SizedBox(height: 12),
      Text(
        '关闭此面板会继续后台下载，主动点「停止缓存」才停止。「缓存后面全部章节」「缓存整书」以及导出的章节会一直保留；自动缓存的章节最多保留 '
        '$capacity 章或 80 MB，超出后清理较久未读的。',
        style: Theme.of(context).textTheme.bodySmall,
      ),
      if (widget.extraSection != null) widget.extraSection!,
    ];
  }

  /// 2 列等宽缓存按钮网格：与下方整行导出按钮统一 48dp 高度、12dp 圆角和
  /// 14sp 字号，home 与 classic 两种外壳共用同一套尺寸。
  Widget _cacheButtons(
    BuildContext context, {
    required bool running,
    required int remaining,
  }) {
    final classic =
        widget.shell == ChapterCacheShell.reader &&
        AppUiScope.isClassic(context);
    final preset = widget.readerPreset;
    final style = OutlinedButton.styleFrom(
      minimumSize: const Size(0, 48),
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 12),
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
      textStyle: const TextStyle(fontSize: 14, fontWeight: FontWeight.w500),
      foregroundColor: classic ? preset.textColor : null,
      side: classic ? BorderSide(color: preset.borderColor) : null,
    );
    final prefix = widget.includeCurrentChapter || _includeIllustrations
        ? '缓存'
        : '缓存后';
    final actions = <Widget>[
      for (final count in _presetCounts)
        OutlinedButton(
          style: style,
          onPressed: running ? null : () => unawaited(_start(count)),
          child: Text('$prefix $count 章', textAlign: TextAlign.center),
        ),
      OutlinedButton(
        key: const Key('chapter_cache_remaining'),
        style: style,
        onPressed: running ? null : () => unawaited(_startRemaining(remaining)),
        child: const Text('缓存后面全部章节', textAlign: TextAlign.center),
      ),
      OutlinedButton(
        key: const Key('chapter_cache_all'),
        style: style,
        onPressed: running ? null : _startWholeBook,
        child: const Text('缓存整书', textAlign: TextAlign.center),
      ),
    ];
    final columns = MediaQuery.textScalerOf(context).scale(14) > 20 ? 1 : 2;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        for (var i = 0; i < actions.length; i += columns) ...[
          if (i > 0) const SizedBox(height: 8),
          IntrinsicHeight(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Expanded(child: actions[i]),
                if (columns == 2) ...[
                  const SizedBox(width: 8),
                  Expanded(
                    child: i + 1 < actions.length
                        ? actions[i + 1]
                        : const SizedBox.shrink(),
                  ),
                ],
              ],
            ),
          ),
        ],
      ],
    );
  }

  Widget _classicContent({
    required ChapterDownloadState state,
    required int remaining,
    required int cachedCount,
    required String? message,
    required int capacity,
  }) {
    final preset = widget.readerPreset;
    final secondary = TextStyle(
      fontSize: 12,
      height: 1.5,
      color: preset.textColor.withValues(alpha: 0.78),
    );
    final total = _ordered.length;
    return LayoutBuilder(
      builder: (context, constraints) {
        final inset = constraints.maxWidth <= 320 ? 16.0 : 20.0;
        return Padding(
          key: const ValueKey('classic-cache-content'),
          padding: EdgeInsets.symmetric(horizontal: inset),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                widget.book.title,
                style: TextStyle(
                  color: preset.textColor,
                  fontSize: 16,
                  fontWeight: FontWeight.w600,
                  height: 1.4,
                ),
              ),
              const SizedBox(height: 6),
              Text('已缓存 $cachedCount / $total 章', style: secondary),
              const SizedBox(height: 8),
              LinearProgressIndicator(
                key: const ValueKey('classic-cache-summary-progress'),
                value: total == 0 ? 0 : cachedCount / total,
                minHeight: 4,
                borderRadius: BorderRadius.circular(4),
                semanticsLabel: '已缓存 $cachedCount / $total 章',
              ),
              const SizedBox(height: 20),
              if (_supportsIllustrations) _illustrationOption(state.running),
              if (remaining == 0)
                const Text('当前已是最后一章')
              else
                _cacheButtons(
                  context,
                  running: state.running,
                  remaining: remaining,
                ),
              const SizedBox(height: 12),
              _exportAction(true),
              if (_lastExportResult != null) ...[
                const SizedBox(height: 12),
                _exportResultCard(true),
              ],
              if (state.running) ...[
                const SizedBox(height: 16),
                DecoratedBox(
                  decoration: BoxDecoration(
                    color: preset.fieldColor,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: preset.borderColor),
                  ),
                  child: Padding(
                    padding: const EdgeInsets.all(12),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        Text(
                          '正在缓存 ${state.completed} / ${state.total} 章',
                          style: TextStyle(
                            color: preset.textColor,
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                        const SizedBox(height: 8),
                        LinearProgressIndicator(
                          value: state.fraction,
                          semanticsLabel:
                              '本次缓存 ${state.completed} / ${state.total} 章',
                        ),
                        const SizedBox(height: 8),
                        TextButton.icon(
                          style: TextButton.styleFrom(
                            minimumSize: const Size(0, 48),
                          ),
                          onPressed: _cancel,
                          icon: const Icon(LucideIcons.circle_stop, size: 18),
                          label: const Text('停止缓存'),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
              if (message != null) ...[
                const SizedBox(height: 12),
                Semantics(liveRegion: true, child: Text(message)),
              ],
              if (!state.running &&
                  state.missingIllustrationChapters.isNotEmpty)
                MissingIllustrationChapters(
                  chapters: state.missingIllustrationChapters,
                  onRetry: () => unawaited(_batch.retryMissingIllustrations()),
                ),
              const SizedBox(height: 16),
              Text(_description, style: secondary),
              const SizedBox(height: 8),
              Text(
                '关闭面板会继续后台下载，主动点「停止缓存」才停止。「缓存后面全部章节」「缓存整书」以及导出的章节一直保留；自动缓存最多保留 '
                '$capacity 章或 80 MB，超出后清理较久未读的。',
                style: secondary,
              ),
              if (widget.extraSection != null) widget.extraSection!,
            ],
          ),
        );
      },
    );
  }
}
