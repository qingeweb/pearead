package com.pearead.lite;

import android.app.Activity;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 小说类型分类页（首页右上「分类」入口）：顶部题材横排（对齐番茄官方分类浏览），
 * 点题材按关键词列出该类型书籍（封面+书名+作者+简介），点条目进详情页。
 * 纯黑白墨水屏、低资源占用。
 */
public class BookCategoryActivity extends Activity {

    private static final String[] CATEGORIES = {
            "玄幻", "都市", "仙侠", "科幻", "历史", "军事", "游戏", "悬疑",
            "言情", "青春", "轻小说", "现言", "古言", "短篇"
    };

    private CoverLoader coverLoader;
    private LinearLayout chipRow;
    private LinearLayout listBox;
    private TextView[] chips;
    private ScrollView scroll;
    private int selected = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        coverLoader = CoverLoader.get(this);

        scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(12), dp(16), dp(28));
        root.addView(InkUI.pageHeader(this, "小说分类"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        // 题材横排（可横向滑动）
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chips = new TextView[CATEGORIES.length];
        for (int i = 0; i < CATEGORIES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(CATEGORIES[i]);
            InkUI.setSp(chip, 15);
            chip.setGravity(Gravity.CENTER);
            chip.setFocusable(false);
            chip.setPadding(dp(14), dp(9), dp(14), dp(9));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectCategory(idx); }
            });
            chips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, dp(8), 0);
            chipRow.addView(chip, lp);
        }
        chipScroll.addView(chipRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(chipScroll);

        TextView hint = new TextView(this);
        hint.setText("按题材精选 · 点书名查看详情");
        InkUI.setSp(hint, 12);
        hint.setTextColor(Theme.TEXT[0]);
        hint.setPadding(dp(2), dp(10), dp(2), dp(8));
        root.addView(hint);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);
        updateChipStyle();
        load(selected);
    }

    private void selectCategory(int idx) {
        if (idx == selected) return;
        selected = idx;
        updateChipStyle();
        scroll.scrollTo(0, 0);
        load(selected);
    }

    private void updateChipStyle() {
        for (int i = 0; i < chips.length; i++) {
            boolean on = (i == selected);
            chips[i].setBackgroundDrawable(InkUI.pill(on));
            chips[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    private void load(int idx) {
        final String kw = CATEGORIES[idx];
        final android.app.Dialog pd = InkProgress.show(this, "加载分类", kw, true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... p) {
                try {
                    List<FanqieApi.Book> out = BookStoreView.filterByCategory(
                            FanqieApi.search(kw, 0), kw);
                    if (out.size() < 8) {
                        // 过滤 UGC 与串台后单页可能很少，补抓下一页。
                        out.addAll(BookStoreView.filterByCategory(
                                FanqieApi.search(kw, 10), kw));
                    }
                    return out;
                } catch (Exception e) {
                    return e;
                }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable) {
                    Toast.makeText(BookCategoryActivity.this,
                            "加载失败：" + ((Throwable) r).getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
                @SuppressWarnings("unchecked")
                List<FanqieApi.Book> books = (List<FanqieApi.Book>) r;
                render(books);
            }
        }.execute();
    }

    private void render(List<FanqieApi.Book> books) {
        listBox.removeAllViews();
        if (books == null || books.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("该题材暂无书籍");
            InkUI.setSp(empty, 15);
            empty.setTextColor(Theme.TEXT[0]);
            empty.setPadding(dp(4), dp(16), dp(4), dp(4));
            listBox.addView(empty);
            return;
        }
        for (int i = 0; i < books.size(); i++) {
            final FanqieApi.Book b = books.get(i);
            listBox.addView(bookRow(b, i));
        }
    }

    private View bookRow(final FanqieApi.Book b, int index) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackgroundDrawable(InkUI.coverCardBorder());
        box.setPadding(dp(8), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        box.setLayoutParams(lp);

        int tw = dp(56), th = dp(78);
        ImageView cover = new InkUI.CoverImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackgroundDrawable(InkUI.coverCardBorder());
        cover.setLayoutParams(new LinearLayout.LayoutParams(tw, th));
        cover.setTag("category_" + CATEGORIES[selected] + "_" + index);
        if (b.cover.length() > 0) coverLoader.load(cover, (String) cover.getTag(), b.cover);
        box.addView(cover);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, 0, 0);

        TextView name = new TextView(this);
        name.setText(b.title);
        InkUI.setSp(name, 15);
        name.setTextColor(Theme.TEXT[0]);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);

        TextView author = new TextView(this);
        author.setText(b.author == null || b.author.length() == 0 ? "" : "作者：" + b.author);
        InkUI.setSp(author, 12);
        author.setTextColor(Theme.TEXT[0]);
        author.setSingleLine(true);
        info.addView(author);

        TextView intro = new TextView(this);
        String desc = b.intro == null ? "" : b.intro;
        intro.setText(desc.length() > 46 ? desc.substring(0, 46) + "…" : desc);
        InkUI.setSp(intro, 12);
        intro.setTextColor(Theme.TEXT[0]);
        intro.setMaxLines(2);
        intro.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(intro);

        box.addView(info, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.setFocusable(false);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                BookStoreView.openBookDetail(BookCategoryActivity.this, b);
            }
        });
        return box;
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
