package com.pearead.lite;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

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
 * 阅读统计：对齐主程序「我的 → 统计」页的核心可见信息，数据来自本机
 * LiteShelf 藏书、OnlineLibrary 在线书与 Prefs 阅读时长记录。
 * 纯黑白墨水屏样式：圆角卡片指标 + 文字进度条排行，无 GPU 图表。
 */
public class StatsActivity extends Activity {

    private Prefs prefs;
    private LiteShelf shelf;
    private OnlineLibrary onlineLib;
    private CoverLoader coverLoader;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("阅读统计");
        prefs = new Prefs(this);
        shelf = new LiteShelf(this);
        onlineLib = new OnlineLibrary(this);
        coverLoader = CoverLoader.get(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(12), dp(16), dp(32));
        root.addView(InkUI.pageHeader(this, "阅读统计"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);

        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        Map<String, Integer> readSec = prefs.mergedReadSeconds();

        // 番茄/书源在线书同时存在于 LiteShelf(fanqie:/legado: 影子条目) 和 OnlineLibrary，
        // 直接与 onlineCount 相加会把同一本算两遍（62+62=124）。与书架页 MainActivity.reload()
        // 保持一致：在线书以 OnlineLibrary 为准，shelf 只计非 fanqie:/legado: 的本地书。
        int onlineCount = onlineLib.books().size();
        int localCount = 0;
        for (LiteShelf.Book b : shelf.books()) {
            if (b.id.startsWith("fanqie:") || b.id.startsWith("legado:")) continue;
            localCount++;
        }
        int totalBooks = localCount + onlineCount;

        // —— 概览：三个并排指标卡 ——
        section(root, "文库概览");
        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setWeightSum(3f);
        metricCard(cards, "藏书", String.valueOf(totalBooks));
        metricCard(cards, "在线书", String.valueOf(onlineCount));
        metricCard(cards, "统计日期", fmt.format(new Date()));
        root.addView(cards, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // —— 阅读节律：两列指标卡 ——
        section(root, "阅读节律");
        int weekSec = 0;
        Calendar c = Calendar.getInstance();
        for (int i = 0; i < 7; i++) {
            String key = fmt.format(c.getTime());
            weekSec += get(readSec, key);
            c.add(Calendar.DAY_OF_MONTH, -1);
        }
        int streak = 0;
        c = Calendar.getInstance();
        for (int i = 0; i < 400; i++) {
            String key = fmt.format(c.getTime());
            if (get(readSec, key) > 0) streak++;
            else if (i > 0) break;
            c.add(Calendar.DAY_OF_MONTH, -1);
        }
        int totalSec = 0;
        for (Integer v : readSec.values()) totalSec += v;

        LinearLayout rhythmRow = new LinearLayout(this);
        rhythmRow.setOrientation(LinearLayout.HORIZONTAL);
        rhythmRow.setWeightSum(3f);
        metricCard(rhythmRow, "本周时长", formatDuration(weekSec));
        metricCard(rhythmRow, "连续阅读", streak + " 天");
        metricCard(rhythmRow, "累计时长", formatDuration(totalSec));
        root.addView(rhythmRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // —— 阅读排行：与「我的→读得最多」共用同一套数据与行样式 ——
        section(root, "阅读排行（进度优先）");
        final List<RankBook> rows = RankBook.collect(this);
        if (rows.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("书架还没有书籍，先去书城添加吧。");
            InkUI.setSp(empty, 15);
            empty.setTextColor(Theme.TEXT[0]);
            empty.setPadding(dp(6), dp(16), dp(6), dp(6));
            root.addView(empty);
        } else {
            // 统计页先展示前 30 本，点「全部」进一级页面看完整排行（与读得最多一致）
            int shown = Math.min(rows.size(), 30);
            for (int i = 0; i < shown; i++) {
                final RankBook r = rows.get(i);
                root.addView(RankBook.row(this, r, i, "stats_rank_", coverLoader,
                        new android.view.View.OnClickListener() {
                            @Override public void onClick(android.view.View v) {
                                RankBook.open(StatsActivity.this, r);
                            }
                        }));
            }
            if (rows.size() > shown) {
                TextView more = new TextView(this);
                more.setText("查看全部 " + rows.size() + " 本 ›");
                InkUI.setSp(more, 14);
                more.setTextColor(Theme.TEXT[0]);
                more.setPadding(dp(8), dp(8), dp(8), dp(4));
                more.setFocusable(false);
                more.setOnClickListener(new android.view.View.OnClickListener() {
                    @Override public void onClick(android.view.View v) {
                        startActivity(new Intent(StatsActivity.this, TopBooksActivity.class));
                    }
                });
                root.addView(more);
            }
        }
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

    private void section(LinearLayout root, String title) {
        TextView t = new TextView(this);
        t.setText(title);
        InkUI.setSp(t, 18);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(dp(2), dp(20), dp(2), dp(8));
        root.addView(t);
    }

    /** 指标卡：外框圆角矩形，上方小标签，下方大数值。 */
    private void metricCard(LinearLayout row, String label, String value) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackgroundDrawable(InkUI.border());
        card.setPadding(dp(4), dp(10), dp(4), dp(10));

        TextView v = new TextView(this);
        v.setText(value);
        InkUI.setSp(v, 17);
        v.setTextColor(Theme.TEXT[0]);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView l = new TextView(this);
        l.setText(label);
        InkUI.setSp(l, 12);
        l.setTextColor(Theme.TEXT[0]);
        l.setGravity(Gravity.CENTER);
        card.addView(l, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(card, lp);
    }

    private static int dp(android.content.Context c, float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                c.getResources().getDisplayMetrics()));
    }

    private int dp(float value) { return dp(this, value); }
}
