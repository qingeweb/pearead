package com.pearead.lite;

import android.app.Activity;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 离线缓存（对齐主程序「我的 → 离线缓存」页，去掉短剧/漫剧分类）。
 * 仅显示本机有缓存章节的在线书，纯黑白墨水屏样式，复用 CoverLoader 缓存封面。
 */
public class CachedBooksActivity extends Activity {

    private OnlineLibrary lib;
    private CoverLoader coverLoader;
    private LinearLayout listBox;
    private TextView statView;
    private String[] cats = {"全部", "番茄", "开源书源"};
    private int catIndex = 0;
    private final TextView[] catBtns = new TextView[3];

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("离线缓存");
        lib = new OnlineLibrary(this);
        coverLoader = CoverLoader.get(this);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(8), dp(16), dp(24));

        // 统一顶栏
        LinearLayout header = InkUI.pageHeader(this, "离线缓存");
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 分类胶囊：全部 / 小说 / 漫画 / 听书（短剧/漫剧不需要）
        LinearLayout catRow = new LinearLayout(this);
        catRow.setOrientation(LinearLayout.HORIZONTAL);
        catRow.setPadding(0, dp(8), 0, dp(6));
        for (int i = 0; i < cats.length; i++) {
            final int idx = i;
            TextView c = new TextView(this);
            c.setText(cats[i]);
            InkUI.setSp(c, 14);
            c.setGravity(Gravity.CENTER);
            c.setFocusable(false);
            c.setPadding(dp(14), dp(8), dp(14), dp(8));
            c.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { catIndex = idx; updateCatStyle(); render(); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            catRow.addView(c, lp);
            catBtns[i] = c;
        }
        root.addView(catRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 统计行：全部缓存 · N 项 · X B
        statView = new TextView(this);
        InkUI.setSp(statView, 15);
        statView.setTextColor(Theme.TEXT[0]);
        statView.setTypeface(statView.getTypeface(), android.graphics.Typeface.BOLD);
        statView.setPadding(0, dp(8), 0, dp(4));
        root.addView(statView);

        // 清空全部缓存
        TextView clearAll = new TextView(this);
        clearAll.setText("⌫  清空全部缓存");
        InkUI.setSp(clearAll, 14);
        clearAll.setTextColor(Theme.TEXT[0]);
        clearAll.setPadding(0, dp(8), 0, dp(8));
        clearAll.setFocusable(false);
        clearAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClearAll(); }
        });
        root.addView(clearAll);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);
        updateCatStyle();
        render();
    }

    private void updateCatStyle() {
        for (int i = 0; i < catBtns.length; i++) {
            boolean on = (i == catIndex);
            catBtns[i].setBackgroundDrawable(InkUI.pill(on));
            catBtns[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    private List<OnlineLibrary.OnlineBook> cachedBooks() {
        List<OnlineLibrary.OnlineBook> out = new ArrayList<OnlineLibrary.OnlineBook>();
        for (OnlineLibrary.OnlineBook b : lib.books()) {
            if (lib.cachedCount(b.id) <= 0) continue;
            if (catIndex == 1 && !OnlineLibrary.SOURCE_FANQIE.equals(b.source)) continue;
            if (catIndex == 2 && (b.source == null || !b.source.startsWith(OnlineLibrary.SOURCE_LEGADO))) continue;
            out.add(b);
        }
        return out;
    }

    private void render() {
        listBox.removeAllViews();
        List<OnlineLibrary.OnlineBook> books = cachedBooks();
        int totalChapters = 0;
        long totalBytes = 0;
        for (OnlineLibrary.OnlineBook b : books) {
            totalChapters += lib.cachedCount(b.id);
            totalBytes += lib.cachedBytes(b.id);
        }
        statView.setText("全部缓存 · " + books.size() + " 项 · " + humanSize(totalBytes));

        if (books.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(70), 0, dp(40));
            android.widget.ImageView icon = new android.widget.ImageView(this);
            icon.setImageDrawable(NavIcons.get(NavIcons.FOLDER, false, 1.8f, 0.9f));
            icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            icon.setColorFilter(Theme.TEXT[0]);
            empty.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
            TextView t = new TextView(this);
            t.setText("暂无已缓存内容");
            InkUI.setSp(t, 17);
            t.setTextColor(Theme.TEXT[0]);
            t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(12), 0, dp(6));
            empty.addView(t);
            TextView sub = new TextView(this);
            sub.setText("去书城发现故事，缓存后可离线阅读");
            InkUI.setSp(sub, 13);
            sub.setTextColor(Theme.TEXT[0]);
            sub.setGravity(Gravity.CENTER);
            empty.addView(sub);
            TextView go = new TextView(this);
            go.setText("去书城找书");
            InkUI.setSp(go, 15);
            go.setTextColor(Theme.BG[0]);
            go.setBackgroundColor(Theme.TEXT[0]);
            go.setGravity(Gravity.CENTER);
            go.setPadding(dp(20), dp(12), dp(20), dp(12));
            go.setFocusable(false);
            go.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });
            LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gp.topMargin = dp(24);
            gp.gravity = Gravity.CENTER_HORIZONTAL;
            empty.addView(go, gp);
            listBox.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (OnlineLibrary.OnlineBook b : books) {
            listBox.addView(bookRow(b), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private View bookRow(final OnlineLibrary.OnlineBook b) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundDrawable(InkUI.coverCardBorder());
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = dp(8);

        ImageView cover = new InkUI.CoverImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundDrawable(InkUI.coverCardBorder());
        String key = b.bookId.length() > 0 ? b.bookId : b.id;
        cover.setTag(key);
        if (b.cover.length() > 0) coverLoader.load(cover, key, b.cover);
        row.addView(cover, new LinearLayout.LayoutParams(dp(46), dp(62)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, dp(6), 0);
        TextView t = new TextView(this);
        t.setText(b.title);
        InkUI.setSp(t, 15);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(t);
        TextView m = new TextView(this);
        m.setText("已缓存 " + lib.cachedCount(b.id) + " 章 · " + b.author);
        InkUI.setSp(m, 12);
        m.setTextColor(Theme.TEXT[0]);
        m.setSingleLine(true);
        m.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(m);
        row.addView(info, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView del = new TextView(this);
        del.setText("删除");
        InkUI.setSp(del, 13);
        del.setTextColor(Theme.TEXT[0]);
        del.setBackgroundDrawable(InkUI.outlinePill());
        del.setPadding(dp(12), dp(7), dp(12), dp(7));
        del.setFocusable(false);
        del.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClear(b); }
        });
        row.addView(del);
        row.setFocusable(false);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(CachedBooksActivity.this, ReaderActivity.class);
                i.putExtra("onlineId", b.id);
                i.putExtra("title", b.title);
                startActivity(i);
            }
        });
        row.setLayoutParams(rp);
        return row;
    }

    private void confirmClear(final OnlineLibrary.OnlineBook b) {
        new InkDialog(this).setTitle("清除「" + b.title + "」缓存？")
            .setMessage("将删除已缓存的 " + lib.cachedCount(b.id) + " 章，书架条目保留。")
            .setPositiveButton("清除", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    lib.clearCache(b.id);
                    Toast.makeText(CachedBooksActivity.this, "缓存已清除", Toast.LENGTH_SHORT).show();
                    render();
                }
            }).setNegativeButton("取消", null).show();
    }

    private void confirmClearAll() {
        new InkDialog(this).setTitle("清空全部缓存？")
            .setMessage("将删除所有已缓存章节，书架条目保留。")
            .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    for (OnlineLibrary.OnlineBook b : lib.books()) lib.clearCache(b.id);
                    Toast.makeText(CachedBooksActivity.this, "已清空全部缓存", Toast.LENGTH_SHORT).show();
                    render();
                }
            }).setNegativeButton("取消", null).show();
    }

    private String humanSize(long bytes) {
        if (bytes <= 0) return "0 B";
        if (bytes >= 1024 * 1024) return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1048576.0);
        if (bytes >= 1024) return String.format(java.util.Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
