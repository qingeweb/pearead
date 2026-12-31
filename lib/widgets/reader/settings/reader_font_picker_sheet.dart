import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';

import '../../../services/reader_device.dart';
import '../../../services/reader_preferences.dart';
import '../../../services/system_font_service.dart';
import '../reader_theme.dart';
import 'reader_settings_widgets.dart';

/// 字体选择结果。内置宋体不是导入文件，因此由 [builtinSerif] 明确区分，
/// 避免用空路径或显示名称猜测字体来源。
typedef ReaderFontSelection = ({String path, String name, bool builtinSerif});

/// 阅读页字体选择器：与设置页的字体列表共用同一套已导入字体库，
/// 列表展示完整字体名称，导入/选择结果与系统字体设置双向同步。
Future<ReaderFontSelection?> showReaderFontPicker({
  required BuildContext context,
  required ReaderThemePreset preset,
  required String currentPath,
  required String currentName,
  required Future<ReaderFont?> Function() onPickFont,
  required bool currentBuiltinSerif,
}) {
  return showModalBottomSheet<ReaderFontSelection>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    backgroundColor: Colors.transparent,
    clipBehavior: Clip.antiAlias,
    shape: const RoundedRectangleBorder(
      borderRadius: BorderRadius.vertical(top: Radius.circular(24)),
    ),
    builder: (context) => _ReaderFontPickerSheet(
      preset: preset,
      currentPath: currentPath,
      currentName: currentName,
      onPickFont: onPickFont,
      currentBuiltinSerif: currentBuiltinSerif,
    ),
  );
}

class _ReaderFontPickerSheet extends StatefulWidget {
  const _ReaderFontPickerSheet({
    required this.preset,
    required this.currentPath,
    required this.currentName,
    required this.onPickFont,
    required this.currentBuiltinSerif,
  });

  final ReaderThemePreset preset;
  final String currentPath;
  final String currentName;
  final Future<ReaderFont?> Function() onPickFont;
  final bool currentBuiltinSerif;

  @override
  State<_ReaderFontPickerSheet> createState() => _ReaderFontPickerSheetState();
}

class _ReaderFontPickerSheetState extends State<_ReaderFontPickerSheet> {
  bool _importing = false;
  bool _busy = false;
  String? _error;

  Future<void> _import() async {
    setState(() {
      _importing = true;
      _error = null;
    });
    try {
      // 与设置页「导入字体文件」走同一入口：导入后立即应用为全局字体。
      final font = await SystemFontService.instance.pickAndApplyFont();
      if (!mounted || font == null) return;
      Navigator.pop(context, (
        path: font.path,
        name: font.name,
        builtinSerif: false,
      ));
    } catch (error) {
      if (!mounted) return;
      setState(
        () => _error = error is PlatformException
            ? error.message ?? '字体导入失败，请重新选择'
            : '无法载入字体，请选择有效的 TTF、OTF 或 TTC 文件',
      );
    } finally {
      if (mounted) setState(() => _importing = false);
    }
  }

  Future<void> _selectSystem() async {
    await SystemFontService.instance.setManualFontPath(null);
    if (!mounted) return;
    Navigator.pop(context, (path: '', name: '', builtinSerif: false));
  }

  Future<void> _selectImported(ImportedFont font) async {
    setState(() => _busy = true);
    await SystemFontService.instance.setManualFontPath(font.path);
    if (!mounted) return;
    Navigator.pop(context, (
      path: font.path,
      name: font.name,
      builtinSerif: false,
    ));
  }

  Future<void> _delete(ImportedFont font) async {
    await SystemFontService.instance.deleteImportedFont(font.path);
    if (mounted) setState(() {});
  }

  Widget _row({
    required String title,
    String? subtitle,
    required bool selected,
    required VoidCallback? onTap,
    Widget? trailing,
  }) {
    final palette = widget.preset.paletteOf(context);
    return InkWell(
      onTap: onTap,
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 13),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    style: TextStyle(color: palette.textColor, fontSize: 15),
                  ),
                  if (subtitle case final String text when text.isNotEmpty)
                    Padding(
                      padding: const EdgeInsets.only(top: 3),
                      child: Text(
                        text,
                        style: TextStyle(
                          color: palette.mutedTextColor,
                          fontSize: 12,
                        ),
                      ),
                    ),
                ],
              ),
            ),
            if (selected)
              Padding(
                padding: const EdgeInsets.only(right: 8),
                child: Icon(
                  Icons.check,
                  size: 20,
                  color: palette.accentColor,
                ),
              ),
            ?trailing,
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final palette = widget.preset.paletteOf(context);
    final hasCustom = widget.currentPath.isNotEmpty;
    final builtinSelected = widget.currentBuiltinSerif && !hasCustom;
    return ReaderSettingsSheetFrame(
      preset: widget.preset,
      title: '字体',
      closeTooltip: '关闭字体设置',
      scrollKey: const ValueKey('reader-font-scroll'),
      maxHeightFactor: 0.72,
      groupChildren: false,
      body: ValueListenableBuilder<List<ImportedFont>>(
        valueListenable: SystemFontService.instance.importedFonts,
        builder: (context, imported, _) {
          final divider = Divider(
            height: 1,
            thickness: 0.6,
            color: palette.mutedTextColor.withValues(alpha: 0.2),
          );
          return ListView(
            padding: const EdgeInsets.only(bottom: 12),
            children: [
              _row(
                title: '系统字体',
                subtitle: '跟随系统字体设置',
                selected: !hasCustom && !builtinSelected,
                onTap: _busy ? null : _selectSystem,
              ),
              _row(
                title: '宋体',
                subtitle: '内置衬线字体',
                selected: builtinSelected,
                onTap: _busy
                    ? null
                    : () => Navigator.pop(context, (
                        path: '',
                        name: '宋体',
                        builtinSerif: true,
                      )),
              ),
              divider,
              _row(
                title: '导入字体文件',
                subtitle: '支持 TTF / OTF / TTC，导入后与设置页同步',
                selected: false,
                onTap: _importing || _busy ? null : _import,
                trailing: _importing
                    ? const SizedBox(
                        width: 18,
                        height: 18,
                        child: CircularProgressIndicator(strokeWidth: 2),
                      )
                    : null,
              ),
              if (imported.isNotEmpty) ...[
                divider,
                for (final font in imported)
                  _row(
                    title: font.name,
                    subtitle:
                        '${(font.size / 1024 / 1024).toStringAsFixed(1)} MB',
                    selected: widget.currentPath == font.path,
                    onTap: _busy ? null : () => _selectImported(font),
                    trailing: IconButton(
                      tooltip: '删除字体',
                      icon: const Icon(Icons.delete_outline, size: 19),
                      onPressed: _busy ? null : () => _delete(font),
                    ),
                  ),
              ],
              if (_error != null)
                Padding(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 0),
                  child: Text(
                    _error!,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                      fontSize: 12,
                    ),
                  ),
                ),
            ],
          );
        },
      ),
    );
  }
}
