import 'package:flutter/widgets.dart';

import '../../services/reader_preferences.dart';
import '../wenku/src/performance_preferences.dart';

/// 水墨消散 / 柔边扫过 / 云雾消散这三种 shader 翻页特效，只要用户明确选中，
/// 就在所有主题、所有设备下一律放行——无视墨水屏与否、软件 GPU 自动降效、
/// App 级"过渡动效"开关、系统"减少动画/无障碍"，以及"无动画翻页"。
///
/// 它们是短促的灰度过渡，开销很小；用户的核心诉求是"选了就必须能用"。
/// 保留该函数供阅读页判断 suppressRipple 等场景，语义同步放宽为"无条件允许"。
bool readerShaderTurnsAllowedOnEink(ReaderPageTurnStyle style) =>
    style.usesPageShader;

/// Resolve display policy without rewriting the user's saved animation.
///
/// 规则顺序（方案 1）：
///  1. 用户选中的是 shader 三特效（水墨消散 / 柔边扫过 / 云雾消散）→ 无条件
///     放行，不受任何主题、软件 GPU 降效、App / 系统降动效开关影响。
///  2. 其余普通翻页（仿真 / 覆盖 / 平移 / 无动画）仍按原有开关收敛：
///     墨水屏、无动画翻页、系统减少动画 / 无障碍、App 过渡动效关闭时 → none。
ReaderPageTurnStyle effectiveReaderTurnStyle(
  BuildContext context, {
  required ReaderPageTurnStyle style,
  bool eink = false,
  bool instantSwipe = false,
}) {
  // 最高优先级：三个 shader 特效在所有主题下都放行。
  if (style.usesPageShader) return style;
  final appMotionOff =
      PerformanceScope.reduceMotionOf(context) ||
      !PerformanceScope.of(context).motion;
  if (eink ||
      instantSwipe ||
      MediaQuery.disableAnimationsOf(context) ||
      MediaQuery.accessibleNavigationOf(context) ||
      appMotionOff) {
    return ReaderPageTurnStyle.none;
  }
  return style;
}
