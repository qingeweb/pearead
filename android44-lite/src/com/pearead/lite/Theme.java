package com.pearead.lite;

/**
 * lite版只保留墨水屏主题，与主程序 _createEinkTheme() 完全一致：
 * 背景纯白 #FFFFFF，文字/边框纯黑 #000000，无灰阶、无彩色、无强调色。
 * 墨水屏反色拖影严重，因此不提供深色/护眼等任何其它外观。
 */
final class Theme {
    static final String[] NAMES = {"墨水屏"};

    static final int[] BG = {0xFFFFFFFF};      // 纯白背景
    static final int[] TEXT = {0xFF000000};    // 纯黑正文
    static final int[] HINT = {0xFF000000};    // 页眉页脚/次要文字同样纯黑
    static final int[] ACCENT = {0xFF000000};  // 无彩色强调
    static final int[] LINE = {0xFF000000};    // 按钮/列表框线纯黑

    /** 全刷过渡帧同样用纯白：墨水屏上任何灰阶过渡都会被看成闪烁。 */
    static final int REFRESH_FRAME = 0xFFFFFFFF;

    static boolean isDark(int index) { return false; }

    private Theme() { throw new AssertionError(); }
}
