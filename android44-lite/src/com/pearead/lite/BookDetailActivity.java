package com.pearead.lite;

import android.app.Activity;
import android.content.Intent;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 在线书详情：元数据、简介、章节数与阅读/缓存/移除操作。 */
public class BookDetailActivity extends Activity {

    private String sourceKey = "";
    private String url = "";
    private String title = "";
    private String author = "";
    private String intro = "";
    private String cover = "";
    private String onlineId = "";
    private String bookId = "";

    private LegadoStore store;
    private OnlineLibrary onlineLib;
    private CoverLoader coverLoader;
    private TextView titleView;
    private TextView metaView;
    private TextView introView;
    private ImageView coverView;
    private TextView statScoreView, statReadView, statSerialView, statStatusView, updateView;
    private TextView tocCountView;
    private LinearLayout tagRow, tocPreview;
    private List<NetSource.Chapter> detailChapters = new ArrayList<NetSource.Chapter>();
    private int jumpChapter = -1;
    private String detailScore = "", detailReadCount = "", detailWordNumber = "", detailNewChapter = "";
    private String detailCategory = "";
    private int detailCreationStatus = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("书籍详情");
        sourceKey = getIntent().getStringExtra("sourceKey") == null ? "" : getIntent().getStringExtra("sourceKey");
        url = getIntent().getStringExtra("url") == null ? "" : getIntent().getStringExtra("url");
        title = getIntent().getStringExtra("title") == null ? "" : getIntent().getStringExtra("title");
        author = getIntent().getStringExtra("author") == null ? "" : getIntent().getStringExtra("author");
        intro = getIntent().getStringExtra("intro") == null ? "" : getIntent().getStringExtra("intro");
        cover = getIntent().getStringExtra("cover") == null ? "" : getIntent().getStringExtra("cover");
        onlineId = getIntent().getStringExtra("onlineId") == null ? "" : getIntent().getStringExtra("onlineId");
        // 番茄书：bookId 从 url 的 /page/<id> 解析；同时兼容 intent 直接传入。
        bookId = getIntent().getStringExtra("bookId") == null ? "" : getIntent().getStringExtra("bookId");
        if (bookId.length() == 0 && url.indexOf("/page/") >= 0) {
            bookId = url.substring(url.indexOf("/page/") + 6);
        }
        if (bookId.length() == 0 && onlineId.indexOf(':') > 0) {
            bookId = onlineId.substring(onlineId.indexOf(':') + 1);
        }
        // 书城传入的真实元数据（评分/在读/字数/更新章），无需再调 detail 接口
        detailScore = extra("score");
        detailReadCount = extra("readCount");
        detailWordNumber = extra("wordNumber");
        detailNewChapter = extra("newChapter");
        detailCategory = extra("category");
        detailCreationStatus = getIntent().getIntExtra("creationStatus", -1);
        store = new LegadoStore(this);
        onlineLib = new OnlineLibrary(this);
        coverLoader = CoverLoader.get(this);

        // 整体：顶部标题栏 + 可滚动内容 + 底部固定操作栏（对齐主程序小说详情页）
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(Theme.BG[0]);

        // 顶部标题栏：左返回箭头 + 居中「小说详情」+ 右「＋书架」
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(10), dp(14), dp(10));
        ImageView back = new ImageView(this);
        back.setImageDrawable(NavIcons.get(NavIcons.BACK, false));
        back.setScaleType(ImageView.ScaleType.FIT_CENTER);
        back.setFocusable(false);
        back.setPadding(dp(4), dp(6), dp(6), dp(6));
        back.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { finish(); } });
        header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView headerTitle = new TextView(this);
        headerTitle.setText("小说详情");
        InkUI.setSp(headerTitle, 18);
        headerTitle.setTextColor(Theme.TEXT[0]);
        headerTitle.setTypeface(headerTitle.getTypeface(), android.graphics.Typeface.BOLD);
        headerTitle.setGravity(Gravity.CENTER);
        header.addView(headerTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView addShelfTop = new TextView(this);
        addShelfTop.setText("＋ 书架");
        InkUI.setSp(addShelfTop, 14);
        addShelfTop.setTextColor(Theme.TEXT[0]);
        addShelfTop.setBackgroundDrawable(InkUI.outlinePill());
        addShelfTop.setGravity(Gravity.CENTER);
        addShelfTop.setPadding(dp(12), dp(7), dp(12), dp(7));
        addShelfTop.setFocusable(false);
        addShelfTop.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { addAndRead(2); } });
        header.addView(addShelfTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        screen.addView(header);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(6), dp(14), dp(14));

        // 信息卡：圆角细框整卡
        LinearLayout infoCard = card();
        LinearLayout infoTop = new LinearLayout(this);
        infoTop.setOrientation(LinearLayout.HORIZONTAL);
        infoTop.setPadding(dp(10), dp(10), dp(10), dp(10));
        // 封面（复用 CoverLoader 缓存）
        FrameLayout coverBox = new FrameLayout(this);
        coverBox.setBackgroundDrawable(InkUI.border());
        TextView coverText = new TextView(this);
        coverText.setText(title.length() > 0 ? title.substring(0, 1) : "书");
        coverText.setTextColor(Theme.TEXT[0]);
        coverText.setTextSize(30);
        coverText.setGravity(Gravity.CENTER);
        coverBox.addView(coverText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        coverView = new InkUI.CoverImageView(this);
        coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverView.setAdjustViewBounds(false);
        coverBox.addView(coverView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        infoTop.addView(coverBox, new LinearLayout.LayoutParams(dp(92), dp(128)));

        LinearLayout infoText = new LinearLayout(this);
        infoText.setOrientation(LinearLayout.VERTICAL);
        infoText.setPadding(dp(12), 0, 0, 0);
        titleView = new TextView(this);
        titleView.setTextSize(19);
        titleView.setText(title);
        titleView.setTextColor(Theme.TEXT[0]);
        titleView.setTypeface(titleView.getTypeface(), android.graphics.Typeface.BOLD);
        infoText.addView(titleView);
        metaView = new TextView(this);
        metaView.setTextSize(14);
        metaView.setTextColor(Theme.TEXT[0]);
        metaView.setPadding(0, dp(6), 0, dp(6));
        infoText.addView(metaView);
        updateView = new TextView(this);
        updateView.setText("更新至 —");
        InkUI.setSp(updateView, 12);
        updateView.setTextColor(Theme.TEXT[0]);
        updateView.setPadding(0, dp(8), 0, 0);
        updateView.setMaxLines(1);
        updateView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoText.addView(updateView);
        infoTop.addView(infoText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        infoCard.addView(infoTop);

        // 三栏指标：评分 / 在读 / 连载状态（真实字段，未拿到前显示 —）
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        stats.setPadding(dp(10), dp(10), dp(10), dp(8));
        TextView[] sv = new TextView[1];
        TextView[] sl = new TextView[1];
        stats.addView(statCell("—", "评分", sv, null),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statScoreView = sv[0];
        stats.addView(vline(), vlineLp());
        stats.addView(statCell("—", "在读", sv, null),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statReadView = sv[0];
        stats.addView(vline(), vlineLp());
        stats.addView(statCell("—", "完结", sv, sl),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statSerialView = sv[0];
        statStatusView = sl[0];
        infoCard.addView(stats);
        // 标签胶囊行（真实分类，来自书城 cell 的 category）
        tagRow = new LinearLayout(this);
        tagRow.setOrientation(LinearLayout.HORIZONTAL);
        tagRow.setPadding(dp(10), 0, dp(10), dp(10));
        renderTags();
        infoCard.addView(tagRow);
        root.addView(infoCard);

        // 简介卡
        LinearLayout introCard = card();
        TextView introHead = new TextView(this);
        introHead.setText("简介");
        InkUI.setSp(introHead, 17);
        introHead.setTextColor(Theme.TEXT[0]);
        introHead.setTypeface(introHead.getTypeface(), android.graphics.Typeface.BOLD);
        introHead.setPadding(dp(12), dp(10), dp(12), dp(4));
        introCard.addView(introHead);
        introView = new TextView(this);
        introView.setTextSize(14);
        introView.setTextColor(Theme.TEXT[0]);
        introView.setPadding(dp(12), dp(4), dp(12), dp(4));
        introView.setMaxLines(4);
        introView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        introCard.addView(introView);
        final TextView introMore = new TextView(this);
        introMore.setText("展开全部 ⌄");
        InkUI.setSp(introMore, 13);
        introMore.setTextColor(Theme.TEXT[0]);
        introMore.setPadding(dp(12), dp(4), dp(12), dp(10));
        introMore.setFocusable(false);
        introMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean expanded = introView.getMaxLines() > 4;
                introView.setMaxLines(expanded ? 4 : Integer.MAX_VALUE);
                introMore.setText(expanded ? "展开全部 ⌄" : "收起 ⌃");
            }
        });
        introCard.addView(introMore);
        root.addView(introCard);

        // 目录卡：前 3 章预览 + 全部目录
        LinearLayout tocCard = card();
        LinearLayout tocHead = new LinearLayout(this);
        tocHead.setOrientation(LinearLayout.HORIZONTAL);
        tocHead.setGravity(Gravity.CENTER_VERTICAL);
        tocHead.setPadding(dp(12), dp(10), dp(12), dp(6));
        TextView tocTitle = new TextView(this);
        tocTitle.setText("目录");
        InkUI.setSp(tocTitle, 17);
        tocTitle.setTextColor(Theme.TEXT[0]);
        tocTitle.setTypeface(tocTitle.getTypeface(), android.graphics.Typeface.BOLD);
        tocHead.addView(tocTitle);
        tocCountView = new TextView(this);
        tocCountView.setText("共 " + (chapterCountHint() > 0 ? chapterCountHint() : "?") + " 章");
        InkUI.setSp(tocCountView, 13);
        tocCountView.setTextColor(Theme.TEXT[0]);
        tocCountView.setGravity(Gravity.RIGHT);
        tocHead.addView(tocCountView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tocCard.addView(tocHead);
        tocPreview = new LinearLayout(this);
        tocPreview.setOrientation(LinearLayout.VERTICAL);
        TextView loading = new TextView(this);
        loading.setText("目录加载中…");
        InkUI.setSp(loading, 14);
        loading.setTextColor(Theme.TEXT[0]);
        loading.setPadding(dp(12), dp(10), dp(12), dp(10));
        tocPreview.addView(loading);
        tocCard.addView(tocPreview);
        TextView tocAll = new TextView(this);
        tocAll.setText("全部目录 ›");
        InkUI.setSp(tocAll, 14);
        tocAll.setTextColor(Theme.TEXT[0]);
        tocAll.setGravity(Gravity.CENTER);
        tocAll.setPadding(dp(12), dp(10), dp(12), dp(12));
        tocAll.setFocusable(false);
        tocAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showFullToc(); }
        });
        tocCard.addView(tocAll);
        root.addView(tocCard);

        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        screen.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 底部固定操作栏：听书 / 下载 / 开始阅读（图标参考主程序）
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundColor(Theme.BG[0]);
        bottom.setPadding(dp(14), dp(8), dp(14), dp(10));
        bottom.addView(bottomIconBtn("听书", NavIcons.HEADPHONES, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(BookDetailActivity.this, "听书功能请使用主程序", Toast.LENGTH_SHORT).show();
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        bottom.addView(bottomIconBtn("下载", NavIcons.DOWNLOAD, new View.OnClickListener() {
            @Override public void onClick(View v) { addAndRead(1); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));
        TextView startRead = new TextView(this);
        startRead.setText("开始阅读");
        InkUI.setSp(startRead, 17);
        startRead.setTag("keep_inverse"); // 黑底白字，避免 InkUI.apply 覆盖成黑字
        startRead.setTextColor(Theme.BG[0]);
        startRead.setBackgroundDrawable(InkUI.pill(true)); // 圆角黑底按钮
        startRead.setGravity(Gravity.CENTER);
        startRead.setFocusable(false);
        startRead.setPadding(dp(12), dp(14), dp(12), dp(14));
        startRead.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { addAndRead(0); } });
        bottom.addView(startRead, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
        screen.addView(bottom);

        setContentView(screen);
        InkUI.apply(this);
        refreshMeta();
        loadCover();
        applyDetailFields(); // 书城传入的真实字段直接显示，不依赖 loadBookInfo（番茄无 LegadoSource 时会早退）
        loadBookInfo();
        loadTocPreview();   // 真实目录预览，不使用写死的示例章节
        if (detailCreationStatus < 0) loadFanqieStatus();
    }

    /** 圆角细框卡片容器。 */
    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundDrawable(InkUI.border());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }

    private View statCell(String value, String label) {
        return statCell(value, label, null, null);
    }

    private View statCell(String value, String label, TextView[] outValue) {
        return statCell(value, label, outValue, null);
    }

    /** 三栏：上数值、下标签，全部居中（数值/标签均可外部回填）。 */
    private View statCell(String value, String label, TextView[] outValue, TextView[] outLabel) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView v = new TextView(this);
        v.setText(value);
        InkUI.setSp(v, 17);
        v.setTextColor(Theme.TEXT[0]);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setTypeface(v.getTypeface(), android.graphics.Typeface.BOLD);
        TextView l = new TextView(this);
        l.setText(label);
        InkUI.setSp(l, 12);
        l.setTextColor(Theme.TEXT[0]);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        box.addView(v); box.addView(l);
        if (outValue != null && outValue.length > 0) outValue[0] = v;
        if (outLabel != null && outLabel.length > 0) outLabel[0] = l;
        return box;
    }

    /** 番茄官方 detail 字段回填评分/在读/连载状态/更新章。 */
    private void applyDetailFields() {
        if (statScoreView != null)
            statScoreView.setText(detailScore.length() > 0 ? detailScore : "—");
        if (statReadView != null)
            statReadView.setText(formatCount(detailReadCount));
        // 第三栏：上=字数，下=连载状态（对齐主程序「完结/连载」展示）。
        if (statSerialView != null) {
            statSerialView.setText(formatCount(detailWordNumber));
        }
        if (statStatusView != null) {
            String status = "—";
            if (detailCreationStatus == 0) status = "完结";
            else if (detailCreationStatus == 1) status = "连载中";
            else if (detailCreationStatus == 4) status = "停更";
            statStatusView.setText(status);
        }
        if (updateView != null && detailNewChapter.length() > 0) {
            String nc = detailNewChapter;
            if (nc.length() > 24) nc = nc.substring(0, 24) + "…";
            updateView.setText("更新至 " + nc);
        }
    }

    private String extra(String key) {
        String v = getIntent().getStringExtra(key);
        return v == null ? "" : v;
    }

    private void renderTags() {
        if (tagRow == null) return;
        tagRow.removeAllViews();
        java.util.List<String> tags = new java.util.ArrayList<String>();
        if (detailCategory.length() > 0) {
            String[] parts = detailCategory.split("[,，/\\s]+");
            for (String p : parts) if (p.length() > 0 && tags.size() < 5) tags.add(p);
        }
        if (tags.isEmpty()) tags.add("番茄小说");
        for (final String tn : tags) {
            TextView t = new TextView(this);
            t.setText(tn);
            InkUI.setSp(t, 12);
            t.setTextColor(Theme.TEXT[0]);
            t.setBackgroundDrawable(InkUI.outlinePill());
            t.setPadding(dp(8), dp(3), dp(8), dp(3));
            t.setFocusable(false);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent it = new Intent(BookDetailActivity.this, NetSearchActivity.class);
                    it.putExtra("query", tn);
                    startActivity(it);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            tagRow.addView(t, lp);
        }
    }

    private String formatCount(String raw) {
        if (raw == null || raw.length() == 0) return "—";
        try {
            long n = Long.parseLong(raw);
            if (n >= 100000000) return String.format(Locale.CHINA, "%.1f亿", n / 100000000.0);
            if (n >= 10000) return String.format(Locale.CHINA, "%.1f万", n / 10000.0);
            return String.valueOf(n);
        } catch (Exception e) { return raw; }
    }

    private View vline() {
        View d = new View(this);
        d.setBackgroundColor(Theme.LINE[0]);
        return d;
    }

    /** 分隔线垂直居中，避免看起来贴在某一栏文字前面。 */
    private LinearLayout.LayoutParams vlineLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(1, dp(34));
        lp.gravity = Gravity.CENTER_VERTICAL;
        return lp;
    }

    /** 底部图标按钮：上图标、下文字（图标参考主程序 Lucide headphones/download）。 */
    private View bottomIconBtn(String label, String iconType, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(NavIcons.get(iconType, false));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = new TextView(this);
        t.setText(label);
        InkUI.setSp(t, 13);
        t.setTextColor(Theme.TEXT[0]);
        t.setGravity(Gravity.CENTER);
        b.addView(t);
        b.setPadding(dp(10), dp(6), dp(14), dp(6));
        b.setFocusable(false);
        b.setOnClickListener(l);
        return b;
    }

    private int chapterCountHint() {
        OnlineLibrary.OnlineBook b = findExisting();
        return b == null ? -1 : b.chapterTotal;
    }

    /** 书城 cell 没带 creation_status 时，用官方搜索按 bookId 补真实完结/连载状态。 */
    private void loadFanqieStatus() {
        if (!isFanqie() || bookId.length() == 0 || title.length() == 0) return;
        new AsyncTask<Void, Void, Integer>() {
            @Override protected Integer doInBackground(Void... params) {
                try {
                    List<FanqieApi.Book> hits = FanqieApi.search(title, 0);
                    for (FanqieApi.Book b : hits) {
                        if (b.id.equals(bookId)) return b.creationStatus;
                    }
                } catch (Exception ignored) {}
                return -1;
            }
            @Override protected void onPostExecute(Integer status) {
                if (status != null && status >= 0) {
                    detailCreationStatus = status;
                    applyDetailFields();
                }
            }
        }.execute();
    }

    /** 拉取真实目录，只显示前 3 章预览；失败可点击重试，不放写死假章节。 */
    private void loadTocPreview() {
        OnlineLibrary.OnlineBook existing = findExisting();
        if (existing != null) {
            List<NetSource.Chapter> cached = onlineLib.loadChapters(existing.id);
            if (cached != null && !cached.isEmpty()) {
                detailChapters = cached;
                renderTocPreview();
                return;
            }
        }
        new AsyncTask<Void, Void, List<NetSource.Chapter>>() {
            @Override protected List<NetSource.Chapter> doInBackground(Void... params) {
                try {
                    if (isFanqie()) return NetSource.fanqieDirectory(bookId, url);
                    LegadoSource src = store.find(sourceKey);
                    if (src == null) return new ArrayList<NetSource.Chapter>();
                    LegadoService.Book b = new LegadoService.Book();
                    b.sourceKey = src.key();
                    b.sourceName = src.name;
                    b.url = url;
                    b.tocUrl = url;
                    b.name = title;
                    b.author = author;
                    return new LegadoService(store).toc(src, b);
                } catch (Exception e) {
                    return new ArrayList<NetSource.Chapter>();
                }
            }
            @Override protected void onPostExecute(List<NetSource.Chapter> result) {
                detailChapters = result == null ? new ArrayList<NetSource.Chapter>() : result;
                if (detailChapters.isEmpty()) {
                    tocPreview.removeAllViews();
                    TextView retry = new TextView(BookDetailActivity.this);
                    retry.setText("目录暂不可用，点此重试");
                    InkUI.setSp(retry, 14);
                    retry.setTextColor(Theme.TEXT[0]);
                    retry.setPadding(dp(12), dp(10), dp(12), dp(10));
                    retry.setFocusable(false);
                    retry.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { loadTocPreview(); }
                    });
                    tocPreview.addView(retry);
                    return;
                }
                renderTocPreview();
            }
        }.execute();
    }

    private void renderTocPreview() {
        if (tocPreview == null || detailChapters.isEmpty()) return;
        tocPreview.removeAllViews();
        if (tocCountView != null) tocCountView.setText("共 " + detailChapters.size() + " 章");
        int n = Math.min(3, detailChapters.size());
        for (int i = 0; i < n; i++) {
            final int idx = i;
            TextView ch = new TextView(this);
            ch.setText(detailChapters.get(i).title);
            InkUI.setSp(ch, 14);
            ch.setTextColor(Theme.TEXT[0]);
            ch.setPadding(dp(12), dp(10), dp(12), dp(10));
            ch.setFocusable(false);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openChapter(idx); }
            });
            tocPreview.addView(ch);
            if (i < n - 1) {
                View div = new View(this);
                div.setBackgroundColor(Theme.LINE[0]);
                tocPreview.addView(div, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1));
            }
        }
    }

    /** 全部目录：真实章名列表，点章节直接加入书架并跳到该章。 */
    private void showFullToc() {
        if (detailChapters.isEmpty()) {
            Toast.makeText(this, "目录还未加载完成", Toast.LENGTH_SHORT).show();
            return;
        }
        int n = Math.min(500, detailChapters.size());
        CharSequence[] names = new CharSequence[n];
        for (int i = 0; i < n; i++) names[i] = detailChapters.get(i).title;
        new InkDialog(this).setTitle("全部目录（共 " + detailChapters.size() + " 章）")
            .setItems(names, new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int which) {
                    openChapter(which);
                }
            }).show();
    }

    private void openChapter(int index) {
        jumpChapter = index;
        addAndRead(0);
    }

    /** 封面复用 CoverLoader 缓存：key 优先用番茄 bookId（与书城卡片一致），次要回退书名。 */
    private void loadCover() {
        if (coverView == null || cover.length() == 0) return;
        String key = bookId.length() > 0 ? bookId : title;
        coverView.setTag(key);
        coverLoader.load(coverView, key, cover);
    }

    private Button action(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(l);
        return b;
    }

    private void refreshMeta() {
        LegadoSource src = store.find(sourceKey);
        OnlineLibrary.OnlineBook existing = findExisting();
        String meta = (author.isEmpty() ? "作者未知" : author)
                + " · " + (src == null ? "番茄/通用源" : src.name);
        if (existing != null && existing.chapterTotal > 0) {
            meta += " · 共 " + existing.chapterTotal + " 章";
        }
        metaView.setText(meta);
        introView.setText(intro.isEmpty() ? "暂无简介" : intro);
    }

    private OnlineLibrary.OnlineBook findExisting() {
        if (!onlineId.isEmpty()) {
            OnlineLibrary.OnlineBook b = onlineLib.get(onlineId);
            if (b != null) return b;
        }
        for (OnlineLibrary.OnlineBook b : onlineLib.books()) {
            if (b.bookId.equals(url) || (!bookId.isEmpty() && b.bookId.equals(bookId))) return b;
        }
        return null;
    }

    private boolean isFanqie() {
        return OnlineLibrary.SOURCE_FANQIE.equals(sourceKey);
    }

    private void loadBookInfo() {
        final LegadoSource src = store.find(sourceKey);
        if (src == null || url.isEmpty()) return;
        final android.app.Dialog pd = InkProgress.show(this, "书籍详情", "读取元数据…", true, false);
        new AsyncTask<Void, Void, LegadoService.Book>() {
            @Override protected LegadoService.Book doInBackground(Void... params) {
                LegadoService.Book b = new LegadoService.Book();
                b.sourceKey = src.key();
                b.sourceName = src.name;
                b.url = url;
                b.tocUrl = url;
                b.name = title;
                b.author = author;
                b.intro = intro;
                b.coverUrl = cover;
                try { new LegadoService(store).fillBookInfo(src, b); } catch (Exception ignored) {}
                return b;
            }
            @Override protected void onPostExecute(LegadoService.Book b) {
                pd.dismiss();
                title = b.name;
                author = b.author;
                intro = b.intro;
                cover = b.coverUrl;
                titleView.setText(title);
                refreshMeta();
                loadCover();
                applyDetailFields();
            }
        }.execute();
    }

    private void addAndRead(final int action) {
        final OnlineLibrary.OnlineBook existing = findExisting();
        if (existing != null && action == 2) {
            if (existing.inShelf) {
                Toast.makeText(this, "已在书架", Toast.LENGTH_SHORT).show();
            } else {
                onlineLib.setInShelf(existing.id, true);
                Toast.makeText(this, "已加入书架", Toast.LENGTH_SHORT).show();
            }
            finish();
            return;
        }
        // action=0「开始阅读」不默认加入书架；只有手动点「＋书架」或「下载」才入架
        final boolean addShelf = action != 0;
        final android.app.Dialog pd = InkProgress.show(this,
                addShelf ? "加入书架" : "打开阅读", "读取目录…", true, false);
        new AsyncTask<Void, Void, String>() {
            private String id;
            private OnlineLibrary.OnlineBook cachedBook;
            private List<NetSource.Chapter> cachedChapters;
            @Override protected String doInBackground(Void... params) {
                try {
                    OnlineLibrary.OnlineBook b = existing;
                    if (b == null) {
                        if (isFanqie()) {
                            NetSource.BookInfo info = new NetSource.BookInfo();
                            info.id = bookId;
                            info.title = title;
                            info.author = author;
                            info.description = intro;
                            info.cover = cover;
                            b = onlineLib.add(info, OnlineLibrary.SOURCE_FANQIE, addShelf);
                        } else {
                            LegadoService.Book info = new LegadoService.Book();
                            info.sourceKey = sourceKey;
                            info.sourceName = store.find(sourceKey) == null ? "" : store.find(sourceKey).name;
                            info.url = url;
                            info.tocUrl = url;
                            info.name = title;
                            info.author = author;
                            info.intro = intro;
                            info.coverUrl = cover;
                            b = onlineLib.addLegado(info, addShelf);
                        }
                    }
                    id = b.id;
                    List<NetSource.Chapter> chapters = onlineLib.loadChapters(id);
                    if (chapters.isEmpty()) {
                        if (isFanqie()) {
                            chapters = NetSource.fanqieDirectory(bookId, url);
                            if (chapters.isEmpty()) return "番茄目录为空";
                        } else {
                            LegadoSource src = store.find(sourceKey);
                            if (src == null) return "书源不存在";
                            LegadoService.Book info = new LegadoService.Book();
                            info.sourceKey = sourceKey;
                            info.sourceName = src.name;
                            info.url = url;
                            info.tocUrl = url;
                            info.name = title;
                            info.author = author;
                            info.intro = intro;
                            info.coverUrl = cover;
                            chapters = new LegadoService(store).toc(src, info);
                        }
                        onlineLib.saveChapters(id, chapters);
                    }
                    onlineLib.setChapterTotal(id, chapters.size());
                    cachedBook = b;
                    cachedChapters = chapters;
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(BookDetailActivity.this, "失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                if (action == 0) {
                    Intent i = new Intent(BookDetailActivity.this, ReaderActivity.class);
                    i.putExtra("onlineId", id);
                    i.putExtra("title", title);
                    if (jumpChapter >= 0) i.putExtra("chapter", jumpChapter);
                    startActivity(i);
                } else if (action == 1) {
                    // 「下载」= 缓存前 30 章，走统一后台缓存（进度/取消/后台/完成提示）
                    int n = Math.min(30, cachedChapters.size());
                    if (CacheManager.start(BookDetailActivity.this, title, onlineLib,
                            cachedBook, cachedChapters, 0, n, new Runnable() {
                                @Override public void run() {
                                    if (!isFinishing()) finish();
                                }
                            })) {
                        CacheManager.showProgressDialog(BookDetailActivity.this);
                    }
                } else {
                    Toast.makeText(BookDetailActivity.this, "已加入书架", Toast.LENGTH_SHORT).show();
                    finish();
                }
            }
        }.execute();
    }

    private static String safe(String name) {
        return name == null ? "book" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
