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

import java.util.List;

/**
 * 书城榜单一级页面（推荐榜/完本榜/巅峰榜/口碑榜）：封面 + 书名 + 简介，点条目进详情。
 * 参考番茄官方榜单页的直观列表，页面保持简洁、低资源占用。
 */
public class FanqieRankActivity extends Activity {

    private static final String[] RANK_TABS = {"推荐榜", "完本榜", "巅峰榜", "口碑榜"};
    private CoverLoader coverLoader;
    private LinearLayout listBox;
    private int rankTab = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        coverLoader = CoverLoader.get(this);
        rankTab = getIntent().getIntExtra("rankTab", 0);
        if (rankTab < 0 || rankTab > 3) rankTab = 0;

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(12), dp(16), dp(28));
        root.addView(InkUI.pageHeader(this, RANK_TABS[rankTab]),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sub = new TextView(this);
        sub.setText("TOP 榜单 · " + rankTabName() + " 精选");
        InkUI.setSp(sub, 13);
        sub.setTextColor(Theme.TEXT[0]);
        sub.setPadding(dp(2), dp(2), dp(2), dp(10));
        root.addView(sub);

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);

        List<FanqieApi.Book> cached = BookStoreView.cachedRankBooks(rankTab);
        if (cached != null && !cached.isEmpty()) {
            render(cached);
        } else {
            loadFromNetwork();
        }
    }

    private String rankTabName() {
        return RANK_TABS[rankTab];
    }

    private void loadFromNetwork() {
        final android.app.Dialog pd = InkProgress.show(this, "加载榜单", RANK_TABS[rankTab], true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... p) {
                try {
                    return FanqieApi.discovery("male");
                } catch (Exception e) {
                    return e;
                }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable) {
                    Toast.makeText(FanqieRankActivity.this,
                            "加载失败：" + ((Throwable) r).getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
                @SuppressWarnings("unchecked")
                List<FanqieApi.Group> groups = (List<FanqieApi.Group>) r;
                // 直接用本次请求到的分组按榜单语义挑书渲染，不依赖首页静态缓存
                render(pickFrom(groups));
            }
        }.execute();
    }

    private List<FanqieApi.Book> pickFrom(List<FanqieApi.Group> groups) {
        // 复用 BookStoreView 的挑书逻辑：临时通过反射不必要，这里用相同的关键词规则简化实现
        java.util.List<FanqieApi.Book> out = new java.util.ArrayList<FanqieApi.Book>();
        if (groups == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<String>();
        String[] keys = rankTab == 0 ? new String[]{"正在读", "新书上架", "推荐"}
                : rankTab == 1 ? new String[]{"完结", "完本", "已肥待宰"}
                : rankTab == 2 ? new String[]{"热搜", "阅读时长", "男性书友"}
                : new String[]{"有毒", "老书虫", "熬夜"};
        for (String k : keys) {
            for (FanqieApi.Group g : groups) {
                if (g.name.contains(k)) {
                    for (FanqieApi.Book b : g.books) if (seen.add(b.id)) out.add(b);
                }
            }
        }
        if (out.size() < 20) {
            for (FanqieApi.Group g : groups) {
                for (FanqieApi.Book b : g.books) if (seen.add(b.id)) out.add(b);
                if (out.size() >= 40) break;
            }
        }
        return out;
    }

    private void render(List<FanqieApi.Book> books) {
        listBox.removeAllViews();
        if (books == null || books.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无榜单数据");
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

    /** 单本书行：封面缩略图 + 排名 + 书名 + 作者 + 简介（简洁，低占用）。 */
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
        cover.setTag("fanqie_rank_" + index);
        if (b.cover.length() > 0) coverLoader.load(cover, "fanqie_rank_" + index, b.cover);
        box.addView(cover);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, 0, 0);

        TextView name = new TextView(this);
        name.setText((index + 1) + ". " + b.title);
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
                BookStoreView.openBookDetail(FanqieRankActivity.this, b);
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
