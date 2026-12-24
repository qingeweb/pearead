// 书架分类文件夹卡片：与书籍封面同尺寸、同网格位置的入口。
//
// 这不是顶部 ShelfGroupStrip 的筛选标签，而是官方书架里「已看完」这种
// 和书封面并排的文件夹卡片。布局直接复用 BookGridScope 的几何，尺寸与
// ShelfBookGridTile 对齐；点击由调用方设置当前分类，进入后只显示该类书籍。

import 'package:flutter_lucide/flutter_lucide.dart';
import 'package:material_ui/material_ui.dart';

import '../../services/app_style_tokens.dart';
import '../home/home_design.dart';
import '../wenku/book_collection_layout.dart';
import '../wenku/src/app_text.dart';
import '../wenku/wenku_glass.dart';

/// 一格分类文件夹：封面位画文件夹，标题位写分类名，页脚写本数。
class ShelfGroupFolderTile extends StatelessWidget {
  const ShelfGroupFolderTile({
    super.key,
    required this.name,
    required this.count,
    required this.onTap,
  });

  final String name;
  final int count;
  final VoidCallback onTap;

  Widget _cover(
    BuildContext context, {
    required double width,
    required double height,
  }) {
    final style = AppStyleTokens.of(context);
    final palette = HomePalette.of(context);
    final accent = palette.eink ? palette.ink : HomePalette.accentOf(context);
    return Center(
      child: SizedBox(
        width: width,
        height: height,
        child: DecoratedBox(
          decoration: BoxDecoration(
            color: palette.eink
                ? palette.canvas
                : accent.withValues(alpha: 0.08),
            borderRadius: BorderRadius.circular(style.coverRadius),
            border: Border.all(
              color: palette.eink
                  ? palette.line
                  : accent.withValues(alpha: 0.28),
            ),
          ),
          child: Column(
            mainAxisAlignment: MainAxisAlignment.center,
            crossAxisAlignment: CrossAxisAlignment.center,
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                LucideIcons.folder,
                size: 34,
                color: palette.eink ? palette.ink : accent,
              ),
              const SizedBox(height: 8),
              AppText(
                '$count 本',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  fontSize: 12,
                  height: 1.4,
                  color: palette.eink ? palette.ink : palette.muted,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _tile(
    BuildContext context, {
    required double coverWidth,
    required double coverHeight,
    BookGridGeometry? geometry,
  }) {
    final palette = HomePalette.of(context);
    return Semantics(
      button: true,
      label: '分类 $name，$count 本',
      child: SizedBox(
        height: geometry?.rowHeight,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            JellyTapSurface(
              onTap: onTap,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                mainAxisSize: MainAxisSize.min,
                children: [
                  _cover(context, width: coverWidth, height: coverHeight),
                  const SizedBox(height: 10),
                  SizedBox(
                    height: geometry?.viewport.titleHeight,
                    child: AppText(
                      name,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 14,
                        fontWeight: FontWeight.w600,
                        height: 1.4,
                        color: palette.ink,
                      ),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 4),
            SizedBox(
              height: geometry?.viewport.footerHeight,
              child: Align(
                alignment: Alignment.centerLeft,
                child: AppText(
                  '分类 · $count 本',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    fontSize: 12,
                    height: 1.4,
                    color: palette.muted,
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final geometry = BookGridScope.of(context);
    if (geometry?.fixed == true) {
      return _tile(
        context,
        coverWidth: geometry!.coverWidth,
        coverHeight: geometry.coverHeight,
        geometry: geometry,
      );
    }
    return LayoutBuilder(
      builder: (context, constraints) => _tile(
        context,
        coverWidth: constraints.maxWidth,
        coverHeight:
            constraints.maxWidth / BookCollectionLayout.gridCoverAspectRatio,
      ),
    );
  }
}

/// 列表/立体书架模式下的分类文件夹行：和 ShelfNovelRow 同级、同高，
/// 左侧封面位画文件夹，点进去同样是进入该分类。
class ShelfGroupFolderRow extends StatelessWidget {
  const ShelfGroupFolderRow({
    super.key,
    required this.name,
    required this.count,
    required this.onTap,
  });

  final String name;
  final int count;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final style = AppStyleTokens.of(context);
    final palette = HomePalette.of(context);
    final scheme = Theme.of(context).colorScheme;
    final accent = palette.eink ? palette.ink : HomePalette.accentOf(context);
    return Semantics(
      button: true,
      label: '分类 $name，$count 本',
      child: JellyTapSurface(
        onTap: onTap,
        child: Container(
          padding: EdgeInsets.symmetric(
            vertical: style.isClassic ? style.entryGap : 13,
          ),
          decoration: BoxDecoration(
            border: Border(
              bottom: BorderSide(color: Theme.of(context).dividerColor),
            ),
          ),
          child: Row(
            children: [
              SizedBox(
                width: 56,
                height: 76,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: palette.eink
                        ? palette.canvas
                        : accent.withValues(alpha: 0.08),
                    borderRadius: BorderRadius.circular(style.coverRadius),
                    border: Border.all(
                      color: palette.eink
                          ? palette.line
                          : accent.withValues(alpha: 0.28),
                    ),
                  ),
                  child: Icon(
                    LucideIcons.folder,
                    size: 28,
                    color: palette.eink ? palette.ink : accent,
                  ),
                ),
              ),
              SizedBox(width: style.isClassic ? style.panelPadding : 15),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    AppText(
                      name,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontWeight: FontWeight.w600,
                        fontSize: 15,
                        height: 1.4,
                        color: palette.ink,
                      ),
                    ),
                    const SizedBox(height: 7),
                    AppText(
                      '$count 本 · 分类',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 12,
                        height: 1.4,
                        color: scheme.onSurfaceVariant,
                      ),
                    ),
                  ],
                ),
              ),
              Icon(
                LucideIcons.chevron_right,
                size: 15,
                color: scheme.onSurfaceVariant,
              ),
            ],
          ),
        ),
      ),
    );
  }
}
