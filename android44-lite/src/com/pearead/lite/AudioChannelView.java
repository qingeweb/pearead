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
 * 听书频道视图（对齐主程序听书频道）：番茄有声书分类流 / 搜索 / 分页。
 * 既可由首页 BookStoreView 当页内嵌切换，也可由 AudioChannelActivity 独立承载。
 * 书卡显示书名、主播与封面；点击进播放器，不自动加入书架。
 * 手动加入书架写入 MediaStore（s|audio|），与主程序双向同步。
 */
final class AudioChannelView extends LinearLayout {

    private static final String[] CATEGORIES = {
            "有声", "悬疑灵异", "言情", "历史", "玄幻脑洞", "都市日常", "相声评书", "人物传记", "科幻", "年代"
    };

    private final Activity act;
    private final MediaStore mediaStore;
    private final CoverLoader coverLoader;
    private final List<FanqieApi.Book> books = new ArrayList<FanqieApi.Book>();
    private final TextView[] chips = new TextView[CATEGORIES.length];
    private int categoryIndex = 0;
    private int offset = 0;
    private boolean loading = false;
    private boolean hasMore = true;
    private String keyword = "";
    private String sessionId = "";
    private String nextOffset = "";

    private TextView statusView;
    private GridView grid;
    private BookAdapter adapter;
    private boolean expanded = false;
    private boolean detached = false;
    private int gen = 0;

    AudioChannelView(Activity act) {
        super(act);
        this.act = act;
        this.mediaStore = new MediaStore(act);
        this.coverLoader = CoverLoader.get(act);

        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(Theme.BG[0]);

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        final EditText search = new EditText(act);
        search.setHint("搜索有声书 / 主播");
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

        LinearLayout chipRow = new LinearLayout(act);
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
        tools.addView(pill("听书书架", new View.OnClickListener() {
            @Override public void onClick(View v) { showShelf(); }
        }));
        tools.addView(pill("朗读本地书", new View.OnClickListener() {
            @Override public void onClick(View v) {
                act.startActivity(new Intent(act, TtsListenActivity.class));
            }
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
                openAudio(books.get(pos));
            }
        });
        addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        InkUI.applyFont(this);
        reload(true);
    }

    /** 内嵌首页 ScrollView 时撑开全部行；独立 Activity 时自身占满剩余高度。 */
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

    /** 首页滚到底时由外层触发续拉下一页。 */
    void loadMore() { reload(false); }

    /** 离开听书频道时调用：作废旧请求，保留已加载列表便于切回秒显。 */
    void onDetach() {
        detached = true;
        gen++;
        loading = false;
    }

    /** 切回听书频道时调用：恢复加载并按需补首屏。 */
    void onAttach() {
        detached = false;
        if (books.isEmpty()) reload(true);
    }

    /** 再点首页时刷新听书列表。 */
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

    private void reload(final boolean reset) {
        if (loading || detached) return;
        if (reset) {
            offset = 0; hasMore = true; books.clear();
            sessionId = ""; nextOffset = "";
            adapter.notifyDataSetChanged();
            grid.setSelection(0);
            updateGridLayout();
        }
        if (!hasMore) return;
        loading = true;
        statusView.setText("加载中…");
        final int myGen = ++gen;
        final String cat = categoryIndex == 0 ? "" : CATEGORIES[categoryIndex];
        final String q = keyword;
        final String off = nextOffset;
        final String sid = sessionId;
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    String curOff = off, curSid = sid;
                    List<FanqieApi.Book> found = new ArrayList<FanqieApi.Book>();
                    for (int round = 0; round < 3; round++) {
                        FanqieCore.Feed feed = FanqieCore.homeTab(5,
                                curOff.length() > 0 ? Integer.parseInt(curOff) : 0,
                                curSid, 4);
                        curSid = feed.sessionId;
                        curOff = feed.nextOffset;
                        for (FanqieApi.Book b : feed.books) {
                            if (cat.length() > 0 && b.category.indexOf(cat) < 0
                                    && b.title.indexOf(cat) < 0) continue;
                            if (q.length() > 0 && b.title.indexOf(q) < 0
                                    && b.author.indexOf(q) < 0 && b.category.indexOf(q) < 0) continue;
                            found.add(b);
                        }
                        if (found.size() >= 12 || !feed.hasMore || feed.books.isEmpty()
                                || curOff.length() == 0) break;
                    }
                    return new Result(found, curSid, curOff);
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                loading = false;
                if (detached || myGen != gen) return;
                if (r instanceof Throwable) {
                    statusView.setText("加载失败");
                    Toast.makeText(act, ((Throwable) r).getMessage(), Toast.LENGTH_SHORT).show();
                    return;
                }
                Result res = (Result) r;
                sessionId = res.sessionId;
                nextOffset = res.nextOffset;
                hasMore = res.list.size() > 0 && res.nextOffset.length() > 0;
                if (res.list.isEmpty()) hasMore = false;
                for (FanqieApi.Book b : res.list) {
                    boolean dup = false;
                    for (FanqieApi.Book old : books) if (old.id.equals(b.id)) { dup = true; break; }
                    if (!dup) books.add(b);
                }
                offset = books.size();
                statusView.setText(books.isEmpty() ? "无结果" : "已加载 " + books.size() + " 本");
                adapter.notifyDataSetChanged();
                updateGridLayout();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void openAudio(FanqieApi.Book b) {
        String mid = MediaStore.safeMediaId(MediaStore.KIND_AUDIO, b.id);
        Intent it = new Intent(act, AudioPlayerActivity.class);
        it.putExtra("mediaId", mid);
        it.putExtra("bookId", b.id);
        it.putExtra("title", b.title);
        it.putExtra("author", b.author);
        it.putExtra("cover", b.cover);
        it.putExtra("intro", b.intro);
        it.putExtra("audioItemId", b.firstChapterItemId);
        it.putExtra("official", "1");
        act.startActivity(it);
    }

    private void showShelf() {
        final List<MediaStore.Item> items = mediaStore.shelf(MediaStore.KIND_AUDIO);
        if (items.isEmpty()) {
            Toast.makeText(act, "听书书架为空，在播放页点「加书架」", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] names = new CharSequence[items.size()];
        for (int i = 0; i < items.size(); i++) {
            MediaStore.Item it = items.get(i);
            names[i] = it.title + " · 第" + (it.chapterIndex + 1) + "章";
        }
        new InkDialog(act)
                .setTitle("我的听书书架")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        MediaStore.Item it = items.get(which);
                        Intent intent = new Intent(act, AudioPlayerActivity.class);
                        intent.putExtra("mediaId", it.id);
                        intent.putExtra("bookId", it.id);
                        intent.putExtra("title", it.title);
                        intent.putExtra("author", it.author);
                        intent.putExtra("cover", it.cover);
                        intent.putExtra("intro", it.intro);
                        intent.putExtra("chapterIndex", it.chapterIndex);
                        intent.putExtra("audioItemId", it.chapterId);
                        if ("fanqie".equals(it.source)) intent.putExtra("official", "1");
                        act.startActivity(intent);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static final class Result {
        final List<FanqieApi.Book> list;
        final String sessionId, nextOffset;
        Result(List<FanqieApi.Book> l, String sid, String off) {
            list = l; sessionId = sid; nextOffset = off;
        }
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
                    "audio:" + b.cover, b.cover, b.title);
            return v;
        }
    }
}
