package com.pearead.lite;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 阅读排行统一组件：「我的 → 读得最多」「阅读统计 → 阅读排行」「读得最多·全部」共用。
 * 数据口径、行样式（封面缩略图 + 序号 + 书名 + 百分比）全部集中在此，避免多页面重复实现。
 */
final class RankBook {

    final String title;
    final int pct;
    final long time;
    final String cover;
    final String onlineId;
    final String path;

    RankBook(String title, int pct, long time, String cover, String onlineId, String path) {
        this.title = title == null || title.length() == 0 ? "未命名" : title;
        this.pct = pct;
        this.time = time;
        this.cover = cover == null ? "" : cover;
        this.onlineId = onlineId == null ? "" : onlineId;
        this.path = path == null ? "" : path;
    }

    /** 统一数据源：本地书 + 在线书，在线影子条目不重复计入，按进度优先、最近阅读兜底排序。 */
    static List<RankBook> collect(Context c) {
        final List<RankBook> out = new ArrayList<RankBook>();
        List<java.io.File> localFiles = BookStore.scan();
        for (LiteShelf.Book b : new LiteShelf(c).books()) {
            if (b.id.startsWith("fanqie:") || b.id.startsWith("legado:")) continue;
            int pct = b.progress >= 0 && b.progress <= 1 ? (int) (b.progress * 100) : 0;
            String path = "";
            for (java.io.File f : localFiles) {
                if (f.getName().equals(b.file)) { path = f.getAbsolutePath(); break; }
            }
            out.add(new RankBook(b.title, pct, b.time, "", "", path));
        }
        for (OnlineLibrary.OnlineBook b : new OnlineLibrary(c).books()) {
            int pct = b.chapterTotal > 0
                    ? (int) (100L * (b.chapterIndex + 1) / b.chapterTotal) : 0;
            out.add(new RankBook(b.title, pct, b.updatedAt > 0 ? b.updatedAt : b.addedAt,
                    b.cover == null ? "" : b.cover, b.id, ""));
        }
        Collections.sort(out, new Comparator<RankBook>() {
            @Override public int compare(RankBook a, RankBook b) {
                if (a.pct != b.pct) return b.pct > a.pct ? 1 : -1;
                return b.time > a.time ? 1 : (b.time < a.time ? -1 : 0);
            }
        });
        return out;
    }

    /**
     * 统一排行行：封面缩略图 + 序号 + 书名 + 百分比，整行垂直居中，外框统一大圆角。
     * @param index 从 0 开始的排名
     */
    static View row(Activity a, RankBook r, int index, String tagPrefix,
                    CoverLoader loader, View.OnClickListener click) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackgroundDrawable(InkUI.coverCardBorder());
        box.setPadding(dp(a, 8), dp(a, 6), dp(a, 10), dp(a, 6));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.bottomMargin = dp(a, 6);
        box.setLayoutParams(bLp);

        // 封面缩略图 30×42dp（无封面显示「书」占位）
        int tw = dp(a, 30), th = dp(a, 42);
        String tag = tagPrefix + index;
        View thumb;
        if (r.cover.length() > 0) {
            ImageView iv = new InkUI.CoverImageView(a);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setTag(tag);
            loader.load(iv, tag, r.cover);
            thumb = iv;
        } else {
            TextView ph = new TextView(a);
            ph.setText("书");
            InkUI.setSp(ph, 14);
            ph.setTextColor(Theme.TEXT[0]);
            ph.setGravity(Gravity.CENTER);
            thumb = ph;
        }
        thumb.setBackgroundDrawable(InkUI.coverCardBorder());
        thumb.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
        box.addView(thumb);

        // 序号
        TextView no = new TextView(a);
        no.setText(String.valueOf(index + 1));
        InkUI.setSp(no, 15);
        no.setTextColor(Theme.TEXT[0]);
        no.setGravity(Gravity.CENTER);
        no.setIncludeFontPadding(false);
        no.setSingleLine(true);
        no.setPadding(dp(a, 8), 0, dp(a, 2), 0);
        box.addView(no, new LinearLayout.LayoutParams(
                dp(a, 36), ViewGroup.LayoutParams.WRAP_CONTENT));

        // 书名
        TextView name = new TextView(a);
        name.setText(r.title);
        InkUI.setSp(name, 15);
        name.setTextColor(Theme.TEXT[0]);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setIncludeFontPadding(false);
        box.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 百分比
        TextView pct = new TextView(a);
        pct.setText(r.pct + "%");
        InkUI.setSp(pct, 14);
        pct.setTextColor(Theme.TEXT[0]);
        pct.setGravity(Gravity.CENTER_VERTICAL);
        pct.setIncludeFontPadding(false);
        pct.setPadding(dp(a, 6), 0, 0, 0);
        box.addView(pct, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (click != null) {
            box.setFocusable(false);
            box.setOnClickListener(click);
        }
        return box;
    }

    /** 统一打开书籍：在线书进阅读器，本地书按文件路径打开。 */
    static void open(Activity a, RankBook r) {
        if (r.onlineId.length() > 0 || r.path.length() > 0) {
            Intent i = new Intent(a, ReaderActivity.class);
            if (r.onlineId.length() > 0) i.putExtra("onlineId", r.onlineId);
            else i.putExtra("path", r.path);
            i.putExtra("title", r.title);
            a.startActivity(i);
        } else {
            Toast.makeText(a, "这本书只有书架条目，请把同名 TXT 拷到 /sdcard/Books",
                    Toast.LENGTH_LONG).show();
        }
    }

    private static int dp(Context c, float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                c.getResources().getDisplayMetrics()));
    }

    private RankBook() { throw new AssertionError(); }
}
