// 字体设置页：部分 ROM 不向第三方 App 暴露当前字体，这里允许用户
// 从系统内置中文字体或自己导入的字体文件里选一次，全局立即生效并持久化。
// 字体与字号都收成单条入口，具体选项放弹层列表，不再把整页铺满。

import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../services/system_font_service.dart';
import '../widgets/settings/settings_adaptive.dart';
import '../widgets/settings/settings_archive_page.dart';
import '../widgets/settings/settings_widgets.dart';
import '../widgets/wenku/wenku_ui.dart';

class FontSettingsPage extends StatefulWidget {
  const FontSettingsPage({super.key});

  @override
  State<FontSettingsPage> createState() => _FontSettingsPageState();
}

class _FontSettingsPageState extends State<FontSettingsPage> {
  bool _busy = false;

  static const _systemSans = '/system/fonts/NotoSansCJK-Regular.ttc';
  static const _systemSerif = '/system/fonts/NotoSerifCJK-Regular.ttc';
  static const _scales = [0.9, 1.0, 1.1, 1.2, 1.3, 1.4, 1.5];

  @override
  void initState() {
    super.initState();
    unawaited(SystemFontService.instance.reloadImportedFonts());
  }

  Future<void> _select(String? path) async {
    setState(() => _busy = true);
    await SystemFontService.instance.setManualFontPath(path);
    if (mounted) setState(() => _busy = false);
  }

  Future<void> _setScale(double scale) async {
    setState(() => _busy = true);
    await SystemFontService.instance.setFontScaleMultiplier(scale);
    if (mounted) setState(() => _busy = false);
  }

  Future<void> _importFont() async {
    setState(() => _busy = true);
    try {
      final font = await SystemFontService.instance.pickAndApplyFont();
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            font == null ? '已取消导入' : '已导入并应用 ${font.name}',
          ),
        ),
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('导入失败：$error')),
      );
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _delete(ImportedFont font) async {
    await SystemFontService.instance.deleteImportedFont(font.path);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text('已删除 ${font.name}')),
    );
  }

  String _fontLabel(String? selected, List<ImportedFont> imported) {
    if (selected == null || selected.isEmpty) return '自动';
    if (selected == _systemSans) return '系统黑体';
    if (selected == _systemSerif) return '系统宋体';
    for (final font in imported) {
      if (font.path == selected) return font.name;
    }
    return '已选字体';
  }

  Future<void> _showScalePicker(double current) => showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    constraints: BoxConstraints(
      maxHeight: MediaQuery.of(context).size.height * 0.62,
    ),
    builder: (sheetContext) => SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 16, 20, 8),
            child: Row(
              children: [
                Expanded(
                  child: Text(
                    '字号',
                    style: Theme.of(sheetContext).textTheme.titleMedium,
                  ),
                ),
                Text(
                  '${(current * 100).round()}%',
                  style: Theme.of(sheetContext).textTheme.bodySmall,
                ),
              ],
            ),
          ),
          Flexible(
            child: ListView(
              shrinkWrap: true,
              children: [
                for (final scale in _scales)
                  ListTile(
                    key: ValueKey('font-scale-$scale'),
                    title: Text(
                      scale == 1.0
                          ? '100%（跟随系统）'
                          : '${(scale * 100).round()}%',
                    ),
                    subtitle: const Text('在系统字号基础上叠加'),
                    trailing: (current - scale).abs() < 0.001
                        ? Icon(
                            Icons.check,
                            color: Theme.of(sheetContext).colorScheme.primary,
                          )
                        : null,
                    onTap: () async {
                      Navigator.pop(sheetContext);
                      await _setScale(scale);
                    },
                  ),
              ],
            ),
          ),
        ],
      ),
    ),
  );

  Future<void> _showFontPicker(
    String? selected,
    List<ImportedFont> imported,
  ) {
    final options = <({String? path, String title, String subtitle})>[
      (
        path: null,
        title: '自动探测系统字体',
        subtitle: '标准 Android 设备可用',
      ),
      (
        path: _systemSans,
        title: '系统黑体',
        subtitle: 'Noto Sans CJK',
      ),
      (
        path: _systemSerif,
        title: '系统宋体',
        subtitle: 'Noto Serif CJK · 笔画带衬线',
      ),
    ];
    return showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      constraints: BoxConstraints(
        maxHeight: MediaQuery.of(context).size.height * 0.72,
      ),
      builder: (sheetContext) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 16, 20, 8),
              child: Text(
                '字体',
                style: Theme.of(sheetContext).textTheme.titleMedium,
              ),
            ),
            Flexible(
              child: ListView(
                shrinkWrap: true,
                children: [
                  for (final option in options)
                    ListTile(
                      key: ValueKey('font-option-${option.title}'),
                      title: Text(option.title),
                      subtitle: Text(option.subtitle),
                      trailing: selected == option.path
                          ? Icon(
                              Icons.check,
                              color:
                                  Theme.of(sheetContext).colorScheme.primary,
                            )
                          : null,
                      onTap: () async {
                        Navigator.pop(sheetContext);
                        await _select(option.path);
                      },
                    ),
                  if (imported.isNotEmpty)
                    const Divider(height: 1),
                  for (final font in imported)
                    ListTile(
                      key: ValueKey('font-imported-${font.path}'),
                      title: Text(font.name),
                      subtitle: Text(
                        '${(font.size / 1024 / 1024).toStringAsFixed(1)} MB',
                      ),
                      trailing: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          if (selected == font.path)
                            Padding(
                              padding: const EdgeInsets.only(right: 8),
                              child: Icon(
                                Icons.check,
                                color:
                                    Theme.of(sheetContext).colorScheme.primary,
                              ),
                            ),
                          IconButton(
                            tooltip: '删除字体',
                            icon: const Icon(Icons.delete_outline, size: 19),
                            onPressed: _busy ? null : () => _delete(font),
                          ),
                        ],
                      ),
                      onTap: () async {
                        Navigator.pop(sheetContext);
                        await _select(font.path);
                      },
                    ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([
        SystemFontService.instance.manualFontPath,
        SystemFontService.instance.importedFonts,
        SystemFontService.instance.fontScaleMultiplier,
      ]),
      builder: (context, _) {
        final selected = SystemFontService.instance.manualFontPath.value;
        final imported = SystemFontService.instance.importedFonts.value;
        final currentScale =
            SystemFontService.instance.fontScaleMultiplier.value;
        return SettingsArchivePage(
          title: '字体',
          code: 'SYSTEM / FONT',
          child: ListView(
            padding: featurePadding(
              context,
            ).copyWith(bottom: MediaQuery.paddingOf(context).bottom + 24),
            children: [
              SettingsCard(
                children: [
                  SettingsRow(
                    icon: Icons.text_fields,
                    title: '字体样式',
                    subtitle: '系统字体与已导入字体',
                    value: _fontLabel(selected, imported),
                    onTap: _busy
                        ? null
                        : () => _showFontPicker(selected, imported),
                  ),
                  SettingsRow(
                    icon: Icons.format_size,
                    title: '字号',
                    subtitle: '在系统字号基础上叠加',
                    value: '${(currentScale * 100).round()}%',
                    onTap: _busy ? null : () => _showScalePicker(currentScale),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              SettingsCard(
                children: [
                  SettingsRow(
                    icon: Icons.file_open_outlined,
                    title: '导入字体文件',
                    subtitle: '支持 TTF / OTF / TTC，导入后自动应用',
                    onTap: _busy ? null : _importFont,
                  ),
                ],
              ),
            ],
          ),
        );
      },
    );
  }
}
