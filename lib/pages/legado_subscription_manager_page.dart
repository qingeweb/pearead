import 'package:material_ui/material_ui.dart';

import 'legado_subscription_catalog_page.dart';
import '../services/legado_subscription_store.dart';

/// 开源阅读风格的「书源订阅」管理页：保存订阅链接，一键拉取/更新对应书源。
class LegadoSubscriptionManagerPage extends StatefulWidget {
  const LegadoSubscriptionManagerPage({super.key});

  @override
  State<LegadoSubscriptionManagerPage> createState() =>
      _LegadoSubscriptionManagerPageState();
}

class _LegadoSubscriptionManagerPageState
    extends State<LegadoSubscriptionManagerPage> {
  final _store = LegadoSubscriptionStore.instance;
  final _selected = <String>{};
  bool _selectionMode = false;
  bool _busy = false;
  String? _progress;

  @override
  void initState() {
    super.initState();
    _store.addListener(_onStoreChanged);
    _store.init();
  }

  @override
  void dispose() {
    _store.removeListener(_onStoreChanged);
    super.dispose();
  }

  void _onStoreChanged() {
    if (mounted) setState(() {});
  }

  void _snack(String message) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(message)));
  }

  Future<void> _addDialog() async {
    final urlCtrl = TextEditingController();
    final titleCtrl = TextEditingController();
    final result = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('添加书源订阅'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: urlCtrl,
              autofocus: true,
              decoration: const InputDecoration(
                labelText: '订阅地址',
                hintText:
                    'https://dy.miaogongzi.cc/ 或 yuedu://rsssource/importonline?src=...',
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: titleCtrl,
              decoration: const InputDecoration(
                labelText: '名称（可选）',
                hintText: '留空自动取域名',
              ),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('保存'),
          ),
        ],
      ),
    );
    if (result != true) return;
    try {
      final subs = await _store.addFromUrl(
        urlCtrl.text,
        title: titleCtrl.text.trim().isEmpty ? null : titleCtrl.text,
      );
      if (subs.length > 1) {
        _snack('已从页面识别并添加 ${subs.length} 条订阅规则');
      } else if (subs.length == 1) {
        final sub = subs.first;
        if (sub.isRuleSubscription && mounted) {
          await Navigator.push<void>(
            context,
            MaterialPageRoute<void>(
              builder: (_) => LegadoSubscriptionCatalogPage(sub: sub),
            ),
          );
        } else {
          _snack('已添加订阅「${sub.title}」，可点刷新导入书源');
        }
      }
    } catch (e) {
      _snack('添加失败：$e');
    } finally {
      urlCtrl.dispose();
      titleCtrl.dispose();
    }
  }

  Future<void> _openCatalog(LegadoSubscription sub) async {
    if (!sub.isRuleSubscription) {
      _snack('该订阅为直链书源 JSON，点「立即更新」即可导入');
      return;
    }
    await Navigator.push<void>(
      context,
      MaterialPageRoute<void>(
        builder: (_) => LegadoSubscriptionCatalogPage(sub: sub),
      ),
    );
  }

  Future<void> _editTitleDialog(LegadoSubscription sub) async {
    final ctrl = TextEditingController(text: sub.title);
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('重命名订阅'),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          decoration: const InputDecoration(labelText: '名称'),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('保存'),
          ),
        ],
      ),
    );
    if (ok == true && ctrl.text.trim().isNotEmpty) {
      await _store.setTitle(sub.url, ctrl.text.trim());
    }
    ctrl.dispose();
  }

  Future<void> _refreshOne(LegadoSubscription sub) async {
    if (sub.isRuleSubscription && sub.selectedLinks.isEmpty) {
      await _openCatalog(sub);
      return;
    }
    setState(() {
      _busy = true;
      _progress = '正在更新订阅：${sub.title}';
    });
    try {
      final count = await _store.refreshOne(sub, onProgress: (p) {
        if (mounted) setState(() => _progress = p);
      });
      _snack('「${sub.title}」已更新，导入/合并 $count 个书源');
    } catch (e) {
      _snack('更新「${sub.title}」失败：$e');
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _progress = null;
        });
      }
    }
  }

  Future<void> _refreshAll() async {
    setState(() {
      _busy = true;
      _progress = '准备更新订阅…';
    });
    try {
      final res = await _store.refreshEnabled(onProgress: (p) {
        if (mounted) setState(() => _progress = p);
      });
      _snack('订阅更新完成：成功 ${res.ok}，合并书源 ${res.sources}，失败 ${res.failed}');
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _progress = null;
        });
      }
    }
  }

  Future<void> _deleteSelected() async {
    final urls = Set<String>.of(_selected);
    if (urls.isEmpty) return;
    final n = await _store.removeAll(urls);
    setState(() {
      _selected.clear();
      _selectionMode = false;
    });
    _snack('已删除 $n 条订阅');
  }

  String _formatTime(int ms) {
    if (ms <= 0) return '尚未更新';
    final dt = DateTime.fromMillisecondsSinceEpoch(ms);
    return '${dt.year}-${dt.month.toString().padLeft(2, '0')}-'
        '${dt.day.toString().padLeft(2, '0')} '
        '${dt.hour.toString().padLeft(2, '0')}:'
        '${dt.minute.toString().padLeft(2, '0')}';
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final items = _store.items;
    final allSelected = items.isNotEmpty && _selected.length == items.length;

    return Scaffold(
      appBar: AppBar(
        title: Text(_selectionMode
            ? '已选 ${_selected.length} 条订阅'
            : '订阅源管理（${items.length}）'),
        leading: _selectionMode
            ? IconButton(
                tooltip: '退出多选',
                icon: const Icon(Icons.close),
                onPressed: () => setState(() {
                  _selectionMode = false;
                  _selected.clear();
                }),
              )
            : null,
        actions: [
          if (_selectionMode) ...[
            TextButton.icon(
              onPressed: () => setState(() {
                if (allSelected) {
                  _selected.clear();
                } else {
                  _selected.addAll(items.map((e) => e.url));
                }
              }),
              icon: Icon(allSelected
                  ? Icons.check_box
                  : Icons.check_box_outline_blank),
              label: Text(allSelected ? '取消全选' : '全选'),
            ),
            IconButton(
              tooltip: '删除所选订阅',
              onPressed: _selected.isEmpty ? null : _deleteSelected,
              icon: const Icon(Icons.delete_outline),
            ),
          ] else ...[
            IconButton(
              tooltip: '更新全部订阅',
              onPressed: _busy || items.isEmpty ? null : _refreshAll,
              icon: const Icon(Icons.sync),
            ),
            IconButton(
              tooltip: '多选管理',
              onPressed: items.isEmpty
                  ? null
                  : () => setState(() => _selectionMode = true),
              icon: const Icon(Icons.checklist),
            ),
            IconButton(
              tooltip: '添加订阅',
              icon: const Icon(Icons.add),
              onPressed: _addDialog,
            ),
          ],
        ],
      ),
      body: Column(
        children: [
          if (_busy && _progress != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 4),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const LinearProgressIndicator(),
                  const SizedBox(height: 4),
                  Text(
                    _progress!,
                    style: Theme.of(context).textTheme.bodySmall,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
          Expanded(
            child: items.isEmpty
                ? Center(
                    child: Padding(
                      padding: const EdgeInsets.all(24),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(Icons.rss_feed_outlined,
                              size: 48, color: cs.onSurfaceVariant),
                          const SizedBox(height: 12),
                          const Text(
                            '尚未添加书源订阅\n添加订阅链接后可一键批量导入并持续更新书源',
                            textAlign: TextAlign.center,
                          ),
                          const SizedBox(height: 16),
                          FilledButton.tonalIcon(
                            onPressed: _addDialog,
                            icon: const Icon(Icons.add),
                            label: const Text('添加订阅'),
                          ),
                        ],
                      ),
                    ),
                  )
                : ListView.separated(
                    padding: const EdgeInsets.all(12),
                    itemCount: items.length,
                    separatorBuilder: (_, _) => const SizedBox(height: 8),
                    itemBuilder: (ctx, idx) {
                      final sub = items[idx];
                      final selected = _selected.contains(sub.url);
                      return Card(
                        margin: EdgeInsets.zero,
                        child: ListTile(
                          onTap: _selectionMode
                              ? () => setState(() {
                                  if (selected) {
                                    _selected.remove(sub.url);
                                  } else {
                                    _selected.add(sub.url);
                                  }
                                })
                              : sub.isRuleSubscription
                                  ? () => _openCatalog(sub)
                                  : null,
                          leading: _selectionMode
                              ? Checkbox(
                                  value: selected,
                                  onChanged: (_) => setState(() {
                                    if (selected) {
                                      _selected.remove(sub.url);
                                    } else {
                                      _selected.add(sub.url);
                                    }
                                  }),
                                )
                              : const Icon(Icons.rss_feed),
                          title: Text(
                            sub.title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                          ),
                          subtitle: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                sub.url,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: Theme.of(ctx).textTheme.bodySmall,
                              ),
                              const SizedBox(height: 2),
                              Text(
                                '上次更新：${_formatTime(sub.lastUpdatedAt)}'
                                '${sub.lastSourceCount > 0 ? ' · ${sub.lastSourceCount} 个书源' : ''}'
                                '${sub.isRuleSubscription ? ' · 已选 ${sub.selectedLinks.length} 个分类' : ''}',
                                style: Theme.of(ctx).textTheme.bodySmall,
                              ),
                              if (sub.lastError.isNotEmpty)
                                Padding(
                                  padding: const EdgeInsets.only(top: 2),
                                  child: Text(
                                    '最近失败：${sub.lastError}',
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontSize: 11,
                                      color: cs.error,
                                    ),
                                  ),
                                ),
                            ],
                          ),
                          trailing: _selectionMode
                              ? null
                              : Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    IconButton(
                                      tooltip: '立即更新',
                                      onPressed:
                                          _busy ? null : () => _refreshOne(sub),
                                      icon: const Icon(Icons.refresh, size: 20),
                                    ),
                                    PopupMenuButton<String>(
                                      tooltip: '订阅操作',
                                      onSelected: (act) async {
                                        if (act == 'rename') {
                                          await _editTitleDialog(sub);
                                        } else if (act == 'delete') {
                                          await _store.removeAll([sub.url]);
                                          _snack('已删除订阅「${sub.title}」');
                                        }
                                      },
                                      itemBuilder: (_) => const [
                                        PopupMenuItem(
                                          value: 'rename',
                                          child: Text('重命名'),
                                        ),
                                        PopupMenuItem(
                                          value: 'delete',
                                          child: Text('删除订阅'),
                                        ),
                                      ],
                                    ),
                                  ],
                                ),
                        ),
                      );
                    },
                  ),
          ),
        ],
      ),
    );
  }
}
