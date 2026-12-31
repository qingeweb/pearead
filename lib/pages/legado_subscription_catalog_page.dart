import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../services/legado_source_io.dart';
import '../services/legado_subscription_store.dart';

/// 开源阅读风格的「订阅分类」页：读取订阅源目录页里的书源合辑，
/// 让用户勾选需要导入的链接，而不是一次性全量导入。
class LegadoSubscriptionCatalogPage extends StatefulWidget {
  const LegadoSubscriptionCatalogPage({super.key, required this.sub});

  final LegadoSubscription sub;

  @override
  State<LegadoSubscriptionCatalogPage> createState() =>
      _LegadoSubscriptionCatalogPageState();
}

class _LegadoSubscriptionCatalogPageState
    extends State<LegadoSubscriptionCatalogPage> {
  final _store = LegadoSubscriptionStore.instance;
  final _selected = <String>{};
  List<LegadoCatalogEntry> _entries = const [];
  bool _loading = true;
  bool _busy = false;
  String? _progress;
  String? _error;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final entries = await _store.fetchEntries(widget.sub);
      if (!mounted) return;
      final remembered = widget.sub.selectedLinks.toSet();
      setState(() {
        _entries = entries;
        _selected
          ..clear()
          ..addAll(entries
              .where((e) => remembered.contains(e.srcUrl))
              .map((e) => e.srcUrl));
        _loading = false;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _error = e.toString();
        _loading = false;
      });
    }
  }

  void _snack(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
      ..hideCurrentSnackBar()
      ..showSnackBar(SnackBar(content: Text(msg)));
  }

  Future<void> _importSelected() async {
    if (_selected.isEmpty || _busy) return;
    setState(() {
      _busy = true;
      _progress = '准备导入所选书源…';
    });
    try {
      final count = await _store.importSelected(
        widget.sub,
        _selected,
        onProgress: (p) {
          if (mounted) setState(() => _progress = p);
        },
      );
      if (!mounted) return;
      Navigator.pop(context, count);
      _snack('已按选择导入/合并 $count 个书源');
    } catch (e) {
      if (!mounted) return;
      _snack('导入失败：$e');
    } finally {
      if (mounted) {
        setState(() {
          _busy = false;
          _progress = null;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final allSelected = _entries.isNotEmpty && _selected.length == _entries.length;

    return Scaffold(
      appBar: AppBar(
        title: Text('订阅分类 · ${widget.sub.title}'),
        actions: [
          if (_entries.isNotEmpty)
            TextButton.icon(
              onPressed: () => setState(() {
                if (allSelected) {
                  _selected.clear();
                } else {
                  _selected.addAll(_entries.map((e) => e.srcUrl));
                }
              }),
              icon: Icon(allSelected
                  ? Icons.check_box
                  : Icons.check_box_outline_blank),
              label: Text(allSelected ? '取消全选' : '全选'),
            ),
          IconButton(
            tooltip: '重新读取目录',
            onPressed: _busy ? null : _load,
            icon: const Icon(Icons.refresh),
          ),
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
            child: _loading
                ? const Center(child: CircularProgressIndicator())
                : _error != null
                    ? Center(
                        child: Padding(
                          padding: const EdgeInsets.all(24),
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Icon(Icons.error_outline,
                                  size: 48, color: cs.error),
                              const SizedBox(height: 12),
                              Text('读取订阅分类失败：$_error',
                                  textAlign: TextAlign.center),
                              const SizedBox(height: 16),
                              FilledButton.tonal(
                                onPressed: _load,
                                child: const Text('重试'),
                              ),
                            ],
                          ),
                        ),
                      )
                    : _entries.isEmpty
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
                                    '该订阅目录页未找到可导入的书源链接',
                                    textAlign: TextAlign.center,
                                  ),
                                ],
                              ),
                            ),
                          )
                        : ListView.separated(
                            padding: const EdgeInsets.all(12),
                            itemCount: _entries.length,
                            separatorBuilder: (_, _) => const SizedBox(height: 8),
                            itemBuilder: (ctx, idx) {
                              final entry = _entries[idx];
                              final checked = _selected.contains(entry.srcUrl);
                              final host = Uri.tryParse(entry.srcUrl)?.host ?? '';
                              return Card(
                                margin: EdgeInsets.zero,
                                child: InkWell(
                                  borderRadius: BorderRadius.circular(12),
                                  onTap: () => setState(() {
                                    if (checked) {
                                      _selected.remove(entry.srcUrl);
                                    } else {
                                      _selected.add(entry.srcUrl);
                                    }
                                  }),
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 8,
                                      vertical: 4,
                                    ),
                                    child: Row(
                                      children: [
                                        Checkbox(
                                          value: checked,
                                          onChanged: (_) => setState(() {
                                            if (checked) {
                                              _selected.remove(entry.srcUrl);
                                            } else {
                                              _selected.add(entry.srcUrl);
                                            }
                                          }),
                                        ),
                                        Expanded(
                                          child: Column(
                                            crossAxisAlignment:
                                                CrossAxisAlignment.start,
                                            children: [
                                              Text(
                                                entry.title,
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                                style: Theme.of(ctx)
                                                    .textTheme
                                                    .titleMedium,
                                              ),
                                              const SizedBox(height: 2),
                                              Text(
                                                [
                                                  if (entry.note.isNotEmpty)
                                                    entry.note,
                                                  host,
                                                ].join(' · '),
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                                style: Theme.of(ctx)
                                                    .textTheme
                                                    .bodySmall,
                                              ),
                                            ],
                                          ),
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              );
                            },
                          ),
          ),
          if (!_loading && _error == null && _entries.isNotEmpty)
            SafeArea(
              child: Container(
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 10),
                decoration: BoxDecoration(
                  border: Border(top: BorderSide(color: cs.outlineVariant)),
                ),
                child: Row(
                  children: [
                    Text('已选 ${_selected.length} / ${_entries.length}'),
                    const Spacer(),
                    FilledButton.icon(
                      onPressed: _selected.isEmpty || _busy
                          ? null
                          : _importSelected,
                      icon: const Icon(Icons.download, size: 18),
                      label: Text('导入所选${_selected.isEmpty ? '' : ' (${_selected.length})'}'),
                    ),
                  ],
                ),
              ),
            ),
        ],
      ),
    );
  }
}
