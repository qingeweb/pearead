package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * lite版漫画阅读器（Android 4.4 纯 Java，墨水屏适配）。
 *
 * 功能与主程序 ComicReaderPage 对齐：6 种阅读模式（跟随全局/条漫/条漫留白/
 * 单页从左到右/单页从右到左/单页竖向）、目录、上下章、刷新本章、单图放大、
 * 手动加书架、章节与页码进度保存并同步、本章图片缓存。
 *
 * 低配约束：单线程下载 + 磁盘缓存 + 仅 2 张内存位图 + 屏宽采样解码，
 * 970MB 内存的单核 JDRead 上内存占用恒定。
 */
public class ComicReaderActivity extends Activity {

    private static final String[] MODE_NAMES = {
            "默认（跟随全局）", "条漫", "条漫（页间留白）",
            "单页（从左到右）", "单页（从右到左）", "单页（竖向）"
    };
    private static final String SP_MODES = "pearead_lite_comic_modes";
    private static final String KEY_DEFAULT_MODE = "default_mode";
    private static final String KEY_BOOK_MODE = "book_mode.";

    private LegadoStore store;
    private LegadoService service;
    private LegadoSource source;
    private LegadoService.Book book;
    private MediaStore mediaStore;
    private MediaStore.Item mediaItem;
    private String mediaId = "";
    private boolean fanqie = false;
    private String bookId = "";
    private final List<NetSource.Chapter> chapters = new ArrayList<NetSource.Chapter>();
    private final List<String> images = new ArrayList<String>();
    private int chapterIndex = 0;
    private int imageIndex = 0;
    private boolean loading = false;
    private int mode = 0;
    private int defaultMode = 1;

    private ImageView page;
    private TextView chapterName;
    private TextView pageInfo;
    private TextView emptyHint;
    private TextView shelfBtn;
    private TextView modeBtn;
    private ComicImageLoader imageLoader;
    private Dialog pd;
    private float downX, downY;
    private long downAt;

    private static final Pattern IMG_URL = Pattern.compile(
            "(?:https?:)?//[^\\s\"'<>,]+?\\.(?:jpg|jpeg|png|webp|gif)[^\\s\"'<>,]*",
            Pattern.CASE_INSENSITIVE);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LegadoStore(this);
        service = new LegadoService(store);
        fanqie = "1".equals(getIntent().getStringExtra("fanqie"));
        bookId = orEmpty(getIntent().getStringExtra("bookId"));
        source = fanqie ? null : store.find(getIntent().getStringExtra("sourceKey"));
        String bid = getIntent().getStringExtra("bid");
        if (source != null && bid != null && bid.length() > 0) {
            store.setVariableV1(source.key(), "bid", bid);
        }
        book = new LegadoService.Book();
        book.sourceKey = fanqie ? "fanqie" : (source == null ? "" : source.key());
        book.sourceName = fanqie ? "番茄漫画" : (source == null ? "" : source.name);
        book.url = fanqie ? bookId : orEmpty(getIntent().getStringExtra("url"));
        book.tocUrl = book.url;
        book.name = orEmpty(getIntent().getStringExtra("title"));
        book.author = orEmpty(getIntent().getStringExtra("author"));
        book.coverUrl = orEmpty(getIntent().getStringExtra("cover"));
        imageLoader = new ComicImageLoader(this, source == null ? "" : source.url);

        SharedPreferences mp = getSharedPreferences(SP_MODES, MODE_PRIVATE);
        defaultMode = mp.getInt(KEY_DEFAULT_MODE, 1);
        mediaId = orEmpty(getIntent().getStringExtra("mediaId"));
        if (mediaId.length() == 0) {
            mediaId = MediaStore.safeMediaId(MediaStore.KIND_MANGA,
                    book.sourceKey + "|" + book.url + "|" + book.name);
        }
        mediaStore = new MediaStore(this);
        mediaItem = mediaStore.ensure(MediaStore.KIND_MANGA, mediaId);
        mediaStore.putMeta(MediaStore.KIND_MANGA, mediaId, book.name,
                book.coverUrl, book.author, "", fanqie ? "fanqie" : "legado",
                book.sourceKey, book.url);
        int savedMode = mp.getInt(KEY_BOOK_MODE + mediaId, 0);
        mode = savedMode;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(10), dp(4));
        // 返回键与标题尺寸统一到其他页面（44dp 触控区 + 18sp 标题）
        ImageView back = new ImageView(this);
        back.setImageDrawable(NavIcons.get(NavIcons.BACK, false));
        back.setScaleType(ImageView.ScaleType.FIT_CENTER);
        back.setFocusable(false);
        back.setPadding(dp(4), dp(6), dp(6), dp(6));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView name = new TextView(this);
        name.setText(book.name);
        InkUI.setSp(name, 18);
        name.setTextColor(Theme.TEXT[0]);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shelfBtn = topBtn(mediaItem.inShelf ? "已在书架" : "加书架", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleShelf(); }
        });
        top.addView(shelfBtn);
        root.addView(top);

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(10), dp(2), dp(10), dp(6));
        modeBtn = topBtn("模式", new View.OnClickListener() {
            @Override public void onClick(View v) { showModePicker(false); }
        });
        tools.addView(modeBtn);
        tools.addView(topBtn("目录", new View.OnClickListener() {
            @Override public void onClick(View v) { showToc(); }
        }));
        tools.addView(topBtn("刷新", new View.OnClickListener() {
            @Override public void onClick(View v) { loadChapter(); }
        }));
        tools.addView(topBtn("放大", new View.OnClickListener() {
            @Override public void onClick(View v) { showImage(); }
        }));
        tools.addView(topBtn("设置", new View.OnClickListener() {
            @Override public void onClick(View v) { showSettings(); }
        }));
        root.addView(tools);

        chapterName = new TextView(this);
        chapterName.setGravity(Gravity.CENTER);
        InkUI.setSp(chapterName, 14);
        chapterName.setTextColor(Theme.TEXT[0]);
        chapterName.setPadding(dp(12), dp(2), dp(12), dp(6));
        root.addView(chapterName, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Theme.BG[0]);
        page = new ImageView(this);
        page.setScaleType(ImageView.ScaleType.FIT_CENTER);
        page.setAdjustViewBounds(false);
        stage.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyHint = new TextView(this);
        emptyHint.setGravity(Gravity.CENTER);
        InkUI.setSp(emptyHint, 15);
        emptyHint.setTextColor(Theme.TEXT[0]);
        emptyHint.setVisibility(View.GONE);
        stage.addView(emptyHint, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = e.getX(); downY = e.getY(); downAt = System.currentTimeMillis();
                } else if (e.getAction() == MotionEvent.ACTION_UP) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    long dt = System.currentTimeMillis() - downAt;
                    if (dt > 800) return false;
                    int m = effectiveMode();
                    if (m >= 3 && m <= 5) {
                        if (Math.abs(dx) > dp(35) || Math.abs(dy) > dp(35)) {
                            int dir;
                            if (m == 5) dir = dy < 0 ? 1 : -1;
                            else dir = dx < 0 ? 1 : -1;
                            if (m == 4) dir = -dir;
                            turn(dir);
                            return true;
                        }
                        turn(dx < 0 ? 1 : -1);
                        return true;
                    }
                    if (Math.abs(dy) > dp(35)) {
                        turn(dy < 0 ? 1 : -1);
                        return true;
                    }
                    if (Math.abs(dx) > dp(35)) {
                        turn(dx < 0 ? 1 : -1);
                        return true;
                    }
                    turn(1);
                    return true;
                }
                return false;
            }
        });
        root.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(8), dp(6), dp(8), dp(10));
        bottom.addView(navBtn("上一章", new View.OnClickListener() {
            @Override public void onClick(View v) { changeChapter(chapterIndex - 1); }
        }));
        bottom.addView(navBtn("上一页", new View.OnClickListener() {
            @Override public void onClick(View v) { turn(-1); }
        }), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pageInfo = new TextView(this);
        pageInfo.setGravity(Gravity.CENTER);
        InkUI.setSp(pageInfo, 13);
        pageInfo.setTextColor(Theme.TEXT[0]);
        pageInfo.setPadding(dp(4), 0, dp(4), 0);
        bottom.addView(pageInfo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
        bottom.addView(navBtn("下一页", new View.OnClickListener() {
            @Override public void onClick(View v) { turn(1); }
        }), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bottom.addView(navBtn("下一章", new View.OnClickListener() {
            @Override public void onClick(View v) { changeChapter(chapterIndex + 1); }
        }));
        root.addView(bottom);

        setContentView(root);
        InkUI.apply(this);
        updateModeLabel();
        loadToc();
    }

    private int effectiveMode() {
        return mode == 0 ? defaultMode : mode;
    }

    private void updateModeLabel() {
        modeBtn.setText("模式：" + MODE_NAMES[effectiveMode()].replace("（跟随全局）", "")
                .replace("（页间留白）", "·留白").replace("（从左到右）", "→")
                .replace("（从右到左）", "←").replace("（竖向）", "↕"));
    }

    private TextView topBtn(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        InkUI.setSp(t, 14);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setGravity(Gravity.CENTER);
        t.setMinimumHeight(dp(40));
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        t.setFocusable(false);
        t.setOnClickListener(l);
        return t;
    }

    private TextView navBtn(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        InkUI.setSp(t, 13);
        t.setTextColor(Theme.TEXT[0]);
        t.setBackgroundDrawable(InkUI.outlinePill());
        t.setPadding(dp(8), dp(6), dp(8), dp(6));
        t.setFocusable(false);
        t.setOnClickListener(l);
        return t;
    }

    private void toggleShelf() {
        boolean next = !mediaItem.inShelf;
        mediaStore.setInShelf(MediaStore.KIND_MANGA, mediaId, next);
        mediaItem.inShelf = next;
        shelfBtn.setText(next ? "已在书架" : "加书架");
        Toast.makeText(this, next ? "已加入书架" : "已移出书架", Toast.LENGTH_SHORT).show();
    }

    private void showModePicker(final boolean asDefault) {
        CharSequence[] labels = new CharSequence[MODE_NAMES.length];
        for (int i = 0; i < MODE_NAMES.length; i++) labels[i] = MODE_NAMES[i];
        final int selected = asDefault ? defaultMode : mode;
        new InkDialog(this)
                .setTitle(asDefault ? "默认阅读模式" : "本漫画阅读模式")
                .setSingleChoiceItems(labels, selected, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        SharedPreferences.Editor ed = getSharedPreferences(SP_MODES, MODE_PRIVATE).edit();
                        if (asDefault) {
                            defaultMode = which;
                            ed.putInt(KEY_DEFAULT_MODE, which);
                        } else {
                            mode = which;
                            ed.putInt(KEY_BOOK_MODE + mediaId, which);
                        }
                        ed.apply();
                        updateModeLabel();
                        renderImage();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSettings() {
        String[] items = {"默认阅读模式", "缓存本章图片", "清除本章缓存"};
        new InkDialog(this)
                .setTitle("阅读设置")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) showModePicker(true);
                        else if (which == 1) cacheChapter(true);
                        else cacheChapter(false);
                    }
                })
                .show();
    }

    private void cacheChapter(final boolean download) {
        if (images.isEmpty()) { Toast.makeText(this, "本章暂无图片", Toast.LENGTH_SHORT).show(); return; }
        final String title = chapters.isEmpty() ? "" : chapters.get(chapterIndex).title;
        pd = InkProgress.show(this, "", download ? "缓存本章图片…" : "清除本章缓存…", true, false);
        new AsyncTask<Void, Void, Integer>() {
            @Override protected Integer doInBackground(Void... v) {
                int n = 0;
                for (String u : images) {
                    if (download) {
                        if (imageLoader.cacheFile(u).exists()) n++;
                        else if (imageLoader.download(u)) n++;
                    } else {
                        File f = imageLoader.cacheFile(u);
                        if (f.exists() && f.delete()) n++;
                    }
                }
                return n;
            }
            @Override protected void onPostExecute(Integer n) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                Toast.makeText(ComicReaderActivity.this,
                        title + " · " + (download ? "已缓存 " : "已清除 ") + n + " 张",
                        Toast.LENGTH_SHORT).show();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void loadToc() {
        pd = InkProgress.show(this, "", "读取漫画目录…", true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    List<NetSource.Chapter> got;
                    if (fanqie) {
                        List<FanqieApi.Chapter> off = FanqieCore.directory(bookId);
                        got = new ArrayList<NetSource.Chapter>();
                        for (FanqieApi.Chapter c : off) {
                            NetSource.Chapter nc = new NetSource.Chapter();
                            nc.title = c.title;
                            nc.url = c.id;
                            nc.id = c.id;
                            nc.order = got.size();
                            got.add(nc);
                        }
                    } else {
                        if (source == null) return new IllegalStateException("请先导入并启用漫画书源");
                        try { service.fillBookInfo(source, book); } catch (Exception ignored) {}
                        got = service.toc(source, book);
                    }
                    return got == null || got.isEmpty()
                            ? new IllegalStateException("该书源没有目录，可能不是漫画源") : got;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                if (r instanceof Throwable) {
                    Toast.makeText(ComicReaderActivity.this,
                            "目录加载失败：" + ((Throwable) r).getMessage(),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                @SuppressWarnings("unchecked")
                List<NetSource.Chapter> got = (List<NetSource.Chapter>) r;
                chapters.clear();
                chapters.addAll(got);
                MediaStore.Item saved = mediaStore.get(MediaStore.KIND_MANGA, mediaId);
                chapterIndex = saved != null && saved.chapterIndex >= 0
                        && saved.chapterIndex < chapters.size() ? saved.chapterIndex : 0;
                imageIndex = saved != null && saved.position > 0 ? (int) saved.position : 0;
                loadChapter();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void changeChapter(int target) {
        if (target < 0 || target >= chapters.size() || loading) return;
        chapterIndex = target;
        loadChapter();
    }

    private void loadChapter() {
        if (chapterIndex < 0 || chapterIndex >= chapters.size()) return;
        final NetSource.Chapter ch = chapters.get(chapterIndex);
        chapterName.setText(ch.title);
        images.clear();
        imageIndex = 0;
        page.setImageBitmap(null);
        emptyHint.setVisibility(View.GONE);
        loading = true;
        pd = InkProgress.show(this, "", "加载漫画图片…", true, false);
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... v) {
                try {
                    if (fanqie) {
                        List<String> urls = FanqieCore.comicMaterials(bookId);
                        for (String u : urls) if (!images.contains(u)) images.add(u);
                        if (images.isEmpty()) throw new IllegalStateException("番茄漫画素材为空");
                    } else {
                        String text = service.content(source, book, ch);
                        Matcher m = IMG_URL.matcher(text == null ? "" : text);
                        while (m.find()) {
                            String u = m.group();
                            if (u.startsWith("//")) u = "https:" + u;
                            if (!images.contains(u)) images.add(u);
                        }
                    }
                    return null;
                } catch (Exception e) { return e; }
            }
            @Override protected void onPostExecute(Object r) {
                if (pd != null && pd.isShowing()) pd.dismiss();
                loading = false;
                if (r instanceof Throwable) {
                    Toast.makeText(ComicReaderActivity.this,
                            "图片列表加载失败：" + ((Throwable) r).getMessage(),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                if (images.isEmpty()) {
                    emptyHint.setText("该书源没有返回漫画图片\n请换一个漫画书源");
                    emptyHint.setVisibility(View.VISIBLE);
                    pageInfo.setText("第 " + (chapterIndex + 1) + "/" + chapters.size() + " 章");
                    return;
                }
                MediaStore.Item saved = mediaStore.get(MediaStore.KIND_MANGA, mediaId);
                imageIndex = (saved != null && saved.chapterIndex == chapterIndex
                        && saved.position >= 0) ? (int) saved.position : 0;
                if (imageIndex >= images.size()) imageIndex = 0;
                renderImage();
                saveProgress();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void renderImage() {
        if (images.isEmpty()) return;
        int m = effectiveMode();
        page.setPadding(0, m == 2 ? dp(8) : 0, 0, m == 2 ? dp(8) : 0);
        pageInfo.setText("第 " + (chapterIndex + 1) + "/" + chapters.size() + " 章 · "
                + (imageIndex + 1) + "/" + images.size() + " 页");
        imageLoader.load(page, images.get(imageIndex), new ComicImageLoader.Callback() {
            @Override public void onBitmap(final Bitmap b) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (b == null) {
                            emptyHint.setText("本页图片加载失败，点屏幕重试/翻页");
                            emptyHint.setVisibility(View.VISIBLE);
                        } else {
                            emptyHint.setVisibility(View.GONE);
                            page.setImageBitmap(b);
                        }
                    }
                });
            }
        });
    }

    private void saveProgress() {
        if (chapters.isEmpty() || images.isEmpty()) return;
        double prog = (chapterIndex + (double) (imageIndex + 1) / images.size()) / chapters.size();
        if (prog > 1) prog = 1;
        mediaStore.saveProgress(MediaStore.KIND_MANGA, mediaId, chapterIndex,
                chapters.get(chapterIndex).id, chapters.get(chapterIndex).title,
                chapters.size(), imageIndex, prog, "comic-page");
        mediaItem = mediaStore.get(MediaStore.KIND_MANGA, mediaId);
    }

    private void turn(int delta) {
        if (loading) return;
        if (images.isEmpty()) {
            int target = chapterIndex + (delta > 0 ? 1 : -1);
            if (target >= 0 && target < chapters.size()) changeChapter(target);
            else Toast.makeText(this, "没有更多章节了", Toast.LENGTH_SHORT).show();
            return;
        }
        int next = imageIndex + delta;
        if (next < 0) {
            if (chapterIndex > 0) {
                chapterIndex--;
                loadChapter();
            } else Toast.makeText(this, "已经是第一页", Toast.LENGTH_SHORT).show();
            return;
        }
        if (next >= images.size()) {
            if (chapterIndex + 1 < chapters.size()) changeChapter(chapterIndex + 1);
            else Toast.makeText(this, "已经是最后一页", Toast.LENGTH_SHORT).show();
            return;
        }
        imageIndex = next;
        renderImage();
        saveProgress();
    }

    private void showToc() {
        if (chapters.isEmpty()) {
            Toast.makeText(this, "目录还没加载好", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] names = new CharSequence[chapters.size()];
        for (int i = 0; i < chapters.size(); i++) {
            names[i] = (i + 1) + ". " + chapters.get(i).title;
        }
        new InkDialog(this)
                .setTitle("目录")
                .setSingleChoiceItems(names, chapterIndex, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        changeChapter(which);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showImage() {
        if (images.isEmpty() || imageIndex >= images.size()) {
            Toast.makeText(this, "本页暂无图片", Toast.LENGTH_SHORT).show();
            return;
        }
        final ImageView big = new ImageView(this);
        big.setScaleType(ImageView.ScaleType.FIT_CENTER);
        big.setBackgroundColor(Theme.BG[0]);
        imageLoader.loadPreview(big, images.get(imageIndex));
        new InkDialog(this)
                .setView(big)
                .setPositiveButton("关闭", null)
                .show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { turn(1); return true; }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) { turn(-1); return true; }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        saveProgress();
        if (imageLoader != null) imageLoader.destroy();
        super.onDestroy();
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }
    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    /** 单线程图片下载 + 磁盘缓存 + 2 张位图内存缓存，按屏宽采样解码。 */
    private static final class ComicImageLoader {
        interface Callback { void onBitmap(Bitmap b); }

        private final File dir;
        private final int screenW;
        private final String referer;
        private final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        private final Bitmap[] memory = new Bitmap[2];
        private final String[] keys = new String[2];
        private int slot = 0;

        ComicImageLoader(Activity act, String sourceUrl) {
            File sd = android.os.Environment.getExternalStorageDirectory();
            dir = new File(sd, "Books/.pearead_lite/comics");
            if (!dir.exists()) dir.mkdirs();
            screenW = act.getResources().getDisplayMetrics().widthPixels;
            String ref = "";
            try {
                URL u = new URL(sourceUrl);
                ref = u.getProtocol() + "://" + u.getHost() + "/";
            } catch (Exception ignored) {}
            referer = ref;
        }

        File cacheFile(String url) {
            return new File(dir, Crdt.sha256Hex(Crdt.utf8(url)) + ".img");
        }

        void load(final ImageView view, final String url, final Callback cb) {
            final String key = Crdt.sha256Hex(Crdt.utf8(url));
            view.setTag(key);
            for (int i = 0; i < memory.length; i++) {
                if (key.equals(keys[i]) && memory[i] != null && !memory[i].isRecycled()) {
                    view.setImageBitmap(memory[i]);
                    if (cb != null) cb.onBitmap(memory[i]);
                    return;
                }
            }
            view.setImageBitmap(null);
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        File f = new File(dir, key + ".img");
                        byte[] bytes = null;
                        if (f.exists() && f.length() < 4 * 1024 * 1024L) {
                            bytes = readAll(new java.io.FileInputStream(f));
                        } else {
                            bytes = downloadBytes(url, f);
                        }
                        final Bitmap b = decode(bytes);
                        if (b != null) {
                            synchronized (ComicImageLoader.this) {
                                if (memory[slot] != null) memory[slot].recycle();
                                memory[slot] = b;
                                keys[slot] = key;
                                slot = (slot + 1) % memory.length;
                            }
                        }
                        if (cb != null) cb.onBitmap(b);
                    } catch (Throwable t) {
                        if (cb != null) cb.onBitmap(null);
                    }
                }
            });
        }

        /** 放大预览：独立解码，不占用 2 张阅读缓存，避免回收当前页位图。 */
        void loadPreview(final ImageView view, final String url) {
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        File f = cacheFile(url);
                        byte[] bytes = (f.exists() && f.length() < 4 * 1024 * 1024L)
                                ? readAll(new java.io.FileInputStream(f)) : downloadBytes(url, f);
                        final Bitmap b = decode(bytes);
                        if (b != null) view.post(new Runnable() {
                            @Override public void run() { view.setImageBitmap(b); }
                        });
                    } catch (Throwable ignored) {}
                }
            });
        }

        boolean download(String url) {
            try {
                byte[] bytes = downloadBytes(url, cacheFile(url));
                return decode(bytes) != null;
            } catch (Throwable t) { return false; }
        }

        private byte[] downloadBytes(String url, File f) throws Exception {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.SSLSocketFactory factory = Tls.modernSslFactory();
                if (factory != null) ((javax.net.ssl.HttpsURLConnection) c).setSSLSocketFactory(factory);
            }
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", LegadoHttp.UA);
            if (referer.length() > 0) c.setRequestProperty("Referer", referer);
            c.connect();
            int len = c.getContentLength();
            if (len > 4 * 1024 * 1024) { c.disconnect(); throw new IllegalStateException("图片过大"); }
            InputStream in = c.getInputStream();
            byte[] bytes = readAll(in);
            in.close();
            c.disconnect();
            FileOutputStream out = new FileOutputStream(f);
            try { out.write(bytes); } finally { out.close(); }
            return bytes;
        }

        private Bitmap decode(byte[] bytes) {
            if (bytes == null || bytes.length == 0) return null;
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, probe);
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;
            int sample = Math.max(1, probe.outWidth / Math.max(1, screenW));
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPurgeable = true;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        }

        private static byte[] readAll(InputStream in) throws Exception {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toByteArray();
        }

        void destroy() {
            pool.shutdownNow();
            for (int i = 0; i < memory.length; i++) {
                if (memory[i] != null && !memory[i].isRecycled()) memory[i].recycle();
                memory[i] = null;
            }
        }
    }
}
