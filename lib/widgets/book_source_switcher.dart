import 'package:material_ui/material_ui.dart';

import '../pages/legado_book_pages.dart';
import '../pages/legado_source_collection_page.dart';
import '../pages/legado_source_manager_page.dart';
import '../pages/legado_subscription_manager_page.dart';
import '../pages/plugin_manager_page.dart';
import '../services/legado_source_store.dart';
import '../services/plugin_manager.dart';

/// Compact first-class book source switcher chip for the home top bar.
///
/// Under strict book-source separation, the default source is the built-in
/// official full-media WASM plugin (`org.pearead.novel_official`), side-by-side
/// with third-party WASM plugins and Legado JSON book sources.
class BookSourceSwitcherChip extends StatelessWidget {
  const BookSourceSwitcherChip({super.key});

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([
        PluginManager.instance,
        LegadoSourceStore.instance,
      ]),
      builder: (context, _) {
        final separated = PluginManager.instance.sourceSeparationEnabled;
        final activeLegado = LegadoSourceStore.instance.activeSource;
        final activePlugin = separated
            ? PluginManager.instance.effectiveActivePlugin
            : PluginManager.instance.activePlugin;
        final cs = Theme.of(context).colorScheme;

        final isLegado = activeLegado != null;
        final isPlugin = !isLegado && activePlugin != null;
        final isUnavailable = separated && !isLegado && !isPlugin;

        final label = isLegado
            ? activeLegado.bookSourceName
            : (isPlugin
                  ? activePlugin.name
                  : (isUnavailable ? '书源未就绪' : '默认书源'));

        final bgColor = isUnavailable
            ? cs.errorContainer
            : (isLegado
                  ? cs.secondaryContainer
                  : (isPlugin
                        ? cs.primaryContainer
                        : cs.surfaceContainerHighest.withValues(alpha: 0.72)));
        final fgColor = isUnavailable
            ? cs.onErrorContainer
            : (isLegado
                  ? cs.onSecondaryContainer
                  : (isPlugin ? cs.onPrimaryContainer : cs.onSurfaceVariant));

        return Material(
          color: bgColor,
          borderRadius: BorderRadius.circular(16),
          child: InkWell(
            borderRadius: BorderRadius.circular(16),
            onTap: () => showBookSourceSwitcherSheet(context),
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(
                    isUnavailable
                        ? Icons.warning_amber_rounded
                        : (isLegado
                              ? Icons.code
                              : (isPlugin
                                    ? (activePlugin.isOfficial
                                          ? Icons.verified_outlined
                                          : Icons.extension_outlined)
                                    : Icons.menu_book_outlined)),
                    size: 14,
                    color: fgColor,
                  ),
                  const SizedBox(width: 4),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 132),
                    child: Text(
                      label,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.labelMedium?.copyWith(
                        color: fgColor,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                  const SizedBox(width: 2),
                  Icon(Icons.keyboard_arrow_down, size: 15, color: fgColor),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}

/// Modal bottom sheet allowing first-class switching between WASM Plugin Book
/// Sources (defaulting to the official full-media plugin) and Legado JSON
/// Book Sources side-by-side.
Future<void> showBookSourceSwitcherSheet(BuildContext context) async {
  await Future.wait([
    PluginManager.instance.init(),
    LegadoSourceStore.instance.init(),
  ]);
  if (!context.mounted) return;
  await showModalBottomSheet<void>(
    context: context,
    showDragHandle: true,
    isScrollControlled: true,
    builder: (sheetCtx) {
      return ListenableBuilder(
        listenable: Listenable.merge([
          PluginManager.instance,
          LegadoSourceStore.instance,
        ]),
        builder: (ctx, _) {
          final separated = PluginManager.instance.sourceSeparationEnabled;
          final activeLegado = LegadoSourceStore.instance.activeSource;
          final activePlugin = separated
              ? PluginManager.instance.effectiveActivePlugin
              : PluginManager.instance.activePlugin;
          final defaultStatus =
              PluginManager.instance.defaultOfficialPluginStatus;
          final enabledPlugins = PluginManager.instance.plugins
              .where(
                (p) =>
                    p.enabled &&
                    !p.isRevoked &&
                    !PluginManager.instance.isPluginCorrupted(p),
              )
              .toList(growable: false);
          final allLegado = LegadoSourceStore.instance.enabledSources;
          // 首页切换面板不再默认展开上千个书源：统一收进「书源集合」入口，
          // 由集合页按发现能力 / 分组 / 关键词筛选并分批加载。
          final exploreLegadoCount = allLegado
              .where((s) => s.supportsExplore)
              .length;
          final cs = Theme.of(ctx).colorScheme;

          return SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(16, 4, 16, 16),
              child: ConstrainedBox(
                constraints: BoxConstraints(
                  maxHeight: MediaQuery.sizeOf(ctx).height * 0.78,
                ),
                child: SingleChildScrollView(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Wrap(
                        alignment: WrapAlignment.spaceBetween,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        spacing: 4,
                        runSpacing: 4,
                        children: [
                          Text(
                            '切换书源',
                            style: Theme.of(ctx).textTheme.titleMedium
                                ?.copyWith(fontWeight: FontWeight.bold),
                          ),
                          Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              TextButton.icon(
                                onPressed: () {
                                  Navigator.pop(sheetCtx);
                                  Navigator.push(
                                    context,
                                    MaterialPageRoute<void>(
                                      builder: (_) =>
                                          const LegadoSourceManagerPage(),
                                    ),
                                  );
                                },
                                icon: const Icon(Icons.code, size: 17),
                                label: const Text('Legado 书源'),
                              ),
                              TextButton.icon(
                                onPressed: () {
                                  Navigator.pop(sheetCtx);
                                  Navigator.push(
                                    context,
                                    MaterialPageRoute<void>(
                                      builder: (_) =>
                                          const LegadoSubscriptionManagerPage(),
                                    ),
                                  );
                                },
                                icon: const Icon(Icons.rss_feed, size: 17),
                                label: const Text('订阅源'),
                              ),
                              TextButton.icon(
                                onPressed: () {
                                  Navigator.pop(sheetCtx);
                                  Navigator.push(
                                    context,
                                    MaterialPageRoute<void>(
                                      builder: (_) => const PluginManagerPage(),
                                    ),
                                  );
                                },
                                icon: const Icon(Icons.tune, size: 17),
                                label: const Text('插件管理'),
                              ),
                            ],
                          ),
                        ],
                      ),
                      const SizedBox(height: 8),
                      if (!separated)
                        ListTile(
                          shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(12),
                          ),
                          tileColor:
                              activePlugin == null && activeLegado == null
                              ? cs.primaryContainer.withValues(alpha: 0.45)
                              : null,
                          leading: const Icon(Icons.menu_book_outlined),
                          title: const Text('内置默认（番茄）'),
                          subtitle: const Text('首页 / 搜索 / 分类 / 榜单 / 详情 / 评论'),
                          trailing: activePlugin == null && activeLegado == null
                              ? Icon(Icons.check_circle, color: cs.primary)
                              : null,
                          onTap: () async {
                            await PluginManager.instance.setActiveSource(null);
                            await LegadoSourceStore.instance.setActiveSource(
                              null,
                            );
                            if (sheetCtx.mounted) Navigator.pop(sheetCtx);
                          },
                        )
                      else if (defaultStatus != DefaultPluginStatus.ready)
                        ListTile(
                          shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(12),
                          ),
                          tileColor: cs.errorContainer.withValues(alpha: 0.45),
                          leading: Icon(
                            Icons.warning_amber_rounded,
                            color: cs.error,
                          ),
                          title: Text(
                            defaultStatus == DefaultPluginStatus.disabled
                                ? '官方全媒体书源（已禁用）'
                                : (defaultStatus ==
                                          DefaultPluginStatus.corrupted
                                      ? '官方全媒体书源（已损坏）'
                                      : '官方全媒体书源（未安装）'),
                          ),
                          subtitle: const Text('点击一键启用或恢复默认官方插件'),
                          trailing: FilledButton.tonal(
                            onPressed: () async {
                              await LegadoSourceStore.instance.setActiveSource(
                                null,
                              );
                              await PluginManager.instance
                                  .recoverDefaultOfficialPlugin();
                              if (sheetCtx.mounted) Navigator.pop(sheetCtx);
                            },
                            child: Text(
                              defaultStatus == DefaultPluginStatus.disabled
                                  ? '启用'
                                  : '恢复默认',
                            ),
                          ),
                        ),
                      const Padding(
                        padding: EdgeInsets.fromLTRB(4, 12, 4, 4),
                        child: Text(
                          'WASM 书源插件（并列切换）',
                          style: TextStyle(fontSize: 12, color: Colors.grey),
                        ),
                      ),
                      if (enabledPlugins.isNotEmpty)
                        for (final plugin in enabledPlugins)
                          ListTile(
                            shape: RoundedRectangleBorder(
                              borderRadius: BorderRadius.circular(12),
                            ),
                            tileColor:
                                activeLegado == null &&
                                    activePlugin?.id == plugin.id
                                ? cs.primaryContainer.withValues(alpha: 0.45)
                                : null,
                            leading: Icon(
                              plugin.isOfficial
                                  ? Icons.verified_outlined
                                  : Icons.extension_outlined,
                            ),
                            title: Text(
                              '${plugin.name} (${plugin.id == PluginManager.defaultOfficialPluginId ? '默认官方' : (plugin.isOfficial ? '官方签名' : '第三方')})',
                            ),
                            subtitle: Text(
                              'v${plugin.version} · ${plugin.capabilityLabels.isEmpty ? '未声明能力' : plugin.capabilityLabels.join(' / ')}',
                            ),
                            trailing:
                                activeLegado == null &&
                                    activePlugin?.id == plugin.id
                                ? Icon(Icons.check_circle, color: cs.primary)
                                : null,
                            onTap: () async {
                              await LegadoSourceStore.instance.setActiveSource(
                                null,
                              );
                              await PluginManager.instance.setActiveSource(
                                plugin.id,
                              );
                              if (sheetCtx.mounted) Navigator.pop(sheetCtx);
                            },
                          )
                      else
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 10),
                          child: Text(
                            '暂无已启用的 WASM 书源插件，可前往「插件管理」恢复默认官方插件或手动导入 ZIP。',
                            style: Theme.of(ctx).textTheme.bodySmall?.copyWith(
                              color: cs.onSurfaceVariant,
                            ),
                            textAlign: TextAlign.center,
                          ),
                        ),
                      const Padding(
                        padding: EdgeInsets.fromLTRB(4, 12, 4, 4),
                        child: Text(
                          'Legado / 订阅书源集合',
                          style: TextStyle(fontSize: 12, color: Colors.grey),
                        ),
                      ),
                      ListTile(
                        shape: RoundedRectangleBorder(
                          borderRadius: BorderRadius.circular(12),
                        ),
                        tileColor: activeLegado != null
                            ? cs.secondaryContainer.withValues(alpha: 0.35)
                            : null,
                        dense: true,
                        leading: const Icon(Icons.collections_bookmark_outlined),
                        title: Row(
                          children: [
                            const Expanded(
                              child: Text('书源集合'),
                            ),
                            if (allLegado.isNotEmpty)
                              Text(
                                '${allLegado.length} 个',
                                style: Theme.of(ctx).textTheme.bodySmall
                                    ?.copyWith(color: cs.onSurfaceVariant),
                              ),
                          ],
                        ),
                        subtitle: Text(
                          allLegado.isEmpty
                              ? '导入社区 Legado JSON / 订阅源后在这里统一切换'
                              : '带发现 $exploreLegadoCount 个'
                                  '${activeLegado != null ? ' · 当前：${activeLegado.bookSourceName}' : ''}'
                                  ' · 点开按分组 / 关键词筛选',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                        trailing: const Icon(Icons.chevron_right),
                        onTap: () {
                          Navigator.pop(sheetCtx);
                          Navigator.push(
                            context,
                            MaterialPageRoute<void>(
                              builder: (_) =>
                                  const LegadoSourceCollectionPage(),
                            ),
                          );
                        },
                      ),
                      if (allLegado.isNotEmpty)
                        Align(
                          alignment: Alignment.centerRight,
                          child: TextButton.icon(
                            onPressed: () {
                              Navigator.pop(sheetCtx);
                              Navigator.push(
                                context,
                                MaterialPageRoute<void>(
                                  builder: (_) => const LegadoSearchPage(),
                                ),
                              );
                            },
                            icon: const Icon(Icons.manage_search, size: 18),
                            label: const Text('Legado 全源聚合搜索'),
                          ),
                        ),
                    ],
                  ),
                ),
              ),
            ),
          );
        },
      );
    },
  );
}
