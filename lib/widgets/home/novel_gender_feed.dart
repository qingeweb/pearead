import 'package:material_ui/material_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../models/media_item.dart';
import '../../services/api_client.dart';
import '../home/home_design.dart';
import '../home/home_media_card.dart';
import '../home/home_shelf.dart' show homeCardExtent, homeGutter, homeGridGap;
import '../../pages/detail_page.dart';

/// 小说频道男生/女生偏好（与 Android 4.4 lite版同源词表与交互）。
const List<String> maleNovelWords = [
  '都市',
  '玄幻',
  '系统',
  '历史',
  '仙侠',
  '科幻',
  '悬疑',
  '军事',
  '年代',
  '游戏',
];
const List<String> femaleNovelWords = [
  '言情',
  '古言',
  '现言',
  '总裁',
  '甜宠',
  '穿越',
  '重生',
  '豪门',
  '宫斗',
  '青春',
];

const String novelGenderPrefKey = 'novel_gender_mode';

/// 与lite版一致的细描边胶囊切换条：综合 / 男生 / 女生。
class NovelGenderBar extends StatelessWidget {
  const NovelGenderBar({
    super.key,
    required this.gender,
    required this.onChanged,
  });

  final String gender;
  final ValueChanged<String> onChanged;

  @override
  Widget build(BuildContext context) {
    const labels = [
      ('all', '综合'),
      ('male', '男生'),
      ('female', '女生'),
    ];
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 10, 16, 2),
      child: Row(
        children: [
          for (final entry in labels) ...[
            GestureDetector(
              onTap: () => onChanged(entry.$1),
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                decoration: BoxDecoration(
                  color: gender == entry.$1
                      ? Theme.of(context).colorScheme.onSurface
                      : Theme.of(context).colorScheme.surface,
                  borderRadius: BorderRadius.circular(24),
                  border: gender == entry.$1
                      ? null
                      : Border.all(
                          color: Theme.of(context).colorScheme.outline,
                          width: 1,
                        ),
                ),
                child: Text(
                  entry.$2,
                  style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                        color: gender == entry.$1
                            ? Theme.of(context).colorScheme.surface
                            : Theme.of(context).colorScheme.onSurface,
                      ),
                ),
              ),
            ),
            const SizedBox(width: 10),
          ],
          Expanded(
            child: Text(
              '按偏好分流推荐',
              style: Theme.of(context).textTheme.bodySmall,
            ),
          ),
        ],
      ),
    );
  }
}

/// 男生/女生推荐流：并行检索前 3 个精准词、按词序归并去重、缓存 + 按词独立分页。
class NovelGenderFeed extends StatefulWidget {
  const NovelGenderFeed({
    super.key,
    required this.gender,
    required this.onChanged,
    this.scrollController,
  });

  final String gender;
  final ValueChanged<String> onChanged;
  final ScrollController? scrollController;

  @override
  State<NovelGenderFeed> createState() => _NovelGenderFeedState();
}

class _NovelGenderFeedState extends State<NovelGenderFeed> {
  static final Map<String, List<MediaItem>> _cache = {};

  int _generation = 0;
  bool _loading = false;
  bool _exhausted = false;
  String? _error;
  final List<MediaItem> _items = [];
  final Set<String> _ids = {};
  // 每个题材词维护自己的下一页 offset，避免「所有词共用页码」提前撞到
  // 番茄搜索上限（单个词约 100 条）后整页直接显示「没有更多了」。
  final Map<String, int> _nextOffsets = {};
  final Set<String> _depletedWords = {};
  int _wordCursor = 0;
  late final ScrollController _controller;
  late final bool _ownController;

  List<String> get _words =>
      widget.gender == 'female' ? femaleNovelWords : maleNovelWords;

  void _resetPagination() {
    _nextOffsets.clear();
    _depletedWords.clear();
    _wordCursor = 0;
    for (final word in _words) {
      _nextOffsets[word] = 10;
    }
  }

  @override
  void initState() {
    super.initState();
    _ownController = widget.scrollController == null;
    _controller = widget.scrollController ?? ScrollController();
    // 首页会把共享的 ScrollController 传进来，无论是否自持都必须监听，
    // 否则下滑永远不会触发 _loadMore。
    _controller.addListener(_onScroll);
    _resetPagination();
    _loadFirst();
  }

  @override
  void didUpdateWidget(NovelGenderFeed old) {
    super.didUpdateWidget(old);
    if (old.gender != widget.gender) {
      _resetPagination();
      _loadFirst();
    }
  }

  @override
  void dispose() {
    _controller.removeListener(_onScroll);
    if (_ownController) _controller.dispose();
    super.dispose();
  }

  void _onScroll() {
    if (!_controller.hasClients) return;
    if (_controller.position.extentAfter < 320 &&
        !_loading &&
        !_exhausted &&
        _error == null) {
      _loadMore();
    }
  }

  Future<void> _loadFirst() async {
    final generation = ++_generation;
    final words = _words;
    final cached = _cache[widget.gender];
    setState(() {
      _items.clear();
      _ids.clear();
      if (cached != null) {
        for (final item in cached) {
          if (_ids.add(item.id)) _items.add(item);
        }
      }
      _loading = cached == null;
      _exhausted = false;
      _error = null;
    });
    if (cached != null) return;

    try {
      final pages = await Future.wait(
        words.take(3).map((q) => ApiClient.instance.search(q, page: 1)),
      ).timeout(const Duration(seconds: 15));
      if (generation != _generation || !mounted) return;
      final out = <MediaItem>[];
      final seen = <String>{};
      for (final payload in pages) {
        for (final item in parseMediaItems(payload, kind: 'book')) {
          if (seen.add(item.id)) out.add(item);
        }
      }
      _cache[widget.gender] = out;
      if (generation != _generation || !mounted) return;
      setState(() {
        for (final item in out) {
          if (_ids.add(item.id)) _items.add(item);
        }
        _loading = false;
      });
      // 首次结果不足一屏时立刻补拉一页，避免底部空白。
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _controller.hasClients &&
            _controller.position.extentAfter < 320) {
          _loadMore();
        }
      });
    } catch (_) {
      if (generation != _generation || !mounted) return;
      setState(() {
        _loading = false;
        _error = '加载失败，点此重试';
      });
    }
  }

  Future<void> _loadMore() async {
    if (_loading || _exhausted) return;
    final generation = _generation;
    final words = _words;
    setState(() => _loading = true);
    try {
      // 一次下滑最多连续尝试 3 个题材词，凑到新书即停；某个词到底只标记该词耗尽。
      var added = 0;
      var attempts = 0;
      while (attempts < 3 && added == 0 && _depletedWords.length < words.length) {
        final query = words[_wordCursor % words.length];
        _wordCursor++;
        attempts++;
        final offset = _nextOffsets[query] ?? 10;
        if (_depletedWords.contains(query)) continue;
        Map<String, dynamic>? payload;
        for (var retry = 0; retry < 2; retry++) {
          try {
            payload = await ApiClient.instance
                .search(query, page: offset ~/ 10 + 1)
                .timeout(const Duration(seconds: 15));
            break;
          } catch (_) {
            if (retry == 1) rethrow;
          }
        }
        if (generation != _generation || !mounted) return;
        final parsed = payload == null
            ? <MediaItem>[]
            : parseMediaItems(payload, kind: 'book');
        if (parsed.isEmpty) {
          _depletedWords.add(query);
        } else {
          _nextOffsets[query] = offset + 10;
          for (final item in parsed) {
            if (_ids.add(item.id)) {
              _items.add(item);
              added++;
            }
          }
        }
      }
      if (generation != _generation || !mounted) return;
      setState(() {
        _loading = false;
        _error = null;
        _exhausted = _depletedWords.length >= words.length;
      });
    } catch (_) {
      if (generation != _generation || !mounted) return;
      setState(() {
        _loading = false;
        _error = '加载失败，点此重试';
      });
    }
  }

  Future<void> changeGender(String gender) async {
    try {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setString(novelGenderPrefKey, gender);
    } catch (_) {}
    widget.onChanged(gender);
  }

  @override
  Widget build(BuildContext context) {
    return RefreshIndicator(
      onRefresh: () async {
        _cache.remove(widget.gender);
        await _loadFirst();
      },
      color: HomePalette.accentOf(context),
      backgroundColor: HomePalette.of(context).surface,
      child: CustomScrollView(
        controller: _controller,
        slivers: [
          SliverToBoxAdapter(
            child: NovelGenderBar(
              gender: widget.gender,
              onChanged: changeGender,
            ),
          ),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 6),
              child: Text(
                widget.gender == 'female' ? '女生精选' : '男生精选',
                style: Theme.of(context).textTheme.titleMedium?.copyWith(
                      fontWeight: FontWeight.bold,
                    ),
              ),
            ),
          ),
          if (_items.isEmpty && _loading)
            const SliverFillRemaining(
              hasScrollBody: false,
              child: Center(child: CircularProgressIndicator()),
            )
          else if (_items.isEmpty && _error != null)
            SliverFillRemaining(
              hasScrollBody: false,
              child: Center(
                child: TextButton(
                  onPressed: () {
                    setState(() => _error = null);
                    _loadFirst();
                  },
                  child: Text(_error!),
                ),
              ),
            )
          else
            // CustomScrollView.slivers 只接受 RenderSliver，此处必须用
            // SliverLayoutBuilder 才能返回 SliverGrid。
            SliverLayoutBuilder(
              builder: (context, constraints) {
                // 与出版频道、首页漫画/听书同一套列数与边距口径，封面不再贴边。
                final cols = homePublicationColumns(context);
                final colW = (constraints.crossAxisExtent - homeGutter * 2 -
                        homeGridGap * (cols - 1)) /
                    cols;
                final extent = homeCardExtent(
                  context,
                  colW,
                  MediaQuery.textScalerOf(context),
                );
                return SliverPadding(
                  padding: const EdgeInsets.symmetric(horizontal: homeGutter),
                  sliver: SliverGrid(
                    delegate: SliverChildBuilderDelegate(
                      (context, index) {
                        if (index >= _items.length) return null;
                        final item = _items[index];
                        return HomeMediaCard(
                          item: item,
                          onTap: () => openBookDetail(context, item),
                          coverWidth: colW,
                          coverFit: BoxFit.contain,
                        );
                      },
                      childCount: _items.length,
                    ),
                    gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                      crossAxisCount: cols,
                      mainAxisSpacing: 20,
                      crossAxisSpacing: homeGridGap,
                      mainAxisExtent: extent,
                    ),
                  ),
                );
              },
            ),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 16),
              child: Center(
                child: _error != null
                    ? TextButton(
                        onPressed: () {
                          setState(() => _error = null);
                          _loadMore();
                        },
                        child: Text(_error!),
                      )
                    : Text(
                        _loading
                            ? '正在加载…'
                            : (_exhausted ? '没有更多了' : '下滑加载更多…'),
                        style: Theme.of(context).textTheme.bodySmall,
                      ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
