package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 阅读页：本地 TXT 与在线章节共用一套 Canvas 排版、菜单、目录和进度。 */
public class ReaderActivity extends Activity {

    private PageView pageView;
    private FrameLayout readerRoot;
    private LinearLayout menu;
    private TextView topChapterView;  // 顶栏章节名（左）
    private TextView topBookView;     // 顶栏书名（右）
    private Prefs prefs;
    private Annotations annotations;
    private int pendingBookmarkPage = -1;
    private OnlineLibrary onlineLib;
    private OnlineLibrary.OnlineBook onlineBook;
    private Button shelfMenuBtn;

    private String bookPath = "";
    private String bookTitle = "";
    private String onlineId = "";
    private boolean onlineMode = false;

    private String fullText = "";
    private String chapterTitle = "";
    private String fillSource = "";   // 本章补全来源书源名（页脚显示）
    private Paginator.Result pagination;
    private List<NetSource.Chapter> chapters = new ArrayList<NetSource.Chapter>();
    private int chapterIndex = 0;
    private int pageIndex = 0;
    private int turnCount = 0;
    private boolean loadingChapter = false;
    // 往前翻页跨到上一章时，落到上一章最后一页（而不是章首），与阅读连续性一致。
    private boolean pendingPrevChapterAtEnd = false;
    // 跨设备同步来的章内文字偏移：打开章节后按它定位到具体阅读位置。
    private long pendingTextOffset = -1;

    private String pendingImportAnchor = null;
    private double pendingImportRatio = -1;

    private final Handler handler = new Handler();
    private boolean autoReading = false;
    // 阅读计时（对齐主程序 _settleReadTime）：翻页才计时；距上次翻页超过 60 秒只结算 60 秒，
    // 挂机不翻页不无限累加。每次真实翻页结算一次并重置起点。
    private static final long MAX_IDLE_READ_MS = 60_000L;
    private long lastTurnMs = 0;
    private final Runnable autoReadTick = new Runnable() {
        @Override public void run() {
            if (!autoReading) return;
            int seconds = prefs.autoReadSeconds();
            if (seconds <= 0) { autoReading = false; return; }
            nextPage();
            handler.postDelayed(this, seconds * 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        annotations = new Annotations(this);
        onlineLib = new OnlineLibrary(this);

        onlineId = getIntent().getStringExtra("onlineId") == null
                ? "" : getIntent().getStringExtra("onlineId");
        onlineMode = onlineId.length() > 0;
        bookPath = getIntent().getStringExtra("path") == null
                ? "" : getIntent().getStringExtra("path");
        bookTitle = getIntent().getStringExtra("title") == null
                ? "" : getIntent().getStringExtra("title");
        if (bookTitle.length() == 0) {
            bookTitle = onlineMode ? "在线书" : new File(bookPath).getName();
        }

        pageView = new PageView(this);
        pageView.setTapListener(new PageView.TapListener() {
            @Override public void onZone(int action) { handleZone(action); }
        });
        applyStyle();

        menu = buildMenu();
        readerRoot = new FrameLayout(this);
        readerRoot.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
        readerRoot.addView(pageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        readerRoot.addView(menu, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));
        setContentView(readerRoot);
        InkUI.apply(this);

        // 顶部工具栏：左「返回图标 + 章节名」，右「书名 + 菜单图标」。
        // 凹屏设备：整体上移留白（topMargin），返回键加大到 44dp 触控区；章节名/书名放大。
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
        topBar.setPadding(dp(10), dp(6), dp(10), dp(6));

        // 返回图标（章节名左侧）——放大到 44dp 触控区，凹屏好点
        ImageView backBtn = new ImageView(this);
        int iconSz = dp(30);
        backBtn.setImageDrawable(NavIcons.get(NavIcons.BACK, false));
        backBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        backBtn.setFocusable(false);
        backBtn.setPadding(dp(8), dp(7), dp(12), dp(7));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        topBar.addView(backBtn, new LinearLayout.LayoutParams(
                dp(48), dp(48)));

        // 章节名（最左侧文字，紧跟返回图标）
        topChapterView = new TextView(this);
        InkUI.setSp(topChapterView, 18);
        topChapterView.setTextColor(Theme.TEXT[0]);
        topChapterView.setSingleLine(true);
        topChapterView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        topChapterView.setText("");
        topBar.addView(topChapterView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 书名（最右侧文字）
        topBookView = new TextView(this);
        InkUI.setSp(topBookView, 17);
        topBookView.setTextColor(Theme.TEXT[0]);
        topBookView.setSingleLine(true);
        topBookView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        topBookView.setGravity(android.view.Gravity.RIGHT);
        topBookView.setText(bookTitle);
        topBar.addView(topBookView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 菜单图标（最右）
        ImageView menuBtn = new ImageView(this);
        menuBtn.setImageDrawable(NavIcons.get(NavIcons.MENU, false));
        menuBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
        menuBtn.setFocusable(false);
        menuBtn.setPadding(dp(10), dp(7), dp(6), dp(7));
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleMenu(); }
        });
        topBar.addView(menuBtn, new LinearLayout.LayoutParams(
                dp(48), dp(48)));

        // 顶栏尽量贴顶（凹屏设备也留极小空白即可）：上移，减少顶部大片留白。
        FrameLayout.LayoutParams tbp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        tbp.topMargin = dp(4);
        readerRoot.addView(topBar, tbp);

        pageView.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN) {
                            pageView.getViewTreeObserver().removeGlobalOnLayoutListener(this);
                        } else {
                            pageView.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        }
                        repaginate();
                    }
                });

        if (onlineMode) prepareOnline();
        else prepareLocal();
    }

    private LinearLayout buildMenu() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
        outer.setVisibility(View.GONE);
        outer.setPadding(8, 10, 8, 10);

        String[] labels = {"目录", "字体", "字号", "行距", "书签", "翻页", "缓存", "自动阅读", "排版设置", "听书", "加书架", "返回书架"};
        final int perRow = 5;
        int rows = (labels.length + perRow - 1) / perRow;
        for (int row = 0; row < rows; row++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < perRow; i++) {
                final int index = row * perRow + i;
                if (index >= labels.length) break;
                Button b = new Button(this);
                if (index == 10) shelfMenuBtn = b;
                b.setText(labels[index]);
                b.setTextSize(15);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { onMenuAction(index); }
                });
                line.addView(b, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            outer.addView(line, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return outer;
    }

    private int dp(float sp) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, sp,
                getResources().getDisplayMetrics()));
    }

    private void applyStyle() {
        int mh = dp(prefs.marginH()), mv = dp(prefs.marginV());
        // 顶栏上移后底部约 4+6+6+48=64dp；paddingTop 撑到顶栏底部，正文紧接其后，
        // PageView 内不再重复留 headerPx，避免顶栏到正文之间出现大块空白。
        int topPad = mv + dp(64);
        pageView.setPadding(mh, topPad, mh, mv);
        pageView.applyStyle(prefs.themeIndex(), prefs.textSize(), prefs.lineSpacing(),
                prefs.paragraphSpacing(), prefs.fontPath(), prefs.showHeader(),
                prefs.showFooter(), prefs.tapZones());
        if (menu != null) menu.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
        if (prefs.keepScreenOn()) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void prepareLocal() {
        fullText = BookStore.readText(new File(bookPath));
        pageIndex = prefs.progress(bookPath);
        String anchor = getIntent().getStringExtra("importChapterTitle");
        int importChapter = getIntent().getIntExtra("importChapter", -1);
        int importCount = getIntent().getIntExtra("importChapterCount", -1);
        double importProgress = getIntent().getDoubleExtra("importProgress", -1);
        if (anchor != null && anchor.length() > 0) pendingImportAnchor = anchor;
        if (importChapter >= 0 && importCount > 0) {
            pendingImportRatio = (importChapter + 0.5) / importCount;
            if (pendingImportRatio > 1) pendingImportRatio = 1;
        } else if (importProgress >= 0 && importProgress <= 1) {
            pendingImportRatio = importProgress;
        } else {
            // 无导入锚点时，用本地保存的文字偏移精确定位（跨设备同步写回后也走这里）。
            pendingTextOffset = prefs.textOffset(bookPath);
        }
    }

    private void prepareOnline() {
        onlineBook = onlineLib.get(onlineId);
        if (onlineBook == null) {
            Toast.makeText(this, "书籍不存在，请从书架重新打开", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        chapterIndex = onlineBook.chapterIndex;
        int jump = getIntent().getIntExtra("chapter", -1);
        if (jump >= 0) chapterIndex = jump;
        pageIndex = onlineBook.pageIndex;
        // 目录跳转不使用同步来的章内偏移；正常打开才按文字偏移精确定位。
        pendingTextOffset = jump >= 0 ? -1 : onlineBook.textOffset;
        chapters = onlineLib.loadChapters(onlineId);
        if (chapters.isEmpty()) {
            loadDirectory();
        } else {
            loadChapter(chapterIndex);
        }
    }

    private void loadDirectory() {
        final boolean legado = onlineBook.source != null
                && onlineBook.source.startsWith(OnlineLibrary.SOURCE_LEGADO);
        final android.app.Dialog pd = InkProgress.show(this, "加载目录",
                legado ? "连接 JS 书源…" : "连接番茄小说…", true, false);
        new AsyncTask<Void, Void, String>() {
            private List<NetSource.Chapter> fetched;
            @Override protected String doInBackground(Void... params) {
                try {
                    if (legado) {
                        String key = onlineBook.source.substring(OnlineLibrary.SOURCE_LEGADO.length());
                        LegadoStore store = new LegadoStore(ReaderActivity.this);
                        LegadoSource src = store.find(key);
                        if (src == null) return "书源已被删除";
                        LegadoService.Book b = new LegadoService.Book();
                        b.sourceKey = key;
                        b.sourceName = src.name;
                        b.url = onlineBook.bookId;
                        b.tocUrl = onlineBook.bookId;
                        b.name = onlineBook.title;
                        b.author = onlineBook.author;
                        fetched = new LegadoService(store).toc(src, b);
                    } else {
                        fetched = NetSource.fanqieDirectory(onlineBook.bookId, null);
                    }
                    if (fetched.isEmpty()) return "目录为空";
                    onlineLib.saveChapters(onlineId, fetched);
                    onlineLib.setChapterTotal(onlineId, fetched.size());
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                pd.dismiss();
                if (err != null) {
                    Toast.makeText(ReaderActivity.this, "目录加载失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                chapters = fetched;
                if (chapterIndex >= chapters.size()) chapterIndex = 0;
                loadChapter(chapterIndex);
            }
        }.execute();
    }

    private void loadChapter(final int index) {
        if (index < 0 || index >= chapters.size() || loadingChapter) return;
        loadingChapter = true;
        final NetSource.Chapter ch = chapters.get(index);
        final android.app.Dialog pd = InkProgress.show(this, "加载正文", ch.title, true, false);
        new AsyncTask<Void, Void, String>() {
            private String text;
            @Override protected String doInBackground(Void... params) {
                try {
                    text = onlineLib.getContent(onlineBook, ch);
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }
            @Override protected void onPostExecute(String err) {
                loadingChapter = false;
                pd.dismiss();
                if (err != null) {
                    pendingPrevChapterAtEnd = false;
                    Toast.makeText(ReaderActivity.this, "正文加载失败：" + err, Toast.LENGTH_LONG).show();
                    return;
                }
                chapterIndex = index;
                chapterTitle = ch.title;
                pageIndex = 0;
                fillSource = onlineMode ? onlineLib.getFillSource(onlineId, ch.id) : "";
                boolean isFanqie = !ch.url.contains("legado") && onlineBook != null
                        && onlineBook.source != null && onlineBook.source.equals(OnlineLibrary.SOURCE_FANQIE);
                boolean preview = isFanqie && onlineLib.isPreview(onlineId, ch.id);
                String body = text == null ? "" : text;
                if (preview) {
                    // 番茄付费墙：服务端仅提供试读片段，明确告知用户而非静默显示 1 页。
                    body = body + "\n\n【本章为试读片段】\n"
                         + "该章节受番茄小说版权保护，客户端仅能获取开头试读内容。"
                         + "完整章节请在番茄小说 App 内阅读。";
                }
                // 与主程序 withoutLeadingTitle 一致：章节名由页眉显示，正文不重复大标题。
                fullText = body;
                repaginate();
                saveProgress();
            }
        }.execute();
    }

    private void repaginate() {
        if (fullText == null || fullText.length() == 0) return;
        int width = pageView.contentWidth();
        int height = pageView.contentHeight();
        if (width <= 0 || height <= 0) return;
        pagination = Paginator.paginate(fullText, pageView.textPaint(), width, height,
                pageView.lineSpacing(), prefs.firstLineIndent(),
                pageView.paragraphSpacing(), prefs.justifyText());
        if (pagination.pages.isEmpty()) return;
        if (!onlineMode) pageIndex = resolveImportedPage();
        if (pendingBookmarkPage >= 0) {
            pageIndex = Math.min(pendingBookmarkPage, pagination.pages.size() - 1);
            pendingBookmarkPage = -1;
        }
        if (pageIndex >= pagination.pages.size()) pageIndex = pagination.pages.size() - 1;
        if (pageIndex < 0) pageIndex = 0;
        // 往前翻页跨到上一章：落到上一章最后一页，而不是章首。
        if (pendingPrevChapterAtEnd) {
            pageIndex = pagination.pages.size() - 1;
            pendingPrevChapterAtEnd = false;
        }
        // 跨设备同步来的章内文字偏移：按偏移定位到具体页（优先级高于本地页码）。
        if (pendingTextOffset >= 0) {
            int off = pendingTextOffset > Integer.MAX_VALUE
                    ? pagination.textLength : (int) pendingTextOffset;
            pageIndex = pagination.pageForSourceOffset(off);
            pendingTextOffset = -1;
        }
        render(0);
    }

    private int resolveImportedPage() {
        int total = pagination.pages.size();
        int target = pageIndex;
        boolean matched = false;
        if (pendingImportAnchor != null && pendingImportAnchor.length() > 0) {
            String anchor = pendingImportAnchor.trim();
            for (int p = 0; p < total; p++) {
                Paginator.Line[] lines = pagination.pages.get(p);
                StringBuilder b = new StringBuilder();
                for (Paginator.Line l : lines) b.append(l.text);
                if (b.indexOf(anchor) >= 0) { target = p; matched = true; break; }
            }
        }
        if (!matched && pendingImportRatio >= 0) target = (int) (pendingImportRatio * (total - 1));
        if (target != pageIndex || pendingImportAnchor != null || pendingImportRatio >= 0) {
            pendingImportAnchor = null;
            pendingImportRatio = -1;
            prefs.setProgress(bookPath, target);
        }
        return target;
    }

    private void render(int animation) {
        if (pagination == null || pagination.pages.isEmpty()) return;
        // 顶栏：章节名（左）、书名（右）
        if (topChapterView != null) {
            topChapterView.setText(chapterTitle == null ? "" : chapterTitle);
        }
        if (topBookView != null) {
            topBookView.setText(bookTitle);
        }
        Paginator.Line[] lines = pagination.pages.get(pageIndex);
        pageView.setContent(bookTitle, chapterTitle, lines, pageIndex,
                pagination.pages.size(), animation, fillSource);
    }

    private void nextPage() {
        if (pagination == null || pagination.pages.isEmpty()) return;
        if (pageIndex < pagination.pages.size() - 1) {
            settleReadTime();
            pageIndex++;
            saveProgress();
            render(prefs.pageTurn());
            einkTick();
        } else if (onlineMode && prefs.continuousReading() && chapterIndex + 1 < chapters.size()) {
            settleReadTime();
            loadChapter(chapterIndex + 1);
        } else {
            Toast.makeText(this, "已是最后一页", Toast.LENGTH_SHORT).show();
        }
    }

    private void prevPage() {
        if (pagination == null || pagination.pages.isEmpty()) return;
        if (pageIndex > 0) {
            settleReadTime();
            pageIndex--;
            saveProgress();
            render(prefs.pageTurn());
            einkTick();
        } else if (onlineMode && chapterIndex > 0) {
            settleReadTime();
            pendingPrevChapterAtEnd = true;
            loadChapter(chapterIndex - 1);
        } else {
            Toast.makeText(this, "已是第一页", Toast.LENGTH_SHORT).show();
        }
    }

    private void einkTick() {
        if (prefs.einkFollowSystem()) return;
        int interval = prefs.einkRefreshInterval();
        if (interval <= 0) return;
        turnCount++;
        if (turnCount % interval == 0) pageView.fullRefresh();
    }

    /**
     * 结算自上次翻页以来的阅读时长（主程序 legado 规则）：
     * elapsed 截断到 [0, 60s]，>=1 秒才记入；随后重置起点。
     * 只有真实翻页/退出才调用，挂机不翻页不会持续累加。
     */
    private void settleReadTime() {
        if (lastTurnMs <= 0) { lastTurnMs = System.currentTimeMillis(); return; }
        long elapsed = System.currentTimeMillis() - lastTurnMs;
        lastTurnMs = System.currentTimeMillis();
        if (elapsed < 1000L) return;
        if (elapsed > MAX_IDLE_READ_MS) elapsed = MAX_IDLE_READ_MS;
        int seconds = (int) (elapsed / 1000L);
        if (seconds <= 0) return;
        String hostId = hostBookIdForStats();
        if (hostId != null) prefs.addReadSeconds(hostId, seconds);
        else prefs.addReadSeconds(seconds);
    }

    private void saveProgress() {
        if (onlineMode && onlineBook != null) {
            int total = chapters.size() > 0 ? chapters.size() : onlineBook.chapterTotal;
            String id = chapterIndex < chapters.size() ? chapters.get(chapterIndex).id : "";
            long off = pagination != null ? pagination.sourceOffsetForPage(pageIndex) : -1;
            onlineLib.saveProgress(onlineId, chapterIndex, pageIndex, id, chapterTitle, total, off);
        } else if (bookPath.length() > 0) {
            prefs.setProgress(bookPath, pageIndex);
            long off = pagination != null ? pagination.sourceOffsetForPage(pageIndex) : -1;
            prefs.setTextOffset(bookPath, off);
        }
    }

    private void handleZone(int action) {
        switch (action) {
            case Prefs.ZONE_PREV: prevPage(); break;
            case Prefs.ZONE_NEXT: nextPage(); break;
            case Prefs.ZONE_MENU: toggleMenu(); break;
            case Prefs.ZONE_PREV_CH: if (onlineMode) loadChapter(chapterIndex - 1); break;
            case Prefs.ZONE_NEXT_CH: if (onlineMode) loadChapter(chapterIndex + 1); break;
            case Prefs.ZONE_TOC: showToc(); break;
            default: break;
        }
    }

    private void toggleMenu() {
        boolean show = menu.getVisibility() != View.VISIBLE;
        if (show && shelfMenuBtn != null) {
            shelfMenuBtn.setText(onlineBook != null && onlineBook.inShelf ? "移出书架" : "加书架");
        }
        menu.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (prefs.volumeKeyTurn()) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) { prevPage(); return true; }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { nextPage(); return true; }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && menu.getVisibility() == View.VISIBLE) {
            menu.setVisibility(View.GONE);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        saveProgress();
        settleReadTime(); // 结算最后一次翻页到退出的间隔（60 秒上限），挂机不整段累加
        lastTurnMs = 0;
        autoReading = false;
        handler.removeCallbacks(autoReadTick);
        super.onPause();
    }

    /** 主程序可移植 bookId：番茄书用纯数字 id；其余（legado/本地）返回 null 不导出。 */
    private String hostBookIdForStats() {
        if (onlineMode) {
            String id = onlineBook != null ? onlineBook.bookId : "";
            if (id == null || id.length() == 0) {
                id = SyncService.toHostBookId(onlineId); // fanqie:<数字> -> 数字
            }
            if (id != null && Prefs.portableId(id)) return id;
        }
        return null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastTurnMs = System.currentTimeMillis();
        applyStyle();
        repaginate();
    }

    private void onMenuAction(int index) {
        switch (index) {
            case 0: showToc(); break;
            case 1: showFontPicker(); break;
            case 2: showTextSize(); break;
            case 3: showLineSpacing(); break;
            case 4: showBookmarks(); break;
            case 5: showPageTurn(); break;
            case 6: showCacheMenu(); break;
            case 7: toggleAutoRead(); break;
            case 8: startActivity(new Intent(this, ReaderSettingsActivity.class)); break;
            case 9: openListenMode(); break;   // 听书（TTS 朗读当前章）
            case 10: toggleShelfFromReader(); break;
            case 11: finish(); break;
            default: break;
        }
    }

    /** 阅读页手动加书架 / 移出书架（在线书；阅读本身不自动入架）。 */
    private void toggleShelfFromReader() {
        if (!onlineMode || onlineBook == null) {
            Toast.makeText(this, "本机 TXT 已在书架中", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean next = !onlineBook.inShelf;
        onlineLib.setInShelf(onlineBook.id, next);
        onlineBook.inShelf = next;
        if (shelfMenuBtn != null) shelfMenuBtn.setText(next ? "移出书架" : "加书架");
        Toast.makeText(this, next ? "已加入书架" : "已移出书架", Toast.LENGTH_SHORT).show();
    }

    /** 听书：用系统 TTS 朗读当前章节正文（不重复请求网络）。 */
    private void openListenMode() {
        if (fullText == null || fullText.trim().length() == 0) {
            Toast.makeText(this, "本章正文尚未加载，请先打开阅读", Toast.LENGTH_SHORT).show();
            return;
        }
        ListenActivity.start(this, bookTitle, chapterTitle, fullText);
    }

    private void showToc() {
        if (onlineMode) {
            if (chapters.isEmpty()) { Toast.makeText(this, "目录尚未加载", Toast.LENGTH_SHORT).show(); return; }
            final String[] names = new String[chapters.size()];
            for (int i = 0; i < chapters.size(); i++) {
                NetSource.Chapter c = chapters.get(i);
                names[i] = (c.order > 0 ? c.order + ". " : "") + c.title;
            }
            // 用单选列表：AlertDialog 会自动把 checkedItem 滚动到可见区域并高亮当前章，
            // 比 show() 后再 setSelection 更可靠（列表布局未完成时 setSelection 会被忽略）。
            final int cur = Math.max(0, Math.min(chapterIndex, names.length - 1));
            new InkDialog(this).setTitle("目录（正序）")
                .setSingleChoiceItems(names, cur, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        loadChapter(which);
                        d.dismiss();
                    }
                }).show();
        } else {
            final List<Integer> offsets = new ArrayList<Integer>();
            final List<String> names = new ArrayList<String>();
            Matcher m = Pattern.compile("(?m)^\\s*(第[0-9一二三四五六七八九十百千零〇]+[章节回卷部].{0,40})$")
                    .matcher(fullText);
            while (m.find()) { offsets.add(m.start()); names.add(m.group(1).trim()); }
            if (names.isEmpty()) {
                Toast.makeText(this, "本机 TXT 未识别到章节标题", Toast.LENGTH_SHORT).show();
                return;
            }
            // 反推当前页在正文中的偏移，定位到当前所在章节并高亮。
            int curChapter = 0;
            if (pagination != null && pagination.pages.size() > 0 && fullText.length() > 0) {
                long curOffset = (long) Math.min(pageIndex, pagination.pages.size() - 1)
                        * fullText.length() / pagination.pages.size();
                for (int i = 0; i < offsets.size(); i++) {
                    if (offsets.get(i) <= curOffset) curChapter = i; else break;
                }
            }
            final int finalChapter = curChapter;
            new InkDialog(this).setTitle("目录")
                .setSingleChoiceItems(names.toArray(new String[names.size()]), finalChapter,
                    new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            int p = (int) ((long) offsets.get(which) * pagination.pages.size()
                                    / Math.max(1, fullText.length()));
                            pageIndex = Math.max(0, Math.min(pagination.pages.size() - 1, p));
                            saveProgress();
                            render(prefs.pageTurn());
                            d.dismiss();
                        }
                    }).show();
        }
    }

    private void showFontPicker() {
        final List<String[]> fonts = Prefs.fontFiles();
        String[] names = new String[fonts.size()];
        for (int i = 0; i < fonts.size(); i++) names[i] = fonts.get(i)[1];
        new InkDialog(this).setTitle("正文字体")
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    String path = fonts.get(which)[0];
                    if (path.length() > 0 && !new File(path).exists()) {
                        Toast.makeText(ReaderActivity.this, "字体不存在，已用系统默认", Toast.LENGTH_SHORT).show();
                        path = "";
                    }
                    prefs.setFontPath(path);
                    prefs.setFontName(fonts.get(which)[1]);
                    InkUI.resetFontCache(); // 全局字体立即生效
                    applyStyle();
                    repaginate();
                }
            }).show();
    }

    private void showTextSize() {
        new SizeStepper(this, "字号", prefs.textSize(), 5, 50,
                new SizeStepper.Listener() {
                    @Override public void onValue(int value) {
                        prefs.setTextSize(value);
                        applyStyle();
                        repaginate();
                    }
                }).show();
    }

    private void showLineSpacing() {
        final float[] values = {1.2f, 1.4f, 1.55f, 1.7f, 2.0f};
        String[] labels = {"紧凑", "标准", "默认 1.55", "宽松", "很宽松"};
        new InkDialog(this).setTitle("行距")
            .setItems(labels, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    prefs.setLineSpacing(values[which]);
                    applyStyle();
                    repaginate();
                }
            }).show();
    }

    private String bookKey() {
        return onlineMode ? onlineId : bookPath;
    }

    private void saveMark(final boolean highlight) {
        String excerpt = pageView.pageExcerpt();
        annotations.add(bookKey(), chapterTitle, chapterIndex, pageIndex, excerpt, highlight);
        Toast.makeText(this, highlight ? "已摘录本页文字" : "已添加书签", Toast.LENGTH_SHORT).show();
        menu.setVisibility(View.GONE);
    }

    private void showBookmarks() {
        final List<Annotations.Mark> marks = annotations.list(bookKey());
        String[] labels = new String[marks.size() + 2];
        labels[0] = "＋ 添加书签";
        labels[1] = "＋ 摘录本页文字";
        for (int i = 0; i < marks.size(); i++) {
            Annotations.Mark m = marks.get(i);
            labels[i + 2] = (m.highlight ? "摘录 " : "书签 ") + m.chapterTitle
                    + " · 第" + (m.page + 1) + "页"
                    + (m.note.isEmpty() ? "" : " · " + m.note);
        }
        new InkDialog(this).setTitle("书签与笔记")
            .setItems(labels, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which == 0) { saveMark(false); return; }
                    if (which == 1) { saveMark(true); return; }
                    final Annotations.Mark m = marks.get(which - 2);
                    showMarkActions(m);
                }
            }).setNegativeButton("关闭", null).show();
    }

    private void showMarkActions(final Annotations.Mark m) {
        String[] actions = {"跳转到此处", "编辑笔记", "删除"};
        new InkDialog(this).setTitle(m.chapterTitle + " · 第" + (m.page + 1) + "页")
            .setMessage(m.excerpt)
            .setItems(actions, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which == 0) jumpTo(m);
                    else if (which == 1) editNote(m);
                    else {
                        annotations.remove(bookKey(), Annotations.key(m.chapterTitle, m.chapter, m.page));
                        Toast.makeText(ReaderActivity.this, "已删除", Toast.LENGTH_SHORT).show();
                    }
                }
            }).show();
    }

    private void editNote(final Annotations.Mark m) {
        final EditText input = new EditText(this);
        input.setText(m.note);
        new InkDialog(this).setTitle("笔记")
            .setView(input)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    annotations.setNote(bookKey(),
                            Annotations.key(m.chapterTitle, m.chapter, m.page),
                            input.getText().toString());
                }
            }).setNegativeButton("取消", null).show();
    }

    private void jumpTo(Annotations.Mark m) {
        menu.setVisibility(View.GONE);
        if (onlineMode && m.chapter != chapterIndex && m.chapter >= 0 && m.chapter < chapters.size()) {
            pendingBookmarkPage = m.page;
            loadChapter(m.chapter);
        } else if (pagination != null && !pagination.pages.isEmpty()) {
            pageIndex = Math.min(m.page, pagination.pages.size() - 1);
            saveProgress();
            render(0);
        }
    }

    private void showPageTurn() {
        new InkDialog(this).setTitle("翻页动画")
            .setItems(Prefs.TURN_LABELS, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    prefs.setPageTurn(which);
                }
            }).show();
    }

    private void showCacheMenu() {
        if (!onlineMode || onlineBook == null) {
            Toast.makeText(this, "本机 TXT 已保存在本地", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = {"缓存后 20 章", "缓存全书", "导出合并 TXT 到书架", "清除已缓存章节"};
        new InkDialog(this).setTitle("章节缓存")
            .setItems(items, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which == 3) {
                        onlineLib.clearCache(onlineId);
                        Toast.makeText(ReaderActivity.this, "缓存已清除", Toast.LENGTH_SHORT).show();
                    } else if (which == 2) {
                        exportTxt();
                    } else {
                        int count = which == 0 ? 20 : chapters.size() - chapterIndex;
                        cacheChapters(chapterIndex, count);
                    }
                }
            }).show();
    }

    private void cacheChapters(final int from, final int count) {
        if (chapters.isEmpty()) return;
        final android.app.Dialog pd = InkProgress.showDeterminate(
                this, "缓存章节", Math.max(1, Math.min(count, chapters.size() - from)), false);
        new AsyncTask<Void, Integer, Integer>() {
            @Override protected Integer doInBackground(Void... params) {
                return onlineLib.cacheRange(onlineBook, chapters, from, count,
                        new OnlineLibrary.ProgressCallback() {
                            @Override public void onProgress(int done, int total) { publishProgress(done); }
                        });
            }
            @Override protected void onProgressUpdate(Integer... vals) { InkProgress.progress(pd, vals[0]); }
            @Override protected void onPostExecute(Integer done) {
                pd.dismiss();
                Toast.makeText(ReaderActivity.this, "已缓存 " + done + " 章", Toast.LENGTH_SHORT).show();
            }
        }.execute();
    }

    private void exportTxt() {
        final android.app.Dialog pd = InkProgress.show(this, "导出 TXT", "合并已缓存章节…", true, false);
        new AsyncTask<Void, Void, String>() {
            @Override protected String doInBackground(Void... params) {
                try {
                    File dir = new File("/sdcard/Books");
                    if (!dir.exists()) dir.mkdirs();
                    String safe = bookTitle.replaceAll("[\\\\/:*?\"<>|]", "_");
                    File out = new File(dir, safe + ".txt");
                    int n = onlineLib.exportTxt(onlineId, chapters, chapterIndex,
                            chapters.size() - chapterIndex, out);
                    return "已导出 " + n + " 章：" + out.getAbsolutePath();
                } catch (Exception e) {
                    return "导出失败：" + e.getMessage();
                }
            }
            @Override protected void onPostExecute(String msg) {
                pd.dismiss();
                Toast.makeText(ReaderActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        }.execute();
    }

    private void toggleAutoRead() {
        int seconds = prefs.autoReadSeconds();
        if (seconds <= 0) {
            showAutoReadPicker();
            return;
        }
        autoReading = !autoReading;
        handler.removeCallbacks(autoReadTick);
        if (autoReading) handler.postDelayed(autoReadTick, seconds * 1000L);
        Toast.makeText(this, autoReading ? "自动阅读已开启" : "自动阅读已暂停", Toast.LENGTH_SHORT).show();
    }

    private void showAutoReadPicker() {
        final int[] values = {0, 5, 8, 12, 20, 30};
        String[] labels = {"关闭", "5 秒", "8 秒", "12 秒", "20 秒", "30 秒"};
        new InkDialog(this).setTitle("自动阅读间隔")
            .setItems(labels, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    prefs.setAutoReadSeconds(values[which]);
                    autoReading = values[which] > 0;
                    handler.removeCallbacks(autoReadTick);
                    if (autoReading) handler.postDelayed(autoReadTick, values[which] * 1000L);
                }
            }).show();
    }
}
