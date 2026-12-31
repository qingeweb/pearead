package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * lite版偏好设置。字段与主程序 ReaderPreferences 一一对应地做了 4.4 降级：
 * 只保留纯 Canvas 渲染能实现的排版/交互项，全部用 SharedPreferences 落盘。
 */
final class Prefs {
    private static final String NAME = "pearead_lite";
    private static final String K_TEXT_SIZE = "text_size";
    private static final String K_LINE_SPACING = "line_spacing";
    private static final String K_PARA_SPACING = "para_spacing";
    private static final String K_FONT_PATH = "font_path";
    private static final String K_FONT_NAME = "font_name";
    private static final String K_FONT_SCALE = "font_scale_percent"; // 全局字体百分比 80~160，默认 100
    private static final String K_THEME = "theme";
    private static final String K_PAGE_TURN = "page_turn";
    private static final String K_TAP_ZONES = "tap_zones";
    private static final String K_MARGIN_H = "margin_h";
    private static final String K_MARGIN_V = "margin_v";
    private static final String K_MARGIN_TOP = "margin_top";
    private static final String K_MARGIN_BOTTOM = "margin_bottom";
    private static final String K_INDENT = "first_line_indent";
    private static final String K_JUSTIFY = "justify_text";
    private static final String K_BOLD = "bold_text";
    private static final String K_HEADER = "show_header";
    private static final String K_FOOTER = "show_footer";
    private static final String K_READER_STATUS = "reader_status_bar"; // 底部状态栏（时间/电量/全书百分比）
    private static final String K_VOLUME = "volume_key_turn";
    private static final String K_KEEP_ON = "keep_screen_on";
    private static final String K_CONTINUOUS = "continuous_reading";
    private static final String K_EINK_FOLLOW = "eink_follow_system";
    private static final String K_EINK_INTERVAL = "eink_refresh_interval";
    private static final String K_AUTO_SECONDS = "auto_read_seconds";
    private static final String K_FALLBACK_SOURCE = "fallback_source";
    private static final String K_DEFAULT_PAGE = "default_page";
    private static final String K_SHELF_LAYOUT = "shelf_layout";
    private static final String K_NOVEL_GENDER = "novel_gender"; // 小说频道男生/女生偏好
    private static final String K_PROGRESS_PREFIX = "progress_";
    private static final String K_TEXTOFFSET_PREFIX = "textoffset_";

    /** 点击动作编号，与主程序 ReaderTapZoneAction 的常用项对应。 */
    static final int ZONE_NONE = 0, ZONE_MENU = 1, ZONE_PREV = 2, ZONE_NEXT = 3;
    static final int ZONE_PREV_CH = 4, ZONE_NEXT_CH = 5, ZONE_TOC = 6;

    /** 与主程序 defaultReaderTapZones 一致：3x3 行优先。 */
    static final int[] DEFAULT_ZONES = {
        ZONE_PREV, ZONE_PREV, ZONE_NEXT,
        ZONE_PREV, ZONE_MENU, ZONE_NEXT,
        ZONE_PREV, ZONE_NEXT, ZONE_NEXT
    };
    static final String[] ZONE_LABELS = {
        "无", "菜单", "上一页", "下一页", "上一章", "下一章", "目录"
    };
    static final String[] THEME_LABELS = Theme.NAMES;
    static final String[] TURN_LABELS = {"无动画", "平移", "覆盖", "水墨消散"};

    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 正文字号，单位 sp（与主程序 ReaderPreferences.fontSize 一致：默认 18，范围 5~50）。 */
    int textSize() { return sp.getInt(K_TEXT_SIZE, 18); }
    void setTextSize(int v) { sp.edit().putInt(K_TEXT_SIZE, clamp(v, 5, 50)).commit(); }

    float lineSpacing() { return sp.getFloat(K_LINE_SPACING, 1.55f); }
    void setLineSpacing(float v) { sp.edit().putFloat(K_LINE_SPACING, v < 1.0f ? 1.0f : (v > 3.0f ? 3.0f : v)).commit(); }

    float paragraphSpacing() { return sp.getFloat(K_PARA_SPACING, 0.55f); }
    void setParagraphSpacing(float v) { sp.edit().putFloat(K_PARA_SPACING, v < 0 ? 0 : (v > 3 ? 3 : v)).commit(); }

    String fontPath() { return sp.getString(K_FONT_PATH, ""); }
    void setFontPath(String v) { sp.edit().putString(K_FONT_PATH, v == null ? "" : v).commit(); }

    String fontName() { return sp.getString(K_FONT_NAME, "系统默认"); }
    void setFontName(String v) { sp.edit().putString(K_FONT_NAME, v == null ? "系统默认" : v).commit(); }

    /** 软件全局字体百分比（80~160，默认100）。参考主程序 SystemFontService fontScaleMultiplier。 */
    int fontScalePercent() {
        int v = sp.getInt(K_FONT_SCALE, 100);
        return v < 80 ? 80 : (v > 160 ? 160 : v);
    }
    void setFontScalePercent(int v) { sp.edit().putInt(K_FONT_SCALE, clamp(v, 80, 160)).commit(); }

    int themeIndex() {
        int v = sp.getInt(K_THEME, 0);
        return v < 0 ? 0 : (v >= Theme.NAMES.length ? 0 : v);
    }
    void setThemeIndex(int v) { sp.edit().putInt(K_THEME, clamp(v, 0, Theme.NAMES.length - 1)).commit(); }

    int pageTurn() { return sp.getInt(K_PAGE_TURN, 0); }
    void setPageTurn(int v) { sp.edit().putInt(K_PAGE_TURN, clamp(v, 0, TURN_LABELS.length - 1)).commit(); }

    int[] tapZones() {
        String raw = sp.getString(K_TAP_ZONES, "");
        if (raw == null || raw.length() == 0) return Arrays.copyOf(DEFAULT_ZONES, 9);
        String[] parts = raw.split(",");
        if (parts.length != 9) return Arrays.copyOf(DEFAULT_ZONES, 9);
        int[] out = new int[9];
        try {
            for (int i = 0; i < 9; i++) out[i] = Integer.parseInt(parts[i].trim());
        } catch (NumberFormatException e) {
            return Arrays.copyOf(DEFAULT_ZONES, 9);
        }
        boolean hasMenu = false;
        for (int v : out) if (v == ZONE_MENU) hasMenu = true;
        if (!hasMenu) out[4] = ZONE_MENU; // 保留至少一个菜单区，与主程序安全不变量一致
        return out;
    }

    void setTapZones(int[] zones) {
        if (zones == null || zones.length != 9) return;
        boolean hasMenu = false;
        for (int v : zones) if (v == ZONE_MENU) hasMenu = true;
        if (!hasMenu) zones[4] = ZONE_MENU;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            if (i > 0) b.append(',');
            b.append(zones[i]);
        }
        sp.edit().putString(K_TAP_ZONES, b.toString()).commit();
    }

    int marginH() { return sp.getInt(K_MARGIN_H, 20); }
    void setMarginH(int v) { sp.edit().putInt(K_MARGIN_H, clamp(v, 0, 80)).commit(); }

    int marginV() { return sp.getInt(K_MARGIN_V, 16); }
    void setMarginV(int v) { sp.edit().putInt(K_MARGIN_V, clamp(v, 0, 80)).commit(); }

    /** 上边距（正文相对顶栏底部的额外留白，dp），默认 0 让正文贴近顶栏。 */
    int marginTop() { return sp.getInt(K_MARGIN_TOP, 0); }
    void setMarginTop(int v) { sp.edit().putInt(K_MARGIN_TOP, clamp(v, 0, 80)).commit(); }

    /** 下边距（正文相对页脚/屏幕底部的留白，dp），默认 16 避免贴底。 */
    int marginBottom() { return sp.getInt(K_MARGIN_BOTTOM, 16); }
    void setMarginBottom(int v) { sp.edit().putInt(K_MARGIN_BOTTOM, clamp(v, 0, 80)).commit(); }

    boolean firstLineIndent() { return sp.getBoolean(K_INDENT, true); }
    void setFirstLineIndent(boolean v) { sp.edit().putBoolean(K_INDENT, v).commit(); }

    boolean justifyText() { return sp.getBoolean(K_JUSTIFY, true); }
    void setJustifyText(boolean v) { sp.edit().putBoolean(K_JUSTIFY, v).commit(); }

    /** 正文字体加粗（默认关闭；墨水屏纯黑白，加粗仅加强笔画）。 */
    boolean boldText() { return sp.getBoolean(K_BOLD, false); }
    void setBoldText(boolean v) { sp.edit().putBoolean(K_BOLD, v).commit(); }

    boolean showHeader() { return sp.getBoolean(K_HEADER, true); }
    void setShowHeader(boolean v) { sp.edit().putBoolean(K_HEADER, v).commit(); }

    boolean showFooter() { return sp.getBoolean(K_FOOTER, true); }
    void setShowFooter(boolean v) { sp.edit().putBoolean(K_FOOTER, v).commit(); }

    /** 阅读页底部状态栏：时间、电量/点亮图标、章节与全书百分比；默认开启。 */
    boolean showReaderStatus() { return sp.getBoolean(K_READER_STATUS, true); }
    void setShowReaderStatus(boolean v) { sp.edit().putBoolean(K_READER_STATUS, v).commit(); }

    boolean volumeKeyTurn() { return sp.getBoolean(K_VOLUME, true); }
    void setVolumeKeyTurn(boolean v) { sp.edit().putBoolean(K_VOLUME, v).commit(); }

    boolean keepScreenOn() { return sp.getBoolean(K_KEEP_ON, false); }
    void setKeepScreenOn(boolean v) { sp.edit().putBoolean(K_KEEP_ON, v).commit(); }

    boolean continuousReading() { return sp.getBoolean(K_CONTINUOUS, true); }
    void setContinuousReading(boolean v) { sp.edit().putBoolean(K_CONTINUOUS, v).commit(); }

    /** 番茄试读章节是否用已导入的开源阅读书源补全全文。 */
    boolean fallbackSource() { return sp.getBoolean(K_FALLBACK_SOURCE, true); }
    void setFallbackSource(boolean v) { sp.edit().putBoolean(K_FALLBACK_SOURCE, v).commit(); }

    /** 打开软件默认页：0=首页(书城)，1=书架。 */
    int defaultPage() { return sp.getInt(K_DEFAULT_PAGE, 0) == 1 ? 1 : 0; }
    void setDefaultPage(int v) { sp.edit().putInt(K_DEFAULT_PAGE, v == 1 ? 1 : 0).commit(); }

    /** 书架布局：2/3/4/5=宫格列数，10=列表。默认 3 列（与主程序一致）。 */
    int shelfLayout() {
        int v = sp.getInt(K_SHELF_LAYOUT, 3);
        return (v == 2 || v == 4 || v == 5 || v == 10) ? v : 3;
    }
    void setShelfLayout(int v) {
        int x = (v == 2 || v == 3 || v == 4 || v == 5 || v == 10) ? v : 3;
        sp.edit().putInt(K_SHELF_LAYOUT, x).commit();
    }

    /** 小说频道男生/女生偏好：male / female，默认 male（与主程序官方 discovery 口径一致）。 */
    String novelGender() { return "female".equals(sp.getString(K_NOVEL_GENDER, "male")) ? "female" : "male"; }
    void setNovelGender(String v) { sp.edit().putString(K_NOVEL_GENDER, "female".equals(v) ? "female" : "male").apply(); }

    boolean einkFollowSystem() { return sp.getBoolean(K_EINK_FOLLOW, true); }
    void setEinkFollowSystem(boolean v) { sp.edit().putBoolean(K_EINK_FOLLOW, v).commit(); }

    int einkRefreshInterval() { return sp.getInt(K_EINK_INTERVAL, 10); }
    void setEinkRefreshInterval(int v) { sp.edit().putInt(K_EINK_INTERVAL, clamp(v, 0, 100)).commit(); }

    int autoReadSeconds() { return sp.getInt(K_AUTO_SECONDS, 0); }
    void setAutoReadSeconds(int v) { sp.edit().putInt(K_AUTO_SECONDS, clamp(v, 0, 60)).commit(); }

    int progress(String path) { return sp.getInt(K_PROGRESS_PREFIX + key(path), 0); }
    void setProgress(String path, int page) { sp.edit().putInt(K_PROGRESS_PREFIX + key(path), page).commit(); }

    long textOffset(String path) { return sp.getLong(K_TEXTOFFSET_PREFIX + key(path), -1); }
    void setTextOffset(String path, long offset) {
        sp.edit().putLong(K_TEXTOFFSET_PREFIX + key(path), offset).commit();
    }

    int epubChapter(String path) { return sp.getInt("lec_" + key(path), 0); }
    void setEpubChapter(String path, int index) {
        sp.edit().putInt("lec_" + key(path), index).commit();
    }

    // ---- 阅读统计：与主程序同构的「书 × 天」模型 ----
    // 主程序：rt|bookId = {days:{dayKey:秒}, kind}，合并语义 per-(book,day) 取 max
    // （ReadingStatsBackup.merge）。lite版本地用 lrt_<bookId>@<day> 记录秒数，
    // 远端同构记录导入到 rrt_<bookId>@<day>（取 max 幂等）。展示时同一 (书,天)
    // 取 max(local,remote)，不同书在同一天的时间相加（用户要求的「叠加」）。

    private static final String P_LRT = "lrt_"; // 本地 书@天
    private static final String P_RRT = "rrt_"; // 远端同构 书@天

    private static String todayKey() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 主程序 isPortableId 的 4.4 等价：^[a-zA-Z0-9_:/-]{1,160}$，排除 local_ 段。 */
    static boolean portableId(String id) {
        if (id == null || id.length() == 0 || id.length() > 160) return false;
        if (id.startsWith("local_") || id.contains(":local_") || id.contains("/local_")) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                    (c >= '0' && c <= '9') || c == '_' || c == ':' || c == '/' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    /** 按「书×天」累加本地阅读秒数（hostBookId 需为主程序可移植 id）。 */
    void addReadSeconds(String hostBookId, int seconds) {
        if (seconds <= 0 || !portableId(hostBookId)) return;
        String k = P_LRT + hostBookId + "@" + todayKey();
        sp.edit().putInt(k, sp.getInt(k, 0) + seconds).commit();
    }

    /** 兼容旧调用：无书 id 时按天记到伪书 id（不会导出，仅本地展示）。 */
    void addReadSeconds(int seconds) {
        if (seconds <= 0) return;
        String k = "readsec_" + todayKey();
        sp.edit().putInt(k, sp.getInt(k, 0) + seconds).commit();
    }

    int readSeconds(String dayKey) { return sp.getInt("readsec_" + dayKey, 0); }

    /** 导入远端同构记录：per-(book,day) 取 max，幂等。 */
    void setRemoteBookSeconds(String hostBookId, String dayKey, int seconds) {
        if (!portableId(hostBookId) || seconds < 0) return;
        String k = P_RRT + hostBookId + "@" + dayKey;
        if (sp.getInt(k, 0) >= seconds) return;
        sp.edit().putInt(k, seconds).commit();
    }

    int remoteBookSeconds(String hostBookId, String dayKey) {
        return sp.getInt(P_RRT + hostBookId + "@" + dayKey, 0);
    }

    /** 批量导入远端同构统计：per-(book,day) 取 max，一次提交替代逐条 commit。 */
    int importRemoteBookSeconds(
            java.util.Map<String, java.util.Map<String, Integer>> byBook) {
        SharedPreferences.Editor e = sp.edit();
        int updated = 0;
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> be : byBook.entrySet()) {
            String book = be.getKey();
            if (!portableId(book)) continue;
            for (java.util.Map.Entry<String, Integer> de : be.getValue().entrySet()) {
                String k = P_RRT + book + "@" + de.getKey();
                int v = de.getValue();
                if (sp.getInt(k, 0) >= v) continue;
                e.putInt(k, v);
                updated++;
            }
        }
        if (updated > 0) e.commit();
        return updated;
    }

    /** 遍历本地+远端，得到 per-(book,day) 的合并值（取 max）。 */
    private java.util.Map<String, java.util.Map<String, Integer>> byBook(boolean remote) {
        String p = remote ? P_RRT : P_LRT;
        java.util.Map<String, java.util.Map<String, Integer>> out =
                new java.util.LinkedHashMap<String, java.util.Map<String, Integer>>();
        for (String k : sp.getAll().keySet()) {
            if (!k.startsWith(p)) continue;
            String rest = k.substring(p.length());
            int sep = rest.lastIndexOf('@');
            if (sep <= 0 || sep >= rest.length() - 1) continue;
            String book = rest.substring(0, sep);
            String day = rest.substring(sep + 1);
            java.util.Map<String, Integer> days = out.get(book);
            if (days == null) { days = new java.util.LinkedHashMap<String, Integer>(); out.put(book, days); }
            days.put(day, sp.getInt(k, 0));
        }
        return out;
    }

    /** 合并后的按书按天统计：bookId -> (day -> 秒)，同一 (书,天) 取 max。 */
    java.util.Map<String, java.util.Map<String, Integer>> mergedStatsByBook() {
        java.util.Map<String, java.util.Map<String, Integer>> local = byBook(false);
        java.util.Map<String, java.util.Map<String, Integer>> remote = byBook(true);
        java.util.Map<String, java.util.Map<String, Integer>> out =
                new java.util.LinkedHashMap<String, java.util.Map<String, Integer>>();
        out.putAll(local);
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> e : remote.entrySet()) {
            java.util.Map<String, Integer> days = out.get(e.getKey());
            if (days == null) {
                days = new java.util.LinkedHashMap<String, Integer>();
                out.put(e.getKey(), days);
            }
            for (java.util.Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                Integer cur = days.get(d.getKey());
                if (cur == null || d.getValue() > cur) days.put(d.getKey(), d.getValue());
            }
        }
        return out;
    }

    /** 合并后的每日总时长：同一天把所有书的秒数相加（叠加阅读时间）。 */
    java.util.Map<String, Integer> mergedReadSeconds() {
        java.util.Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> e : mergedStatsByBook().entrySet()) {
            for (java.util.Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                Integer cur = out.get(d.getKey());
                out.put(d.getKey(), (cur == null ? 0 : cur) + d.getValue());
            }
        }
        // 兼容旧全局按天分量（无书 id 的历史数据）
        for (java.util.Map.Entry<String, Integer> e : allReadSeconds().entrySet()) {
            Integer cur = out.get(e.getKey());
            out.put(e.getKey(), (cur == null ? 0 : cur) + e.getValue());
        }
        return out;
    }

    java.util.Map<String, Integer> allReadSeconds() {
        java.util.Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("readsec_")) out.put(k.substring("readsec_".length()), sp.getInt(k, 0));
        }
        return out;
    }

    java.util.Map<String, Integer> remoteTotalsByDay() {
        java.util.Map<String, Integer> out = new java.util.HashMap<String, Integer>();
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> e : byBook(true).entrySet()) {
            for (java.util.Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                Integer cur = out.get(d.getKey());
                out.put(d.getKey(), (cur == null ? 0 : cur) + d.getValue());
            }
        }
        return out;
    }

    /** 远端按书按天统计（供同步写回时与本地合并，避免丢主程序数据）。 */
    java.util.Map<String, java.util.Map<String, Integer>> remoteStatsByBook() { return byBook(true); }

    /** 清空本机阅读时长统计（本地按书×天 + 旧全局按天），不影响远端基线。 */
    void clearAllReadSeconds() {
        android.content.SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith(P_LRT) || k.startsWith("readsec_")) e.remove(k);
        }
        e.commit();
    }

    /** 可用字体文件：系统默认 + 用户放入 /sdcard/Books/fonts 的 TTF。
     *  已移除自动检测出的两个系统字体（Droid Sans Fallback / Droid Serif），它们无实用价值。 */
    static List<String[]> fontFiles() {
        List<String[]> out = new ArrayList<String[]>();
        out.add(new String[]{"", "系统默认"});
        java.io.File dir = new java.io.File("/sdcard/Books/fonts");
        java.io.File[] files = dir.listFiles();
        if (files != null) {
            Arrays.sort(files);
            for (java.io.File f : files) {
                String n = f.getName().toLowerCase();
                if (n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc")) {
                    out.add(new String[]{f.getAbsolutePath(), f.getName()});
                }
            }
        }
        return out;
    }

    /** 书架置顶标记（多选「置顶」功能）。 */
    void setPinned(String k, boolean pinned) {
        sp.edit().putBoolean("pinned_" + key(k), pinned).commit();
    }
    boolean isPinned(String k) { return sp.getBoolean("pinned_" + key(k), false); }

    /** 书名覆盖（多选「编辑信息」重命名）。 */
    void setTitleOverride(String k, String title) {
        sp.edit().putString("titleov_" + key(k), title).commit();
    }
    String getTitleOverride(String k) { return sp.getString("titleov_" + key(k), ""); }

    /** 本地书「从书架移除」隐藏集合：只隐藏书架条目，不删除 TXT 文件本身。 */
    void hideLocalBook(String path) {
        if (path == null || path.length() == 0) return;
        sp.edit().putBoolean("hidden_local_" + key(path), true).commit();
    }
    boolean isLocalBookHidden(String path) {
        return path != null && sp.getBoolean("hidden_local_" + key(path), false);
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    private static String key(String path) {
        if (path == null) return "0";
        return Integer.toHexString(path.hashCode());
    }
}
