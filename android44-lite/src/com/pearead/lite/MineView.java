package com.pearead.lite;

import android.app.Activity;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.AsyncTask;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 「我的」页（参考主程序 MinimalMinePage 结构）：
 * 顶部今日阅读详情 + 功能入口行（RSS/统计/离线缓存/备份导入，带小图标）
 * + 阅读热力图 + 读得最多 + 关于；右上角设置齿轮进入所有设置。
 * 纯黑白墨水屏样式。
 */
final class MineView extends ScrollView {

    private final Activity act;
    private final SyncService sync;
    private final Prefs prefs;
    private final CoverLoader coverLoader;

    MineView(Activity act) {
        super(act);
        this.act = act;
        this.sync = new SyncService(act);
        this.prefs = new Prefs(act);
        this.coverLoader = CoverLoader.get(act);
        setBackgroundColor(Theme.BG[0]);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false); // 墨水屏隐藏滚动条残影

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(8), pad, dp(20));

        // 顶部：标题 + 右上角设置齿轮
        LinearLayout header = new LinearLayout(act);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(act);
        title.setText("我的");
        InkUI.setSp(title, 22);
        title.setTextColor(Theme.TEXT[0]);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView gear = new ImageView(act);
        int gs = dp(38);
        gear.setLayoutParams(new LinearLayout.LayoutParams(gs, gs));
        gear.setImageDrawable(MineIcons.get(MineIcons.SETTINGS));
        gear.setFocusable(false);
        gear.setPadding(dp(4), dp(4), dp(4), dp(4));
        gear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        });
        header.addView(gear);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 今日阅读概览卡（对齐主程序 MinimalReadingOverviewCard）
        root.addView(buildReadingOverview());

        // 功能入口：横排胶囊（对齐主程序：离线缓存 / 备份导入 / RSS 订阅）
        // 阅读统计入口移到「设置→数据管理」，避免多占一行空间。
        LinearLayout tools = new LinearLayout(act);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setBackgroundDrawable(InkUI.outlinePill());
        tools.setPadding(dp(6), dp(6), dp(6), dp(6));
        tools.addView(toolChip("离线缓存", MineIcons.CACHE, new View.OnClickListener() {
            @Override public void onClick(View v) {
                act.startActivity(new Intent(act, CachedBooksActivity.class));
            }
        }), chipLp());
        tools.addView(dividerV(), dividerLp());
        tools.addView(toolChip("备份导入", MineIcons.BACKUP, new View.OnClickListener() {
            @Override public void onClick(View v) {
                act.startActivity(new Intent(act, BackupImportActivity.class));
            }
        }), chipLp());
        tools.addView(dividerV(), dividerLp());
        // RSS 订阅是完整子系统（XML 解析+订阅管理+文章阅读），lite版定位是书籍阅读，
        // 在不增加资源占用的前提下不实现，改为「全部设置」直达设置页。
        tools.addView(toolChip("全部设置", MineIcons.SETTINGS, new View.OnClickListener() {
            @Override public void onClick(View v) { openSettings(); }
        }), chipLp());
        root.addView(tools, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 阅读热力图（第1项：横向 12 列 × 7 行，一行一周，右侧不再大片空白）
        root.addView(sectionTitle("阅读热力图"));
        root.addView(buildHeatmap());

        // 读得最多：标题右侧「全部 >」看全部已读书；默认只显示最新 3 本
        LinearLayout topHead = new LinearLayout(act);
        topHead.setOrientation(LinearLayout.HORIZONTAL);
        topHead.setGravity(Gravity.CENTER_VERTICAL);
        topHead.addView(sectionTitle("读得最多"), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView allTop = new TextView(act);
        allTop.setText("全部 ›");
        InkUI.setSp(allTop, 14);
        allTop.setTextColor(Theme.TEXT[0]);
        allTop.setPadding(dp(8), dp(4), dp(2), dp(4));
        allTop.setFocusable(false);
        allTop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAllTopBooks(); }
        });
        topHead.addView(allTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(topHead, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(buildTopBooks(3));

        // 关于（只保留一行大字入口，点进去关于页看完整信息）
        LinearLayout aboutRow = new LinearLayout(act);
        aboutRow.setOrientation(LinearLayout.HORIZONTAL);
        aboutRow.setGravity(Gravity.CENTER_VERTICAL);
        aboutRow.setPadding(0, dp(12), 0, dp(12));
        aboutRow.setFocusable(false);
        aboutRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showAbout(); }
        });
        TextView about = new TextView(act);
        about.setText("关于"); // 版本/简介收进关于页，这里只留一行大字入口
        InkUI.setSp(about, 20);
        about.setTextColor(Theme.TEXT[0]);
        aboutRow.addView(about, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView aboutArrow = new TextView(act);
        aboutArrow.setText("›");
        InkUI.setSp(aboutArrow, 20);
        aboutArrow.setTextColor(Theme.TEXT[0]);
        aboutRow.addView(aboutArrow);
        root.addView(aboutRow);

        addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        InkUI.applyFont(this);
    }

    /** 今日阅读概览：紧凑无框（对齐主程序），今日大字 + 本周/累计/连续一行。 */
    private View buildReadingOverview() {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(0, dp(4), 0, dp(10)); // 压缩上下占用

        TextView sub = new TextView(act);
        sub.setText("今日阅读");
        InkUI.setSp(sub, 13);
        sub.setTextColor(Theme.TEXT[0]);
        card.addView(sub);

        TextView today = new TextView(act);
        Integer tv = prefs.mergedReadSeconds().get(todayKey());
        int todaySec = tv == null ? 0 : tv;
        today.setText(todaySec <= 0 ? "还没开始" : formatDuration(todaySec));
        InkUI.setSp(today, 26);
        today.setTextColor(Theme.TEXT[0]);
        today.setTypeface(today.getTypeface(), android.graphics.Typeface.BOLD);
        today.setPadding(0, dp(1), 0, dp(6));
        card.addView(today);

        // 本周/累计/连续合并成一行小字（主程序：本周 X · 累计 X · 连续 X 天）
        TextView statsLine = new TextView(act);
        statsLine.setText("本周 " + formatDuration(weekSeconds()) + " · 累计 "
                + formatDuration(totalSeconds()) + " · 连续 " + streakDays() + " 天");
        InkUI.setSp(statsLine, 13);
        statsLine.setTextColor(Theme.TEXT[0]);
        card.addView(statsLine);
        return card;
    }

    private View metric(String label, String value) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextView v = new TextView(act);
        v.setText(value);
        InkUI.setSp(v, 16);
        v.setTextColor(Theme.TEXT[0]);
        TextView l = new TextView(act);
        l.setText(label);
        InkUI.setSp(l, 12);
        l.setTextColor(Theme.TEXT[0]);
        box.addView(v);
        box.addView(l);
        return box;
    }

    private View divider() {
        View d = new View(act);
        d.setBackgroundColor(Theme.LINE[0]);
        return d;
    }

    /**
     * 阅读热力图：左右自适应排列（对齐主程序）：按屏幕宽度自动计算周数，
     * 7 行（周一~周日）× N 列铺满宽度，顶部标月份、底部标图例与今天。
     * 用等宽字符 + 按列数微调字号，避免多 View 叠层，资源占用低。
     */
    private View buildHeatmap() {
        LinearLayout card = card();
        Map<String, Integer> sec = prefs.mergedReadSeconds();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);

        // 自适应列数：按可用宽度 / 每格宽度估算，限 8~20 周
        int availPx = getResources().getDisplayMetrics().widthPixels - dp(16) * 2 - dp(24);
        int cellPx = dp(17);
        int weeks = availPx / cellPx;
        if (weeks < 8) weeks = 8;
        if (weeks > 20) weeks = 20;

        // 生成 marks（按天连续），并对齐到周一开头
        Calendar startCal = Calendar.getInstance();
        startCal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY);
        startCal.add(Calendar.WEEK_OF_YEAR, -(weeks - 1));
        String[][] rows = new String[7][weeks];
        String[] monthLabel = new String[weeks];
        Calendar cur = (Calendar) startCal.clone();
        for (int col = 0; col < weeks; col++) {
            for (int d = 0; d < 7; d++) {
                int s = get(sec, fmt.format(cur.getTime()));
                rows[d][col] = (s <= 0 ? "□" : (s < 15 * 60 ? "▪" : "■"));
                if (d == 0) monthLabel[col] = new SimpleDateFormat("M月", Locale.US).format(cur.getTime());
                cur.add(Calendar.DAY_OF_MONTH, 1);
            }
        }

        // 月份标签行：只在每月第一列标注
        TextView months = new TextView(act);
        months.setTextColor(Theme.TEXT[0]);
        months.setGravity(Gravity.CENTER_HORIZONTAL);
        StringBuilder ms = new StringBuilder("    ");
        String lastMonth = "";
        for (int c = 0; c < weeks; c++) {
            String m = monthLabel[c];
            String show = (m != null && !m.equals(lastMonth)) ? m : "";
            if (m != null) lastMonth = m;
            // 每列固定 2 字符宽（中文月标签占 2 格）
            String pad = show.length() == 0 ? "  " : show;
            ms.append(pad);
        }
        months.setText(ms.toString());
        InkUI.setSp(months, Math.max(8, 12 - weeks / 8));
        months.setPadding(0, dp(4), 0, 0);
        card.addView(months);

        // 格子矩阵：7 行 × weeks 列，带星期标签
        TextView grid = new TextView(act);
        grid.setTextColor(Theme.TEXT[0]);
        grid.setLineSpacing(0, 0.90f);
        grid.setGravity(Gravity.CENTER_HORIZONTAL);
        StringBuilder sb = new StringBuilder();
        String[] weekNames = {"一", "三", "五", "日"}; // 只标奇数行，减少占用（对齐主程序间隔标注）
        for (int r = 0; r < 7; r++) {
            String label = "";
            for (String wn : weekNames) {
                if (wn.equals(String.valueOf(r + 1))) { label = wn; break; }
            }
            sb.append(label.isEmpty() ? " " : label).append(" ");
            for (int c = 0; c < weeks; c++) {
                sb.append(rows[r][c] == null ? " " : rows[r][c]);
            }
            if (r < 6) sb.append('\n');
        }
        grid.setText(sb.toString());
        // 字号按列数自适应：列越多字号越小，保证横向铺满且不换行
        float gridSp = 16f - (weeks - 8) * 0.35f;
        if (gridSp < 9f) gridSp = 9f;
        InkUI.setSp(grid, gridSp);
        grid.setPadding(0, dp(2), 0, dp(2));
        grid.setFocusable(false);
        final Map<String, Integer> gridDays = sec;
        grid.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showRecentReading(gridDays); }
        });
        card.addView(grid);

        // 图例 + 今天（不放左右箭头，避免看起来能翻页却没反应）
        TextView legend = new TextView(act);
        String todayStr = new SimpleDateFormat("yyyy年M月d日", Locale.US).format(new Date());
        legend.setText("今天 " + todayStr + "\n□ 未读  ▪ <15分  ■ ≥15分（点热力图看明细）");
        legend.setGravity(Gravity.CENTER);
        InkUI.setSp(legend, 11);
        legend.setTextColor(Theme.TEXT[0]);
        legend.setPadding(0, dp(6), 0, dp(2));
        card.addView(legend);
        return card;
    }

    /** 点热力图查看最近 14 天阅读明细，让这块区域有真实反馈。 */
    private void showRecentReading(Map<String, Integer> days) {
        SimpleDateFormat dayFmt = new SimpleDateFormat("MM-dd", Locale.US);
        SimpleDateFormat keyFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String[] lines = new String[14];
        int n = 0;
        Calendar c = Calendar.getInstance();
        for (int i = 0; i < 14; i++) {
            String key = keyFmt.format(c.getTime());
            Integer v = days.get(key);
            int sec = v == null ? 0 : v;
            lines[i] = dayFmt.format(c.getTime()) + "   " + (sec <= 0 ? "未读" : formatDuration(sec));
            if (sec > 0) n++;
            c.add(Calendar.DAY_OF_MONTH, -1);
        }
        new InkDialog(act).setTitle("最近 14 天（有阅读 " + n + " 天）")
            .setItems(lines, null).setPositiveButton("关闭", null).show();
    }

    /** 读得最多：按进度/最近阅读列出前 limit 本，行样式与阅读统计、全部页完全共用。 */
    private View buildTopBooks(int limit) {
        LinearLayout card = card();
        final List<RankBook> rank = RankBook.collect(act);
        int n = Math.min(limit, rank.size());
        if (n == 0) {
            TextView empty = new TextView(act);
            empty.setText("还没有阅读记录");
            InkUI.setSp(empty, 14);
            empty.setTextColor(Theme.TEXT[0]);
            card.addView(empty);
            return card;
        }
        for (int i = 0; i < n; i++) {
            final RankBook r = rank.get(i);
            card.addView(RankBook.row(act, r, i, "mine_rank_", coverLoader,
                    new View.OnClickListener() {
                        @Override public void onClick(View v) { RankBook.open(act, r); }
                    }));
        }
        return card;
    }

    /** 读得最多「全部」：一级页面展示全部已读书（不再弹窗，样式与读得最多一致）。 */
    private void showAllTopBooks() {
        act.startActivity(new Intent(act, TopBooksActivity.class));
    }

    /** 所有设置：一级跳转到 SettingsActivity（不再弹窗罗列）。 */
    private void openSettings() {
        act.startActivity(new Intent(act, SettingsActivity.class));
    }

    /** 供外部（MainActivity）触发导入。 */
    void importData() {
        final int n = new LiteShelf(act).scanAndImport();
        Toast.makeText(act, n > 0 ? "已导入 " + n + " 本" : "未发现新的导出文件",
                Toast.LENGTH_SHORT).show();
    }

    private void chooseDefaultPage() {
        final String[] labels = {"首页（书城）", "书架"};
        new InkDialog(act).setTitle("打开软件默认显示")
                .setSingleChoiceItems(labels, prefs.defaultPage(), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        prefs.setDefaultPage(which);
                        d.dismiss();
                        Toast.makeText(act, "已设为：" + labels[which], Toast.LENGTH_SHORT).show();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void showSyncDialog(EditText endpoint, EditText user,
                                EditText password, CheckBox insecure) {
        final String ep = endpoint.getText().toString().trim();
        if (ep.length() == 0) {
            Toast.makeText(act, "请先填写 WebDAV 地址", Toast.LENGTH_SHORT).show();
            return;
        }
        sync.configure(ep, user.getText().toString().trim(),
                password.getText().toString(), insecure.isChecked());
        final android.app.Dialog progress = InkProgress.show(
                act, "正在同步", "连接并合并 WebDAV 快照…", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    LiteShelf shelf = new LiteShelf(act);
                    OnlineLibrary online = new OnlineLibrary(act);
                    SyncService.SyncResult r = sync.sync(shelf, online);
                    return r.message;
                } catch (Exception e) {
                    return "同步失败：" + e.getMessage();
                }
            }
            @Override protected void onPostExecute(String msg) {
                try { progress.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private void showCacheMenu() {
        final OnlineLibrary lib = new OnlineLibrary(act);
        final List<OnlineLibrary.OnlineBook> books = lib.books();
        if (books.isEmpty()) {
            Toast.makeText(act, "还没有在线书缓存", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[books.size()];
        for (int i = 0; i < books.size(); i++) {
            names[i] = books.get(i).title + " · " + lib.cachedCount(books.get(i).id) + " 章";
        }
        new InkDialog(act).setTitle("在线书缓存")
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    final OnlineLibrary.OnlineBook b = books.get(which);
                    new InkDialog(act).setTitle("清除「" + b.title + "」缓存？")
                        .setPositiveButton("清除", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dd, int w) {
                                lib.clearCache(b.id);
                                Toast.makeText(act, "缓存已清除", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("取消", null).show();
                }
            }).show();
    }

    // ---- 统计辅助 ----

    private String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private int readSeconds(String key) {
        // 本地分量 + 主程序远端分量（G-Counter 单向导入）
        return prefs.readSeconds(key) + get(prefs.remoteTotalsByDay(), key);
    }

    private int weekSeconds() {
        int sum = 0;
        Calendar c = Calendar.getInstance();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        java.util.Map<String, Integer> merged = prefs.mergedReadSeconds();
        for (int i = 0; i < 7; i++) {
            sum += get(merged, fmt.format(c.getTime()));
            c.add(Calendar.DAY_OF_MONTH, -1);
        }
        return sum;
    }

    private int totalSeconds() {
        int sum = 0;
        for (Integer v : prefs.mergedReadSeconds().values()) sum += v;
        return sum;
    }

    private int streakDays() {
        int streak = 0;
        Calendar c = Calendar.getInstance();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        Map<String, Integer> sec = prefs.mergedReadSeconds();
        for (int i = 0; i < 400; i++) {
            if (get(sec, fmt.format(c.getTime())) > 0) streak++;
            else if (i > 0) break;
            c.add(Calendar.DAY_OF_MONTH, -1);
        }
        return streak;
    }

    private static int get(Map<String, Integer> m, String key) {
        Integer v = m.get(key);
        return v == null ? 0 : v;
    }

    private static String formatDuration(int seconds) {
        if (seconds <= 0) return "0 分钟";
        int hours = seconds / 3600;
        int mins = (seconds % 3600) / 60;
        if (hours > 0) return hours + " 小时 " + mins + " 分";
        return mins + " 分钟";
    }

    // ---- UI 辅助 ----

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundDrawable(InkUI.coverCardBorder());
        c.setPadding(dp(10), dp(8), dp(10), dp(8));
        c.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) c.getLayoutParams()).setMargins(0, dp(4), 0, dp(8));
        return c;
    }

    private TextView sectionTitle(String text) {
        TextView t = new TextView(act);
        t.setText(text);
        InkUI.setSp(t, 17);
        t.setTextColor(Theme.TEXT[0]);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    /** 横向功能胶囊按钮（图标+文字），参考底部按钮样式。 */
    private View toolChip(String label, String icon, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(act);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundDrawable(InkUI.pill(false));
        b.setPadding(dp(6), dp(10), dp(6), dp(10));
        b.setFocusable(false);
        ImageView iv = new ImageView(act);
        int sz = dp(21);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        iv.setImageDrawable(MineIcons.get(icon));
        b.addView(iv);
        TextView t = new TextView(act);
        t.setText(label);
        InkUI.setSp(t, 14);
        t.setTextColor(Theme.TEXT[0]);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        b.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private View dividerV() {
        View d = new View(act);
        d.setBackgroundColor(Theme.LINE[0]);
        return d;
    }

    /** 竖分隔线布局：垂直居中，避免靠上。 */
    private LinearLayout.LayoutParams dividerLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, dp(22));
        lp.gravity = Gravity.CENTER_VERTICAL;
        return lp;
    }

    private void showRssInfo() {
        new InkDialog(act).setTitle("RSS 订阅")
                .setMessage("lite版聚焦本地与在线书阅读，RSS 订阅请使用主程序。")
                .setPositiveButton("知道了", null).show();
    }

    /** 关于页（一级弹窗展示完整版本信息）。 */
    private void showAbout() {
        act.startActivity(new Intent(act, AboutActivity.class));
    }

    private View entryRow(String icon, String label, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(10), dp(4), dp(10));
        ImageView iv = new ImageView(act);
        int sz = dp(20);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        iv.setImageDrawable(MineIcons.get(icon));
        row.addView(iv);
        TextView t = new TextView(act);
        t.setText(label);
        InkUI.setSp(t, 16);
        t.setTextColor(Theme.TEXT[0]);
        t.setPadding(dp(10), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = new TextView(act);
        arrow.setText("›");
        InkUI.setSp(arrow, 20);
        arrow.setTextColor(Theme.TEXT[0]);
        row.addView(arrow);
        row.setFocusable(false);
        row.setOnClickListener(l);
        return row;
    }

    private Button actionButton(String label, View.OnClickListener l) {
        Button b = new Button(act);
        b.setText(label);
        b.setOnClickListener(l);
        InkUI.button(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout field(String label, EditText input) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setText(label);
        InkUI.setSp(t, 14);
        t.setTextColor(Theme.TEXT[0]);
        box.addView(t);
        input.setTextColor(Theme.TEXT[0]);
        input.setBackgroundDrawable(InkUI.border());
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private String versionName() {
        try {
            android.content.pm.PackageInfo p = act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return p.versionName;
        } catch (Exception e) { return "0.1.0"; }
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
