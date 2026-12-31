// 让整个 App 的界面文字跟随系统字体：
//  - 字号：Android 标准 fontScale，Flutter 默认已跟随；这里额外保存一份便于核对。
//  - 字体样式：Flutter 默认不读系统字库，走 SystemFontPlugin 探测到的字体文件
//    用 FontLoader 加载，得到一个 fontFamily 供全局主题使用。
//
// 关键：按"路径 + 内容 hash"判断变化。国文这类 ROM 换字体时通常替换同名字体
// 文件的内容，只比路径永远不会刷新。探测不到字库时 fontFamily 保持 null，
// 主题回落到系统默认字体，绝不因为探测失败让界面变差。
import 'dart:async';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'font_name_reader.dart';
import 'platform_channel.dart';

/// 用户手动导入的字体文件。
class ImportedFont {
  const ImportedFont({
    required this.path,
    required this.name,
    required this.size,
    required this.modified,
  });

  final String path;
  final String name;
  final int size;
  final int modified;

  factory ImportedFont.fromMap(Map<dynamic, dynamic> map) => ImportedFont(
    path: map['path']?.toString() ?? '',
    name: map['name']?.toString() ?? '字体',
    size: map['size'] is num ? (map['size'] as num).toInt() : 0,
    modified: map['mtime'] is num ? (map['mtime'] as num).toInt() : 0,
  );

  Map<String, dynamic> toMap() => {
    'path': path,
    'name': name,
    'size': size,
    'mtime': modified,
  };

  ImportedFont withDisplayName(String displayName) => ImportedFont(
    path: path,
    name: displayName.isEmpty ? name : displayName,
    size: size,
    modified: modified,
  );
}

class SystemFontService {
  SystemFontService._();
  static final instance = SystemFontService._();

  static const _manualFontKey = 'app_font_manual_path';
  static const _fontScaleKey = 'app_font_scale_multiplier';

  final channel = const AppMethodChannel('pearead/system_font');
  final _pickerChannel = const AppMethodChannel('pearead/system_font_picker');

  /// 用户手动选择的字体路径；null 表示自动跟随 App 探测到的系统字体。
  final ValueNotifier<String?> manualFontPath = ValueNotifier<String?>(null);

  /// 已导入的字体文件，供设置页列出并快速切换。
  final ValueNotifier<List<ImportedFont>> importedFonts =
      ValueNotifier<List<ImportedFont>>(const []);

  /// 用户在系统字号之外额外叠加的 App 字号倍率。1.0 = 完全跟随系统。
  final ValueNotifier<double> fontScaleMultiplier = ValueNotifier<double>(1.0);

  /// 加载成功后可供 ThemeData 使用的字体族名；null 表示没有可应用的系统字体。
  final ValueNotifier<String?> fontFamily = ValueNotifier<String?>(null);

  /// 当前系统字体的真实家族名（从字体文件 name 表读取），供 EPUB WebView
  /// 按已安装系统字体名渲染，避免系统字体被 WebView 回退成默认黑体。
  final ValueNotifier<String?> activeFontFamily = ValueNotifier<String?>(null);

  /// 系统字号（fontScale）。默认 1.0，探测到后更新。
  final ValueNotifier<double> fontScale = ValueNotifier<double>(1.0);

  /// 最近一次探测的诊断文本，便于在这台设备上核对探测结果。
  String diagnostics = '';

  String? _loadedKey;
  int _familySeq = 0;
  bool _started = false;
  bool _refreshing = false;
  DateTime? _lastProbeAt;

  /// 只在 Android 上尝试；其余平台保持默认字体。
  Future<void> init() async {
    if (_started) return;
    _started = true;
    if (!kIsWeb && Platform.isAndroid) {
      try {
        final prefs = await SharedPreferences.getInstance();
        manualFontPath.value = prefs.getString(_manualFontKey);
        final savedScale = prefs.getDouble(_fontScaleKey);
        if (savedScale != null) {
          fontScaleMultiplier.value = savedScale.clamp(0.8, 1.6);
        }
        await reloadImportedFonts();
      } catch (_) {
        // 偏好读取失败不影响自动探测。
      }
      await refresh();
    }
  }

  /// 重新探测系统字号与字体。用户在系统里换字体后切回 App 会调用。
  Future<void> refresh({bool forceReload = false}) async {
    if (kIsWeb || !Platform.isAndroid) return;
    if (forceReload) _loadedKey = null;
    if (_refreshing) return;
    // 快速切回前台时不必重复扫描 100+ 系统字库；手动换字体会 forceReload 绕过。
    if (!forceReload &&
        _lastProbeAt != null &&
        DateTime.now().difference(_lastProbeAt!) < const Duration(seconds: 3)) {
      return;
    }
    _lastProbeAt = DateTime.now();
    _refreshing = true;
    try {
      Map<String, dynamic>? info;
      try {
        info = await channel.invokeMapMethod<String, dynamic>('read');
      } on MissingPluginException {
        return;
      } catch (_) {
        return;
      }
      if (info == null) return;

      final scale = info['fontScale'];
      if (scale is num && scale > 0) {
        fontScale.value = scale.toDouble();
      }

      diagnostics = info['diagnostics']?.toString() ?? '';
      // 完整诊断清单（含 101 个系统字体文件与逐个 size/mtime）每次启动都有
      // 200+ 行，按「1 条」计入日志缓冲却会挤掉同步与错误记录；这里只输出
      // 单行摘要，完整内容仍保留在 diagnostics 字段供需要时排查。
      debugPrint(_fontProbeSummary(diagnostics));

      // 手动选择的字体优先：国文等 ROM 不暴露当前字体，只能由用户指定一次。
      final manual = manualFontPath.value;
      if (manual != null && manual.isNotEmpty) {
        final file = File(manual);
        if (await file.exists()) {
          final stat = await file.stat();
          final key = 'manual|$manual|${stat.size}|${stat.modified.microsecondsSinceEpoch}';
          if (key == _loadedKey && fontFamily.value != null) return;
          if (await _loadFont(manual)) {
            // 漏写 _loadedKey 会让每次 resumed 都重新读取并装载整份手动字体
            // （数十 MB 的 TTF 解析会直接卡住 UI，日志里 family 序号不断递增）。
            _loadedKey = key;
            debugPrint('[system-font] 使用手动字体 $manual');
            return;
          }
          debugPrint('[system-font] 手动字体加载失败，回退自动探测');
        }
      }

      // 兼容旧字段名 systemFontPath，避免升级时丢字体。
      final primary = info['fontPath'] ?? info['systemFontPath'];
      final candidates = <String>[];
      if (primary is String && primary.isNotEmpty) {
        candidates.add(primary);
      }
      // 备选只取标记为"中文字库"的候选：宁可保持默认字体，也不要把一个
      // 英文字体（如 ComingSoon.ttf）当系统字体加载，那会让中文完全不跟随。
      final details = info['fontDetails'];
      final chinese = <String>[];
      if (details is List) {
        for (final item in details) {
          if (item is! Map) continue;
          if (item['cjk'] != true) continue;
          final p = item['path'];
          if (p is String && p.isNotEmpty && !chinese.contains(p)) {
            chinese.add(p);
          }
        }
      }
      if (chinese.isEmpty) {
        final extra = info['fontCandidates'];
        if (extra is List) {
          for (final item in extra) {
            if (item is String && item.isNotEmpty && !candidates.contains(item)) {
              candidates.add(item);
            }
          }
        }
      } else {
        for (final p in chinese) {
          if (!candidates.contains(p)) candidates.add(p);
        }
      }
      if (candidates.isEmpty) return;

      // 内容指纹：ROM 换字体常常是"同名文件换内容"，必须按 hash 重载。
      final hash = info['fontHash']?.toString();
      final key = '${primary ?? ''}|$hash';
      if (key == _loadedKey && fontFamily.value != null) return;

      // 某些 Skia 版本不支持 TTC 集合，逐个候选回退到能加载的字体。
      for (final path in candidates.take(8)) {
        if (await _loadFont(path)) {
          _loadedKey = key;
          return;
        }
      }
      activeFontFamily.value = null;
      debugPrint('[system-font] 全部候选加载失败，保持默认字体');
    } finally {
      _refreshing = false;
    }
  }

  Future<void> reloadImportedFonts() async {
    if (kIsWeb || !Platform.isAndroid) return;
    try {
      final raw = await _pickerChannel.invokeMethod<dynamic>('listFonts');
      if (raw is! List) return;
      final fonts = <ImportedFont>[];
      for (final item in raw.whereType<Map>()) {
        final font = ImportedFont.fromMap(item);
        if (font.path.isEmpty) continue;
        final displayName = await FontNameReader.read(font.path);
        fonts.add(font.withDisplayName(displayName ?? font.name));
      }
      importedFonts.value = List.unmodifiable(fonts);
    } on MissingPluginException {
      // 老版本原生包没有字体选择器时保持空列表。
    } catch (_) {
      // 导入列表读取失败不影响当前字体。
    }
  }

  /// 打开文件选择器并把字体复制进 App 私有目录、登记到已导入字体列表；
  /// 不修改全局手动字体（供阅读页/阅读偏好页与设置页共用同一套字体库）。
  Future<ImportedFont?> pickImportedFont() async {
    if (kIsWeb || !Platform.isAndroid) return null;
    final raw = await _pickerChannel.invokeMethod<dynamic>('pickFont');
    if (raw is! Map) return null;
    var font = ImportedFont.fromMap(raw);
    if (font.path.isEmpty) return null;
    final displayName = await FontNameReader.read(font.path);
    font = font.withDisplayName(displayName ?? font.name);
    await reloadImportedFonts();
    return font;
  }

  /// 打开文件选择器并立即应用所选字体；选择结果会持久保存。
  Future<ImportedFont?> pickAndApplyFont() async {
    final font = await pickImportedFont();
    if (font == null) return null;
    await setManualFontPath(font.path);
    return font;
  }

  Future<void> setManualFontPath(String? path) async {
    try {
      final prefs = await SharedPreferences.getInstance();
      if (path == null || path.isEmpty) {
        await prefs.remove(_manualFontKey);
      } else {
        await prefs.setString(_manualFontKey, path);
      }
    } catch (_) {
      // 保存失败仍即时生效，下次启动回落到自动探测。
    }
    manualFontPath.value = path?.isEmpty == true ? null : path;
    await refresh(forceReload: true);
  }

  Future<void> setFontScaleMultiplier(double value) async {
    final clamped = value.clamp(0.8, 1.6).toDouble();
    try {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setDouble(_fontScaleKey, clamped);
    } catch (_) {
      // 保存失败仍即时生效，下次启动回落到系统字号。
    }
    fontScaleMultiplier.value = clamped;
  }

  Future<void> deleteImportedFont(String path) async {
    if (kIsWeb || !Platform.isAndroid) return;
    try {
      await _pickerChannel.invokeMethod<bool>('deleteFont', {'path': path});
    } on MissingPluginException {
      return;
    } catch (_) {
      return;
    }
    if (manualFontPath.value == path) {
      await setManualFontPath(null);
    }
    await reloadImportedFonts();
  }

  Future<bool> _loadFont(String path) async {
    try {
      final bytes = await File(path).readAsBytes();
      if (bytes.lengthInBytes < 64 * 1024 ||
          bytes.lengthInBytes > 96 * 1024 * 1024) {
        return false;
      }
      final family = 'PearSystemFont${_familySeq++}';
      final loader = FontLoader(family)
        ..addFont(Future.value(ByteData.sublistView(bytes)));
      await loader.load();
      fontFamily.value = family;
      activeFontFamily.value = await FontNameReader.read(path);
      debugPrint('[system-font] 已加载系统字体 $path -> $family');
      return true;
    } catch (e) {
      debugPrint('[system-font] 加载失败 $path: $e');
      return false;
    }
  }
}

String _fontProbeSummary(String diagnostics) {
  final scale = RegExp(r'fontScale=([0-9.]+)')
      .firstMatch(diagnostics)
      ?.group(1);
  final count = RegExp(r'/system/fonts -> (\d+) 个字体文件')
      .firstMatch(diagnostics)
      ?.group(1);
  final buf = StringBuffer('[system-font] 探测完成');
  if (scale != null) buf.write(' fontScale=$scale');
  if (count != null) buf.write(' 系统字体=$count个');
  return buf.toString();
}
