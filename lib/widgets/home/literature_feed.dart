import 'package:material_ui/material_ui.dart';

import '../../models/media_item.dart';
import '../../services/api_client.dart';
import '../home/home_design.dart';
import '../home/home_media_card.dart';
import '../home/home_shelf.dart' show homeCardExtent, homeGutter, homeGridGap;
import '../../pages/detail_page.dart';

/// 首页「出版」频道：题材胶囊 + 经典作家/作品精准检索流。
///
/// 与 Android 4.4 lite版 `BookStoreView` 的出版频道严格同源：
/// 同一套题材、同一套查询词、同一套网文过滤规则，保证两端内容一致。
const List<String> literatureCategories = [
  '经典名著',
  '现代文学',
  '外国文学',
  '散文随笔',
  '诗歌',
  '传记',
  '当代文学',
  '古典文学',
  '戏剧',
];

const List<List<String>> literatureQueries = [
  ['四大名著', '世界名著', '名著', '红楼梦', '西游记', '水浒传', '三国演义'],
  ['现代文学', '鲁迅', '老舍', '茅盾', '巴金', '沈从文', '围城'],
  ['外国文学', '世界经典', '托尔斯泰', '陀思妥耶夫斯基', '加缪', '雨果', '巴尔扎克'],
  ['散文', '随笔', '汪曾祺', '史铁生', '朱自清', '梁实秋'],
  ['诗歌', '诗集', '唐诗', '宋词', '李白', '苏轼'],
  ['传记', '人物传记', '自传', '名人传'],
  ['当代文学', '余华', '莫言', '路遥', '陈忠实', '贾平凹'],
  ['古典文学', '古诗词', '文言文', '史记', '资治通鉴', '聊斋'],
  ['戏剧', '剧本', '莎士比亚', '曹禺', '茶馆'],
];

/// 经典作家：只用于匹配 author 字段或书名主干，避免「四大名著历险记」这类
/// 借经典名头的网文因为子串命中而被误放行。
final RegExp _litAuthor = RegExp(
  '鲁迅|老舍|茅盾|巴金|沈从文|钱钟书|'
  '余华|莫言|路遥|陈忠实|贾平凹|汪曾祺|史铁生|朱自清|梁实秋|张爱玲|萧红|'
  '托尔斯泰|陀思妥耶夫斯基|加缪|雨果|巴尔扎克|屠格涅夫|契诃夫|莎士比亚|'
  '塞万提斯|海明威|马尔克斯|川端康成|李白|杜甫|苏轼|李清照',
);

/// 经典书名主干（精确匹配，不做子串包含）。
const Set<String> _litClassicTitles = {
  '四大名著', '红楼梦', '西游记', '水浒传', '三国演义',
  '围城', '茶馆', '雷雨', '复活', '安娜·卡列尼娜', '罪与罚',
  '基督山伯爵', '白鹿原', '平凡的世界', '我的阿勒泰', '百年孤独',
  '局外人', '月亮与六便士', '傲慢与偏见', '简·爱',
  '史记', '资治通鉴', '聊斋', '唐诗', '宋词', '诗经', '楚辞',
  '儒林外史', '骆驼祥子', '四世同堂',
  '边城', '呼兰河传', '活着', '许三观卖血记', '丰乳肥臀',
};

final RegExp _webCat = RegExp(
  '玄幻|奇幻|仙侠|武侠|都市|异能|科幻|游戏|竞技|轻小说|二次元|'
  '历史军事|军事|悬疑|灵异|推理|言情|古言|现言|总裁|豪门|婚恋|'
  '同人|的其他|短剧|漫剧|漫画|有声|儿童文学|童话|冒险|教辅|励志|经管|'
  '网络文学|网文|网络小说',
);

/// 出版题材分类/标签：作为「出版」的正向证据之一。
final RegExp _pubCat = RegExp(
  '文学|名著|散文|随笔|诗歌|诗集|传记|自传|戏剧|剧本|'
  '古典|纪实|非虚构|社科|哲学|历史|美学|艺术|科普|'
  '全集|文集|选集|诗词|文言|国学|经史|回忆录|人物志',
);

final RegExp _webTitle = RegExp(
  '系统|玄幻|修仙|斗气|灵气|穿越|重生|仙尊|魔帝|赘婿|战神|总裁|'
  '甜宠|网游|末日|丧尸|无限流|签到|金手指|无敌|封神|妖王|炼丹|'
  '宗门|机甲|星际|快穿|宫斗|宅斗|异能|长生|青衣不可敌|历险记|奇遇记|'
  '开局|穿书|反派|甜妻|娇妻|奶爸|神医|我给|降临|归来',
);

/// 书名主干：去掉「中国」前缀与括号/卷次后缀后再与经典书名精确比对。
String _litTitleStem(String title) => title
    .replaceFirst(RegExp(r'^中国'), '')
    .replaceFirst(RegExp(r'[（(【\[:：·].*$'), '')
    .trim();

/// 首页「出版」频道宽口径判定：搜索词本身已是出版题材，只要剔除明显网文，
/// 避免把真正的出版书误杀，保证各题材首屏有内容。
bool isLiteratureFeedItem(MediaItem item) {
  if (item.kind != 'book') return false;
  if (_webTitle.hasMatch(item.title)) return false;
  final stem = _litTitleStem(item.title);
  if (_litClassicTitles.contains(stem) ||
      _litAuthor.hasMatch(item.author) ||
      _litAuthor.hasMatch(stem)) {
    return true;
  }
  final catText = [...item.categories, item.badge].join(' ');
  if (_webCat.hasMatch(catText)) return false;
  if (_webTitle.hasMatch(item.intro) && !_litClassicTitles.contains(stem)) {
    return false;
  }
  return true;
}

/// 书架「出版 / 小说」分类判定：必须有明确出版证据（经典作家、经典书名或
/// 出版题材分类）才计入「出版」，其余 `book` 全部计入「小说」。
///
/// 旧版把「未被网文词命中」默认算出版，导致出版分类什么小说都有、小说分类
/// 反而只剩命中网文词的一小部分；这里改为正向证据判定，让两类互斥且完整覆盖。
bool isLiteratureBook(MediaItem item) {
  if (item.kind != 'book') return false;
  if (_webTitle.hasMatch(item.title)) return false;
  final catText = [...item.categories, item.badge].join(' ');
  if (_webCat.hasMatch(catText)) return false;
  final stem = _litTitleStem(item.title);
  if (_litClassicTitles.contains(stem)) return true;
  if (_litAuthor.hasMatch(item.author) || _litAuthor.hasMatch(stem)) {
    return true;
  }
  return _pubCat.hasMatch(catText);
}

class LiteratureFeed extends StatefulWidget {
  const LiteratureFeed({super.key});

  @override
  State<LiteratureFeed> createState() => _LiteratureFeedState();
}

class _LiteratureFeedState extends State<LiteratureFeed> {
  int _cat = 0;
  int _generation = 0;
  int _page = 2;
  bool _loading = false;
  bool _exhausted = false;
  String? _error;
  final List<MediaItem> _items = [];
  final Set<String> _ids = <String>{};
  // 题材首屏缓存：切走再回来或重复点同一题材直接秒开，不重复发网络请求。
  final Map<int, List<MediaItem>> _cache = <int, List<MediaItem>>{};
  final ScrollController _catController = ScrollController();
  final ScrollController _gridController = ScrollController();

  @override
  void initState() {
    super.initState();
    _gridController.addListener(_onScroll);
    _loadCategory(0);
  }

  @override
  void dispose() {
    _gridController.removeListener(_onScroll);
    _gridController.dispose();
    _catController.dispose();
    super.dispose();
  }

  void _onScroll() {
    if (_gridController.position.extentAfter < 240 &&
        !_loading &&
        !_exhausted &&
        _error == null) {
      _loadMore();
    }
  }

  Future<void> _loadCategory(int index) async {
    final generation = ++_generation;
    final cached = _cache[index];
    setState(() {
      _cat = index;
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
      _page = 2;
    });
    _scrollCatChipIntoView(index);
    if (cached != null) return;

    // 并行检索前 3 个精准词，按词序归并去重：首屏耗时从「词数 × RTT」降到约 1 次 RTT。
    // 每路单独超时与容错：此前 Future.wait 任一路超时就整组抛异常，网络抖动时
    // 「现代文学」会整页显示「该题材暂无出版作品」，下一秒又正常。
    final queries = literatureQueries[index].take(3).toList();
    final out = <MediaItem>[];
    final seen = <String>{};
    final pages = await Future.wait(
      queries.map(
        (q) => ApiClient.instance
            .search(q, page: 1)
            .timeout(const Duration(seconds: 10))
            .catchError((_) => <String, dynamic>{}),
      ),
    );
    if (generation != _generation || !mounted) return;
    var failed = 0;
    for (final payload in pages) {
      if (payload.isEmpty) {
        failed++;
        continue;
      }
      for (final item in parseMediaItems(payload, kind: 'book')) {
        if (!isLiteratureFeedItem(item)) continue;
        if (seen.add(item.id)) out.add(item);
      }
    }
    if (out.isEmpty) {
      setState(() {
        _loading = false;
        _error = failed == pages.length
            ? '加载失败，点此重试'
            : '该题材暂无出版作品，可切换题材或点此重试';
      });
      return;
    }
    _cache[index] = out;
    setState(() {
      for (final item in out) {
        if (_ids.add(item.id)) _items.add(item);
      }
      _loading = false;
    });
  }

  Future<void> _loadMore() async {
    if (_loading || _exhausted) return;
    final generation = _generation;
    final queries = literatureQueries[_cat];
    final page = _page;
    final query = queries[(page - 1) % queries.length];
    setState(() => _loading = true);
    try {
      final payload = await ApiClient.instance.search(query, page: page);
      if (generation != _generation || !mounted) return;
      final parsed = parseMediaItems(payload, kind: 'book');
      var added = 0;
      for (final item in parsed) {
        if (!isLiteratureFeedItem(item)) continue;
        if (_ids.add(item.id)) {
          _items.add(item);
          added++;
        }
      }
      setState(() {
        _loading = false;
        _page = page + 1;
        if (parsed.isEmpty) _exhausted = true;
      });
      // 整页都是网文时继续翻下一页，避免误以为没书。
      if (added == 0 && parsed.isNotEmpty && page < 30) {
        _loadMore();
      }
    } catch (_) {
      if (generation != _generation || !mounted) return;
      setState(() {
        _loading = false;
        _error = '加载失败，点此重试';
      });
    }
  }

  void _scrollCatChipIntoView(int index) {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!_catController.hasClients) return;
      const chipWidth = 96.0;
      final target = index * chipWidth - _catController.position.viewportDimension / 2 + chipWidth / 2;
      _catController.animateTo(
        target.clamp(0.0, _catController.position.maxScrollExtent),
        duration: const Duration(milliseconds: 180),
        curve: Curves.easeOut,
      );
    });
  }

  @override
  Widget build(BuildContext context) {
    final palette = HomePalette.of(context);
    return RefreshIndicator(
      onRefresh: () => _loadCategory(_cat),
      color: HomePalette.accentOf(context),
      backgroundColor: palette.surface,
      child: CustomScrollView(
        controller: _gridController,
        slivers: [
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 14, 16, 6),
              child: Text(
                '出版分类',
                style: Theme.of(context).textTheme.titleMedium?.copyWith(
                      fontWeight: FontWeight.bold,
                    ),
              ),
            ),
          ),
          SliverToBoxAdapter(
            child: SizedBox(
              height: 44,
              child: ListView.builder(
                controller: _catController,
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.symmetric(horizontal: 16),
                itemCount: literatureCategories.length,
                itemBuilder: (context, index) {
                  final selected = index == _cat;
                  return Padding(
                    padding: const EdgeInsets.only(right: 10),
                    child: GestureDetector(
                      onTap: () {
                        if (index != _cat) _loadCategory(index);
                      },
                      child: Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 14,
                          vertical: 8,
                        ),
                        decoration: BoxDecoration(
                          color: selected
                              ? Theme.of(context).colorScheme.onSurface
                              : Theme.of(context).colorScheme.surface,
                          borderRadius: BorderRadius.circular(24),
                          border: selected
                              ? null
                              : Border.all(
                                  color: Theme.of(context).colorScheme.outline,
                                  width: 1,
                                ),
                        ),
                        child: Text(
                          literatureCategories[index],
                          style: Theme.of(context).textTheme.bodyMedium?.copyWith(
                                color: selected
                                    ? Theme.of(context).colorScheme.surface
                                    : Theme.of(context).colorScheme.onSurface,
                              ),
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
          ),
          SliverToBoxAdapter(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 12, 16, 6),
              child: Text(
                '${literatureCategories[_cat]} 精选',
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
                  onPressed: () => _loadCategory(_cat),
                  child: Text(_error!),
                ),
              ),
            )
          else
            // 必须是 SliverLayoutBuilder：CustomScrollView.slivers 只接受
            // RenderSliver，直接放盒子的 LayoutBuilder 会抛
            // "RenderViewport expected a child of type RenderSliver"，
            // release 包里整页就变成一块灰色的 ErrorWidget。
            SliverLayoutBuilder(
              builder: (context, constraints) {
                // 与lite版同源：dp 宽度为主，6 寸宽屏 4 列、窄手机 3 列、平板 5~6 列。
                // 边距 / 列距 / 行高与首页漫画、听书网格共用 homeGutter/homeGridGap/
                // homeCardExtent，不再贴满屏幕边缘，也不遮挡下一行书名。
                final cols = homePublicationColumns(context);
                final available = constraints.crossAxisExtent;
                final colW = (available - homeGutter * 2 -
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
                          coverFit: BoxFit.contain, // 非全幅封面自适应完整显示，不套外框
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
