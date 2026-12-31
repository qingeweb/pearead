import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../models/legado_book_source.dart';
import '../services/legado_source_store.dart';
import '../services/plugin_manager.dart';
import 'legado_source_manager_page.dart';
import 'legado_subscription_manager_page.dart';

/// 首页书源集合页：把 Legado 直接导入与订阅源导入的书源统一收拢到一处，
/// 默认只渲染前若干条，按「发现能力 / 分组 / 关键词」筛选后再展开，
/// 避免导入上千个书源时首页切换面板被一次性铺满、难以滑动查找。
class LegadoSourceCollectionPage extends StatefulWidget {
  const LegadoSourceCollectionPage({super.key});

  @override
  State<LegadoSourceCollectionPage> createState() =>
      _LegadoSourceCollectionPageState();
}

class _LegadoSourceCollectionPageState
    extends State<LegadoSourceCollectionPage> {
  final _store = LegadoSourceStore.instance;
  final _searchCtrl = TextEditingController();
  String _filter = '全部';
  int _limit = 60;

  static const _pageSize = 60;
  static const _presets = ['全部', '带发现', '仅搜索', '已启用', '已禁用'];

  @override
  void initState() {
    super.initState();
    _store.addListener(_onChanged);
    unawaited(_store.init());
  }

  @override
  void dispose() {
    _store.removeListener(_onChanged);
    _searchCtrl.dispose();
    super.dispose();
  }

  void _onChanged() {
    if (mounted) setState(() {});
  }

  List<LegadoBookSource> get _filtered {
    final q = _searchCtrl.text.trim().toLowerCase();
    final items = _store.sources.where((s) {
      switch (_filter) {
        case '带发现':
          if (!s.supportsExplore) return false;
        case '仅搜索':
          if (s.supportsExplore) return false;
        case '已启用':
          if (!s.enabled) return false;
        case '已禁用':
          if (s.enabled) return false;
      }
      if (q.isEmpty) return true;
      return s.bookSourceName.toLowerCase().contains(q) ||
          s.bookSourceUrl.toLowerCase().contains(q) ||
          s.bookSourceGroup.toLowerCase().contains(q);
    }).toList();

    // 首页以「可用 + 带发现」优先，再按当前激活源置顶，其余按名称排序。
    final active = _store.activeSourceUrl;
    int score(LegadoBookSource s) =>
        (s.enabled ? 0 : 8) +
        (s.supportsExplore ? 0 : 2) +
        (s.bookSourceUrl == active ? -4 : 0);
    items.sort((a, b) {
      final byScore = score(a).compareTo(score(b));
      if (byScore != 0) return byScore;
      return a.bookSourceName.compareTo(b.bookSourceName);
    });
    return items;
  }

  Future<void> _select(LegadoBookSource src) async {
    await PluginManager.instance.setActiveSource(null);
    await LegadoSourceStore.instance.setActiveSource(src.bookSourceUrl);
    if (mounted) Navigator.pop(context, src.bookSourceUrl);
  }

  void _openPage(MaterialPageRoute<void> route) {
    Navigator.push(context, route).then((_) {
      if (mounted) setState(() {});
    });
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final all = _filtered;
    final shown = all.take(_limit).toList(growable: false);
    final exploreCount = _store.enabledSources
        .where((s) => s.supportsExplore)
        .length;
    final chips = <String>[..._presets, ..._store.allGroups];
    if (!chips.contains(_filter)) _filter = '全部';

    return Scaffold(
      appBar: AppBar(
        title: Text('书源集合（${_store.sources.length}）'),
        actions: [
          PopupMenuButton<String>(
            tooltip: '管理书源',
            onSelected: (v) {
              if (v == 'sources') {
                _openPage(
                  MaterialPageRoute<void>(
                    builder: (_) => const LegadoSourceManagerPage(),
                  ),
                );
              } else if (v == 'subscriptions') {
                _openPage(
                  MaterialPageRoute<void>(
                    builder: (_) => const LegadoSubscriptionManagerPage(),
                  ),
                );
              }
            },
            itemBuilder: (_) => const [
              PopupMenuItem(value: 'sources', child: Text('Legado 书源管理')),
              PopupMenuItem(value: 'subscriptions', child: Text('订阅源管理')),
            ],
          ),
        ],
      ),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
            child: TextField(
              controller: _searchCtrl,
              decoration: InputDecoration(
                prefixIcon: const Icon(Icons.search, size: 20),
                hintText: '搜索书源名称、域名或分组',
                isDense: true,
                border: OutlineInputBorder(
                  borderRadius: BorderRadius.circular(12),
                ),
                suffixIcon: _searchCtrl.text.isEmpty
                    ? null
                    : IconButton(
                        icon: const Icon(Icons.clear, size: 18),
                        onPressed: () {
                          _searchCtrl.clear();
                          setState(() {});
                        },
                      ),
              ),
              onChanged: (_) => setState(() => _limit = _pageSize),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    '已启用 ${_store.enabledSources.length} 个 · 带发现 $exploreCount 个 · 当前结果 ${all.length} 个',
                    style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ),
              ],
            ),
          ),
          SizedBox(
            height: 44,
            child: ListView.separated(
              padding: const EdgeInsets.symmetric(horizontal: 12),
              scrollDirection: Axis.horizontal,
              itemCount: chips.length,
              separatorBuilder: (_, _) => const SizedBox(width: 6),
              itemBuilder: (_, i) {
                final g = chips[i];
                return ChoiceChip(
                  label: Text(g),
                  selected: _filter == g,
                  onSelected: (_) => setState(() {
                    _filter = g;
                    _limit = _pageSize;
                  }),
                );
              },
            ),
          ),
          const Divider(height: 1),
          Expanded(
            child: shown.isEmpty
                ? Center(
                    child: Padding(
                      padding: const EdgeInsets.all(24),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(
                            Icons.library_books_outlined,
                            size: 44,
                            color: cs.onSurfaceVariant,
                          ),
                          const SizedBox(height: 10),
                          const Text(
                            '没有符合条件的书源\n可调整筛选条件，或前往「Legado 书源 / 订阅源」导入',
                            textAlign: TextAlign.center,
                          ),
                        ],
                      ),
                    ),
                  )
                : ListView.separated(
                    padding: const EdgeInsets.fromLTRB(12, 8, 12, 20),
                    itemCount: shown.length + (all.length > shown.length ? 1 : 0),
                    separatorBuilder: (_, _) => const SizedBox(height: 6),
                    itemBuilder: (ctx, idx) {
                      if (idx == shown.length) {
                        return Padding(
                          padding: const EdgeInsets.symmetric(vertical: 8),
                          child: OutlinedButton.icon(
                            onPressed: () => setState(
                              () => _limit += _pageSize,
                            ),
                            icon: const Icon(Icons.expand_more),
                            label: Text(
                              '加载更多（已显示 ${shown.length} / ${all.length}）',
                            ),
                          ),
                        );
                      }
                      final src = shown[idx];
                      final isActive =
                          _store.activeSourceUrl == src.bookSourceUrl;
                      return ListTile(
                        shape: RoundedRectangleBorder(
                          borderRadius: BorderRadius.circular(12),
                        ),
                        tileColor: isActive
                            ? cs.secondaryContainer.withValues(alpha: 0.5)
                            : null,
                        dense: true,
                        leading: Icon(
                          src.supportsExplore
                              ? Icons.explore_outlined
                              : Icons.search,
                          size: 20,
                        ),
                        title: Text(
                          src.bookSourceName,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        subtitle: Text(
                          [
                            if (!src.enabled) '已禁用',
                            if (src.supportsExplore) '发现',
                            if (src.supportsSearch) '搜索',
                            if (src.bookSourceGroup.isNotEmpty)
                              src.bookSourceGroup,
                            src.bookSourceUrl,
                          ].join(' · '),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        trailing: isActive
                            ? Icon(Icons.check_circle, color: cs.secondary)
                            : (src.enabled ? null : const Icon(Icons.block)),
                        onTap: src.enabled
                            ? () => _select(src)
                            : () {
                                ScaffoldMessenger.of(context).showSnackBar(
                                  SnackBar(
                                    content: Text(
                                      '「${src.bookSourceName}」已禁用，请先在书源管理中启用',
                                    ),
                                  ),
                                );
                              },
                      );
                    },
                  ),
          ),
        ],
      ),
    );
  }
}
