package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.AsyncTask;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 漫画频道视图（首页当页内嵌 / 独立 Activity 共用）。
 * 默认走番茄官方漫画流（bookmall/tab/v tab_type=9，与主程序一致），
 * 分类/搜索在官方流内筛选，官方流无结果时回退 Legado 漫画书源。
 * 点书直接打开阅读器，不自动入架；手动加书架写入 MediaStore（s|manga|）。
 */
final class ComicChannelView extends LinearLayout {

    private static final String[] CATEGORIES = {
            "全部", "热血", "恋爱", "玄幻", "都市", "悬疑", "古风", "科幻", "搞笑", "同人"
    };
    private static final String[] CATEGORY_WORDS = {
            "", "热血", "恋爱", "玄幻", "都市", "悬疑", "古风", "科幻", "搞笑", "同人"
    };

    private final Activity act;
    private final LegadoStore store;
    private final LegadoService service;
    private final MediaStore mediaStore;
    private final CoverLoader coverLoader;
    private final List<FanqieApi.Book> books = new ArrayList<FanqieApi.Book>();
    private final List<LegadoSource> sources = new ArrayList<LegadoSource>();
    private final List<FanqieApi.Book> official = new ArrayList<FanqieApi.Book>();
    private final TextView[] chips = new TextView[CATEGORIES.length];
    private int sourceIndex = 0;      // 0=番茄官方
    private int categoryIndex = 0;
    private int page = 1;
    private int loadRound = 0;
    private boolean loading = false;
    private boolean hasMore = true;
    private boolean officialFailed = false;
    private String keyword = "";
    private String sessionId = "";
    private String nextOffset = "";

    private TextView sourceBtn;
    private TextView statusView;
    private GridView grid;
    private BookAdapter adapter;
    private boolean expanded = false;
    private boolean detached = false;
    private int gen = 0;

    ComicChannelView(Activity act) {
        super(act);
        this.act = act;
        this.store = new LegadoStore(act);
        this.service = new LegadoService(store);
        this.mediaStore = new MediaStore(act);
        this.coverLoader = CoverLoader.get(act);
        sources.add(new LegadoSource()); // 索引 0：番茄官方
        sources.addAll(store.enabled());
        if (sources.size() == 1) sources.addAll(store.all());
        sources.get(0).name = "番茄漫画";

        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(Theme.BG[0]);

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        final EditText search = new EditText(act);
        search.setHint("搜索漫画");
        InkUI.edit(search);
        search.setSingleLine(true);
        bar.addView(search, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(pill("搜索", new View.OnClickListener() {
            @Override public void onClick(View v) {
                keyword = search.getText().toString().trim();
                categoryIndex = 0;
                updateChips();
                reload(true);
            }
        }));
        addView(bar);

        final LinearLayout chipRow = new LinearLayout(act);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(dp(10), 0, dp(10), dp(6));
        for (int i = 0; i < CATEGORIES.length; i++) {
            final int idx = i;
            TextView c = pill(CATEGORIES[i], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    categoryIndex = idx;
                    keyword = "";
                    search.setText("");
                    updateChips();
                    reload(true);
                }
            });
            chips[i] = c;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chipRow.addView(c, lp);
        }
        android.widget.HorizontalScrollView chipScroll =
                new android.widget.HorizontalScrollView(act);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.addView(chipRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(chipScroll);
        updateChips();

        LinearLayout tools = new LinearLayout(act);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(10), 0, dp(10), dp(6));
        sourceBtn = pill("书源", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSource(); }
        });
        tools.addView(sourceBtn);
        tools.addView(pill("漫画书架", new View.OnClickListener() {
            @Override public void onClick(View v) { showShelf(); }
        }));
        statusView = new TextView(act);
        InkUI.setSp(statusView, 12);
        statusView.setTextColor(Theme.TEXT[0]);
        statusView.setGravity(Gravity.RIGHT);
        tools.addView(statusView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addView(tools);

        grid = new GridView(act);
        grid.setNumColumns(InkUI.CoverGrid.columns(act));
        grid.setHorizontalSpacing(InkUI.CoverGrid.hSpace(act));
        grid.setVerticalSpacing(InkUI.CoverGrid.vSpace(act));
        grid.setPadding(InkUI.CoverGrid.sidePadding(act), dp(4),
                InkUI.CoverGrid.sidePadding(act), dp(10));
        grid.setSelector(android.R.color.transparent);
        grid.setFocusable(false);
        grid.setFocusableInTouchMode(false);
        adapter = new BookAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> a, View v, int pos, long id) {
                if (pos >= books.size()) { reload(false); return; }
                if (sourceIndex == 0) openOfficial(books.get(pos));
                else openLegado(books.get(pos));
            }
        });
        addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        InkUI.applyFont(this);
        updateSourceLabel();
        reload(true);
    }

    void setExpanded(boolean on) {
        expanded = on;
        updateGridLayout();
    }

    private void updateGridLayout() {
        if (grid == null || adapter == null) return;
        if (expanded) {
            int cols = InkUI.CoverGrid.columns(act);
            int rows = (adapter.getCount() + cols - 1) / cols;
            int h = InkUI.CoverGrid.cellHeight(act) * Math.max(1, rows)
                    + InkUI.CoverGrid.vSpace(act) * Math.max(0, rows - 1);
            grid.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, h));
        } else {
            grid.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    void loadMore() { reload(false); }

    void onDetach() {
        detached = true;
        gen++;
        loading = false;
    }

    void onAttach() {
        detached = false;
        if (books.isEmpty()) reload(true);
    }

    void refresh() {
        detached = false;
        reload(true);
    }

    private void updateChips() {
        for (int i = 0; i < chips.length; i++) {
            boolean on = (i == categoryIndex);
            chips[i].setBackgroundDrawable(InkUI.pill(on));
            chips[i].setTag(on ? "keep_inverse" : null);
            chips[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
        }
    }

    private void chooseSource() {
        CharSequence[] names = new CharSequence[sources.size()];
        for (int i = 0; i < sources.size(); i++) names[i] = sources.get(i).name;
        new InkDialog(act)
                .setTitle("选择漫画书源")
                .setSingleChoiceItems(names, sourceIndex, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        sourceIndex = which;
                        d.dismiss();
                        updateSourceLabel();
                        reload(true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateSourceLabel() {
        String name = sources.isEmpty() ? "无书源" : sources.get(sourceIndex).name;
        sourceBtn.setText("书源：" + (name.length() > 8 ? name.substring(0, 8) : name));
    }

    private boolean matchesFilter(FanqieApi.Book b) {
        String word = CATEGORY_WORDS[categoryIndex];
        if (word.length() > 0 && b.category.indexOf(word) < 0 && b.title.indexOf(word) < 0) return false;
        if (keyword.length() > 0 && b.title.indexOf(keyword) < 0
                && b.author.indexOf(keyword) < 0 && b.category.indexOf(keyword) < 0) return false;
        return true;
    }

    private void reload(final boolean reset) {
        if (loading || detached || sources.isEmpty()) return;
        if (reset) {
            page = 1; loadRound = 0; hasMore = true; officialFailed = false;
            sessionId = ""; nextOffset = "";
            books.clear(); official.clear();
            adapter.notifyDataSetChanged();
            grid.setSelection(0);
            updateGridLayout();
        }
        if (!hasMore) return;
        loading = true;
        statusView.setText("加载中…");
        final int myGen = ++gen;
        final int srcIdx = sourceIndex;
        final int p = page;
        final String q = keyword.length() > 0 ? keyword
                : (categoryIndex == 0 ? "漫画" : CATEGORIES[categoryIndex]);
        final LegadoSource src = srcIdx > 0 && srcIdx < sources.size() ? sources.get(srcIdx) : null;
        final String off = nextOffset;
        final String sid = sessionId;
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    if (srcIdx == 0 && !officialFailed) {
                        // 官方流可能按 cell 分组，筛选后凑够一屏再返回；单核上最多连拉 3 页。
                        String curOff = off;
                        String curSid = sid;
                        List<FanqieApi.Book> found = new ArrayList<FanqieApi.Book>();
                        for (int round = 0; round < 3; round++) {
                            FanqieCore.Feed feed = FanqieCore.homeTab(9,
                                    curOff.length() > 0 ? Integer.parseInt(curOff) : 0,
                                    curSid, 8);
                            curSid = feed.sessionId;
                            curOff = feed.nextOffset;
                            for (FanqieApi.Book b : feed.books) {
                                if (!containsId(official, b.id)) official.add(b);
                                if (matchesFilter(b)) found.add(b);
                            }
                            if (found.size() >= 12 || !feed.hasMore || feed.books.isEmpty()
                                    || curOff.length() == 0) break;
                        }
                        return new OfficialResult(found, curSid, curOff,
                                curOff.length() > 0 && found.size() < 12);
                    }
                    if (src != null) return new LegadoResult(service.search(src, q, p));
                    return new IllegalStateException("无可用漫画书源");
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                loading = false;
                if (detached || myGen != gen) return;
                if (r instanceof Throwable) {
                    if (srcIdx == 0 && !officialFailed) {
                        officialFailed = true;
                        reload(true);
                        return;
                    }
                    if (!books.isEmpty()) hasMore = false;
                    statusView.setText("加载失败");
                    return;
                }
                int added = 0;
                if (r instanceof OfficialResult) {
                    OfficialResult res = (OfficialResult) r;
                    sessionId = res.sessionId;
                    nextOffset = res.nextOffset;
                    hasMore = res.hasMore;
                    for (FanqieApi.Book b : res.found) {
                        if (!containsId(books, b.id)) { books.add(b); added++; }
                    }
                    if (res.found.isEmpty()) hasMore = false;
                } else if (r instanceof LegadoResult) {
                    List<LegadoService.Book> got = ((LegadoResult) r).list;
                    for (LegadoService.Book b : got) {
                        FanqieApi.Book fb = new FanqieApi.Book();
                        fb.id = b.sourceKey + "|" + b.url + "|" + b.name;
                        fb.title = b.name;
                        fb.author = b.author;
                        fb.cover = b.coverUrl;
                        fb.category = "legado";
                        books.add(fb);
                        added++;
                    }
                    hasMore = got.size() >= 10;
                    page++;
                }
                if (added == 0 && !(r instanceof OfficialResult)) hasMore = false;
                statusView.setText(books.isEmpty()
                        ? (srcIdx == 0 ? "无结果" : "无结果") : "已加载 " + books.size() + " 本");
                adapter.notifyDataSetChanged();
                updateGridLayout();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private static boolean containsId(List<FanqieApi.Book> arr, String id) {
        for (FanqieApi.Book b : arr) if (b.id.equals(id)) return true;
        return false;
    }

    private void openOfficial(FanqieApi.Book b) {
        String mid = MediaStore.safeMediaId(MediaStore.KIND_MANGA, "fanqie|" + b.id);
        Intent it = new Intent(act, ComicReaderActivity.class);
        it.putExtra("fanqie", "1");
        it.putExtra("bookId", b.id);
        it.putExtra("title", b.title);
        it.putExtra("author", b.author);
        it.putExtra("cover", b.cover);
        it.putExtra("mediaId", mid);
        act.startActivity(it);
    }

    private void openLegado(FanqieApi.Book b) {
        String[] parts = b.id.split("\\|", 3);
        String sk = parts.length > 0 ? parts[0] : "";
        String url = parts.length > 1 ? parts[1] : "";
        String mid = MediaStore.safeMediaId(MediaStore.KIND_MANGA, b.id);
        Intent it = new Intent(act, ComicReaderActivity.class);
        it.putExtra("sourceKey", sk);
        it.putExtra("bid", sk);
        it.putExtra("url", url);
        it.putExtra("title", b.title);
        it.putExtra("author", b.author);
        it.putExtra("cover", b.cover);
        it.putExtra("mediaId", mid);
        act.startActivity(it);
    }

    private void showShelf() {
        final List<MediaStore.Item> items = mediaStore.shelf(MediaStore.KIND_MANGA);
        if (items.isEmpty()) {
            Toast.makeText(act, "漫画书架为空，在阅读页点「加书架」", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] names = new CharSequence[items.size()];
        for (int i = 0; i < items.size(); i++) {
            names[i] = items.get(i).title + " · 第" + (items.get(i).chapterIndex + 1) + "章";
        }
        new InkDialog(act)
                .setTitle("我的漫画书架")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        final MediaStore.Item it = items.get(which);
                        if ("fanqie".equals(it.source)) {
                            String bid = it.url;
                            if (bid.length() == 0) bid = it.id.replaceFirst("^fanqie\\|", "");
                            Intent intent = new Intent(act, ComicReaderActivity.class);
                            intent.putExtra("fanqie", "1");
                            intent.putExtra("bookId", bid);
                            intent.putExtra("title", it.title);
                            intent.putExtra("author", it.author);
                            intent.putExtra("cover", it.cover);
                            intent.putExtra("mediaId", it.id);
                            act.startActivity(intent);
                        } else if (it.source.length() == 0 || "legado".equals(it.source)) {
                            LegadoSource src = store.find(it.sourceKey);
                            if (src == null || it.url.length() == 0) {
                                Toast.makeText(act,
                                        "该书来自主程序同步，请到主程序阅读", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            Intent intent = new Intent(act, ComicReaderActivity.class);
                            intent.putExtra("sourceKey", it.sourceKey);
                            intent.putExtra("url", it.url);
                            intent.putExtra("title", it.title);
                            intent.putExtra("author", it.author);
                            intent.putExtra("cover", it.cover);
                            intent.putExtra("mediaId", it.id);
                            act.startActivity(intent);
                        } else {
                            Toast.makeText(act,
                                    "该书来自主程序同步，请到主程序阅读", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private TextView pill(String text, View.OnClickListener l) {
        TextView t = new TextView(act);
        t.setText(text);
        InkUI.setSp(t, 13);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setPadding(dp(10), dp(6), dp(10), dp(6));
        t.setSingleLine(true);
        t.setFocusable(false);
        t.setOnClickListener(l);
        return t;
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static final class OfficialResult {
        final List<FanqieApi.Book> found;
        final String sessionId, nextOffset;
        final boolean hasMore;
        OfficialResult(List<FanqieApi.Book> f, String sid, String off, boolean more) {
            found = f; sessionId = sid; nextOffset = off; hasMore = more;
        }
    }
    private static final class LegadoResult {
        final List<LegadoService.Book> list;
        LegadoResult(List<LegadoService.Book> l) { list = l == null ? new ArrayList<LegadoService.Book>() : l; }
    }

    private final class BookAdapter extends BaseAdapter {
        @Override public int getCount() { return books.size() + (hasMore ? 1 : 0); }
        @Override public Object getItem(int i) { return i < books.size() ? books.get(i) : null; }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View reuse, ViewGroup parent) {
            LinearLayout v = (LinearLayout) reuse;
            android.widget.FrameLayout coverBox;
            ImageView cover;
            TextView coverName;
            TextView title;
            TextView author;
            if (v == null) {
                v = new LinearLayout(act);
                v.setOrientation(LinearLayout.VERTICAL);
                coverBox = new android.widget.FrameLayout(act);
                coverBox.setId(0x7f100000);
                coverBox.setBackgroundDrawable(null);
                cover = new InkUI.CoverImageView(act);
                cover.setId(0x7f100001);
                cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
                coverBox.addView(cover, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                coverName = new TextView(act);
                coverName.setId(0x7f100004);
                coverName.setTextColor(Theme.TEXT[0]);
                coverName.setGravity(Gravity.CENTER);
                coverName.setMaxLines(6);
                coverName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                coverName.setPadding(dp(4), dp(4), dp(4), dp(4));
                coverBox.addView(coverName, new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                v.addView(coverBox);
                int cols = InkUI.CoverGrid.columns(act);
                title = new TextView(act);
                title.setId(0x7f100002);
                InkUI.setSp(title, cols >= 5 ? 12 : 13);
                title.setTextColor(Theme.TEXT[0]);
                title.setMaxLines(2);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                v.addView(title, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                author = new TextView(act);
                author.setId(0x7f100003);
                InkUI.setSp(author, cols >= 5 ? 10 : 11);
                author.setTextColor(Theme.TEXT[0]);
                author.setMaxLines(1);
                author.setEllipsize(android.text.TextUtils.TruncateAt.END);
                v.addView(author, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                coverBox = (android.widget.FrameLayout) v.findViewById(0x7f100000);
                cover = (ImageView) v.findViewById(0x7f100001);
                title = (TextView) v.findViewById(0x7f100002);
                author = (TextView) v.findViewById(0x7f100003);
                coverName = (TextView) v.findViewById(0x7f100004);
            }
            coverBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    InkUI.CoverGrid.coverHeight(act)));
            if (i >= books.size()) {
                cover.setImageBitmap(null);
                coverName.setVisibility(View.GONE);
                title.setGravity(Gravity.CENTER);
                title.setText("加载更多…");
                author.setText("");
                return v;
            }
            title.setGravity(Gravity.LEFT);
            coverName.setVisibility(View.VISIBLE);
            FanqieApi.Book b = books.get(i);
            title.setText(b.title);
            author.setText(b.author);
            InkUI.CoverGrid.bind(coverLoader, cover, coverName,
                    "comic:" + b.cover, b.cover, b.title);
            return v;
        }
    }
}
