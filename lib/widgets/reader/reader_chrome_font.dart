// 阅读页 chrome 文字（页眉页脚、状态栏、设置面板等）的字体统一解析。
//
// 用户在「字体设置」里选定的字体是全局默认，优先级最高。凡是 chrome 组件
// 自己 new 一个 DefaultTextStyle（而不是 merge），都会把祖先传下来的字族
// 丢掉，导致正文明明换了字体、页眉页脚却还是引擎默认黑体。这里把全局字体
// 显式写回，未选定时再继承祖先 DefaultTextStyle，兼顾主题字体包。

import 'package:flutter/widgets.dart';

import '../../services/system_font_service.dart';

/// 返回带全局字族的样式。[style] 里已有的字族会被全局字体覆盖，
/// 其余颜色 / 字号 / 行高等几何属性保持原样。
TextStyle readerChromeFontStyle(BuildContext context, TextStyle style) {
  final global = SystemFontService.instance.fontFamily.value;
  if (global != null && global.isNotEmpty) {
    return style.copyWith(fontFamily: global);
  }
  final inherited = DefaultTextStyle.of(context).style;
  return style.copyWith(
    fontFamily: inherited.fontFamily,
    fontFamilyFallback: inherited.fontFamilyFallback,
  );
}

/// 只需要字族 / 回退字族时的小工具，语义与 [readerChromeFontStyle] 一致。
({String? fontFamily, List<String>? fontFamilyFallback})
readerChromeFontFamily(BuildContext context) {
  final global = SystemFontService.instance.fontFamily.value;
  if (global != null && global.isNotEmpty) {
    return (fontFamily: global, fontFamilyFallback: null);
  }
  final inherited = DefaultTextStyle.of(context).style;
  return (
    fontFamily: inherited.fontFamily,
    fontFamilyFallback: inherited.fontFamilyFallback,
  );
}
