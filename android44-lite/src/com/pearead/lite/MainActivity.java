package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.AsyncTask;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 主界面：首页(书城) / 书架 / 我的 三页签同页切换；纯原生控件，无 GLES 依赖。 */
public class MainActivity extends Activity {

    private static final class Entry {
        String title = "";
        String subtitle = "";
        String tag = "";
        String author = "";
        int progress = -1;
        long updated = 0;
        String key = "";
        String coverUrl = "";
        File file;
        String onlineId = "";
        String mediaKey = ""; // manga:<id> / audio:<id>，漫画/听书书架条目
        LiteShelf.Book imported;
        // 具名分组的「分类文件夹」卡片（对齐主程序 ShelfGroupFolderTile，与封面同级）
        boolean folder = false;
        String folderId = "";
        int folderCount = 0;
    }

    // 页签
    private static final int TAB_HOME = 0, TAB_SHELF = 1, TAB_MINE = 2;
    private int currentTab = -1;
    private FrameLayout pageContainer;
    private BookStoreView homeView;
    private LinearLayout shelfView;
    private MineView mineView;
    private final View[] navViews = new View[3];
    private final TextView[] navLabels = new TextView[3];
    private LinearLayout nav;
    private LinearLayout navOuter;

    // 书架
    private GridView grid;
    private ListView listView;
    private final List<Entry> entries = new ArrayList<Entry>();
    private final List<Entry> allEntries = new ArrayList<Entry>();
    private BookAdapter adapter;
    private ListAdapter listAdapter;
    private LiteShelf shelf;
    private OnlineLibrary onlineLib;
    private CoverLoader coverLoader;
    private Prefs prefs;
    private ShelfGroups groups;
    private EditText searchBox;
    private TextView sortBtn;
    private TextView multiBtn;
    private TextView layoutBtn;
    private LinearLayout batchBar;
    private LinearLayout multiActions;
    private TextView selectedCountView;
    private LinearLayout categoryRow;
    private LinearLayout typeRow; // 书架内容类型筛选：全部 / 小说 / 漫画 / 听书 / 出版
    private String currentCategory = ShelfGroups.ALL;
    private int sortMode = 0;
    private int shelfMode = 0; // 0=书架 1=浏览历史 2=已缓存（本页内切换，不跳 Activity）
    private TextView shelfTabView, histTabView, cachedTabView;
    private boolean multiMode = false;
    private final Set<String> selected = new HashSet<String>();
    // 回到前台补同步：距上次成功同步超过 30 分钟且联网时才触发，避免反复占用资源
    private static final long RESUME_SYNC_INTERVAL_MS = 30L * 60L * 1000L;
    private boolean hasResumedOnce = false;
    private volatile boolean autoSyncInFlight = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        shelf = new LiteShelf(this);
        onlineLib = new OnlineLibrary(this);
        coverLoader = CoverLoader.get(this);
        groups = new ShelfGroups(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[prefs.themeIndex()]);

        pageContainer = new FrameLayout(this);
        pageContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(pageContainer);

        // 底部胶囊 dock（对齐主程序 ClassicShellDock 墨水屏样式）：
        // 外层大圆角白底黑边胶囊，内缩 4dp，三个等宽按钮；选中项黑底反白。
        LinearLayout navOuter = new LinearLayout(this);
        navOuter.setOrientation(LinearLayout.HORIZONTAL);
        navOuter.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
        navOuter.setPadding(dp(12), dp(8), dp(12), dp(10));
        nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundDrawable(InkUI.outlinePill()); // 外围大胶囊恢复细黑框
        nav.setPadding(dp(3), dp(3), dp(3), dp(3));
        nav.addView(buildNavButton(TAB_HOME, NavIcons.HOME, "首页"));
        nav.addView(buildNavButton(TAB_SHELF, NavIcons.SHELF, "书架"));
        nav.addView(buildNavButton(TAB_MINE, NavIcons.MINE, "我的"));
        navOuter.addView(nav, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        this.navOuter = navOuter;
        root.addView(navOuter, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        InkUI.apply(this);
        // 键盘弹出时用 adjustPan（窗口平移让输入框可见），底部导航不被顶到键盘上方。
        getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);

        // 先完成首屏绘制：1GB 运存低配机上，本地书扫描/JSON 解析/SP 清理是冷启动白屏
        // 的主要来源，全部挪到后台线程，完成后再按需刷新当前页。
        switchTab(prefs.defaultPage());
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    boolean imported = shelf.scanAndImport() > 0;
                    // 导入后再清理测试残留，避免被导出文件重新带回
                    shelf.cleanupTestResidue();
                    onlineLib.cleanupTestResidue();
                    if (imported) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (currentTab == TAB_SHELF) reload();
                            }
                        });
                    }
                } catch (Exception ignored) {}
                // WebDAV 自动同步会并发拉多个 slot 并做 sha256/JSON 解析，低配机上 GC 抖动
                // 会抢占首帧绘制；延后 4 秒再启动，先保证界面可操作。
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        getWindow().getDecorView().postDelayed(new Runnable() {
                            @Override public void run() { autoSync(); }
                        }, 4000L);
                    }
                });
            }
        }, "pearead-startup").start();
    }

    /** 短胶囊按钮（书架工具栏 布局/排序/多选），参考底部按钮样式但更短。 */
    private TextView pillBtn(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        InkUI.setSp(b, 14);
        b.setTextColor(Theme.TEXT[0]);
        b.setBackgroundDrawable(InkUI.outlinePill());
        b.setGravity(android.view.Gravity.CENTER);
        b.setFocusable(false);
        b.setPadding(dp(14), dp(9), dp(14), dp(9));
        b.setOnClickListener(l);
        return b;
    }

    /** 多选底部操作项：真实线条图标 + 文字，竖排等宽、白底黑框圆角。 */
    private void addMultiAction(LinearLayout row, String label, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(android.view.Gravity.CENTER);
        box.setPadding(dp(6), dp(8), dp(6), dp(8));
        box.setBackgroundDrawable(InkUI.outlinePill());
        String iconType = "置顶".equals(label) ? NavIcons.PIN
                : ("编辑信息".equals(label) ? NavIcons.EDIT
                : ("移至分类".equals(label) ? NavIcons.FOLDER : NavIcons.TRASH));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(NavIcons.get(iconType, false));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        box.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView t = new TextView(this);
        t.setText(label);
        InkUI.setSp(t, 11);
        t.setTextColor(Theme.TEXT[0]);
        t.setGravity(android.view.Gravity.CENTER);
        box.addView(t);
        box.setFocusable(false);
        box.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(box, lp);
    }

    private View buildNavButton(final int tab, final String iconType, String label) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(android.view.Gravity.CENTER);
        b.setPadding(0, dp(4), 0, dp(4));
        ImageView icon = new ImageView(this);
        int sz = dp(21);
        icon.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        TextView text = new TextView(this);
        text.setText(label);
        InkUI.setSp(text, 14);
        text.setGravity(android.view.Gravity.CENTER);
        text.setPadding(dp(6), 0, 0, 0);
        b.addView(icon);
        b.addView(text);
        navViews[tab] = b;
        navLabels[tab] = text;
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onTabClicked(tab); }
        });
        b.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return b;
    }

    private void onTabClicked(int tab) {
        if (tab == currentTab) {
            // 再点当前页：首页刷新；书架重载；我的无操作
            if (tab == TAB_HOME && homeView != null) homeView.refresh();
            else if (tab == TAB_SHELF) reload();
            return;
        }
        switchTab(tab);
    }

    private void switchTab(int tab) {
        if (tab < 0 || tab > 2) tab = TAB_HOME;
        if (navOuter != null) {
            navOuter.setVisibility(View.VISIBLE);
            if (searchBox != null) searchBox.clearFocus();
        }
        if (tab == TAB_HOME) {
            if (homeView == null) homeView = new BookStoreView(this);
            showPage(homeView);
        } else if (tab == TAB_MINE) {
            if (mineView == null) mineView = new MineView(this);
            showPage(mineView);
        } else {
            if (shelfView == null) shelfView = buildShelfView();
            showPage(shelfView);
            reload();
        }
        currentTab = tab;
        for (int i = 0; i < 3; i++) {
            boolean on = (i == tab);
            // 选中项：黑底圆角块 + 反白图标/文字；未选中：透明底 + 黑图标/黑字。
            navViews[i].setBackgroundDrawable(InkUI.pill(on));
            navLabels[i].setTextColor(on ? Theme.BG[0] : Theme.TEXT[0]);
            Typeface f = InkUI.font(this);
            navLabels[i].setTypeface(f != null ? f : Typeface.DEFAULT,
                    on ? Typeface.BOLD : Typeface.NORMAL);
            ((ImageView) ((LinearLayout) navViews[i]).getChildAt(0))
                    .setImageDrawable(NavIcons.get(i == TAB_HOME ? NavIcons.HOME
                            : (i == TAB_SHELF ? NavIcons.SHELF : NavIcons.MINE), on));
        }
        // 不在 ActionBar 显示标题（顶部让给页面自身）；墨水屏顶部留白更干净。
        setTitle("");
    }

    private void showPage(View v) {
        // 切回首页时保留原停留频道与滚动位置：只有主动点击首页 tab / 频道才重新加载。
        final int savedHomeY = (v == homeView) ? homeView.getScrollY() : 0;
        pageContainer.removeAllViews();
        if (v.getParent() != null) {
            try { ((ViewGroup) v.getParent()).removeView(v); } catch (Exception ignored) {}
        }
        pageContainer.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (v == homeView && savedHomeY > 0) {
            homeView.post(new Runnable() {
                @Override public void run() { homeView.scrollTo(0, savedHomeY); }
            });
        }
    }

    /** 构建书架页（原 MainActivity 的书架 UI）。 */
    private LinearLayout buildShelfView() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setBackgroundColor(Theme.BG[prefs.themeIndex()]);

        // 顶行：书架 / 浏览历史 / 已缓存 + 小搜索框 + 三点菜单
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tabRow.setPadding(dp(14), dp(16), dp(10), dp(2)); // 凹屏下移留白
        shelfTabView = shelfTopTab("书架", shelfMode == 0);
        shelfTabView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectShelfMode(0); }
        });
        tabRow.addView(shelfTabView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        histTabView = shelfTopTab("浏览历史", shelfMode == 1);
        LinearLayout.LayoutParams histLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        histLp.setMargins(dp(14), 0, 0, 0);
        histTabView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectShelfMode(1); }
        });
        tabRow.addView(histTabView, histLp);
        cachedTabView = shelfTopTab("已缓存", shelfMode == 2);
        LinearLayout.LayoutParams cachedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cachedLp.setMargins(dp(14), 0, 0, 0);
        cachedTabView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { selectShelfMode(2); }
        });
        tabRow.addView(cachedTabView, cachedLp);
        // 搜索框从第二行移上来并缩小
        searchBox = new EditText(this);
        searchBox.setHint("搜索书名 / 作者");
        searchBox.setSingleLine(true);
        searchBox.setBackgroundDrawable(InkUI.outlinePill());
        searchBox.setTextColor(Theme.TEXT[0]);
        searchBox.setHintTextColor(Theme.TEXT[0]);
        InkUI.setSp(searchBox, 13);
        searchBox.setPadding(dp(10), dp(6), dp(10), dp(6));
        searchBox.setCursorVisible(false);
        searchBox.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean hasFocus) {
                if (navOuter != null) navOuter.setVisibility(View.VISIBLE);
            }
        });
        searchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { reload(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        searchLp.setMargins(dp(10), 0, dp(8), 0);
        tabRow.addView(searchBox, searchLp);
        // 右上角三点菜单（功能不变）
        ImageView moreIcon = new ImageView(this);
        moreIcon.setImageDrawable(NavIcons.get(NavIcons.DOTS, false));
        moreIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        moreIcon.setFocusable(false);
        moreIcon.setPadding(dp(6), dp(6), dp(6), dp(6));
        moreIcon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showShelfMoreMenu(); }
        });
        tabRow.addView(moreIcon, new LinearLayout.LayoutParams(dp(40), dp(40)));
        view.addView(tabRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 统计行：全部书籍 / 今日已读 / 宫格（宫格放最右）
        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        summaryRow.setPadding(dp(14), dp(8), dp(14), dp(2));
        TextView allBooksBtn = pillBtn("全部书籍", new View.OnClickListener() {
            @Override public void onClick(View v) { showCategoryDialog(); }
        });
        summaryRow.addView(allBooksBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView todayRead = new TextView(this);
        int todaySec = prefs.mergedReadSeconds().get(new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date())) == null ? 0
                : prefs.mergedReadSeconds().get(new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date()));
        todayRead.setText("今日已读 " + (todaySec / 60) + " 分钟");
        InkUI.setSp(todayRead, 13);
        todayRead.setTextColor(Theme.TEXT[0]);
        todayRead.setGravity(android.view.Gravity.CENTER);
        summaryRow.addView(todayRead, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        layoutBtn = pillBtn("宫格", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseLayout(); }
        });
        // 固定宽度 + 内文字居中，避免「宫格 ▾」的下拉符导致两字视觉偏移
        summaryRow.addView(layoutBtn, new LinearLayout.LayoutParams(dp(72),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // 排序/多选入口隐藏但保留引用，避免 toggleMulti 空指针
        sortBtn = pillBtn("排序", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSort(); }
        });
        sortBtn.setVisibility(View.GONE);
        summaryRow.addView(sortBtn, new LinearLayout.LayoutParams(0, 0));
        multiBtn = pillBtn("多选", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleMulti(); }
        });
        multiBtn.setVisibility(View.GONE);
        summaryRow.addView(multiBtn, new LinearLayout.LayoutParams(0, 0));
        view.addView(summaryRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 分类胶囊行（全部·N / 已看完·N / 未分类·N / 具名分组）：可横向滑动，加宽后不溢出
        android.widget.HorizontalScrollView catScroll = new android.widget.HorizontalScrollView(this);
        catScroll.setHorizontalScrollBarEnabled(false);
        categoryRow = new LinearLayout(this);
        categoryRow.setOrientation(LinearLayout.HORIZONTAL);
        categoryRow.setPadding(dp(14), dp(10), dp(14), dp(6)); // 上下略加宽
        catScroll.addView(categoryRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        view.addView(catScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 内容类型筛选行（对齐主程序截图：全部 / 小说 / 漫画 / 听书 / 出版）
        android.widget.HorizontalScrollView typeScroll = new android.widget.HorizontalScrollView(this);
        typeScroll.setHorizontalScrollBarEnabled(false);
        typeRow = new LinearLayout(this);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        typeRow.setPadding(dp(14), dp(0), dp(14), dp(10));
        typeScroll.addView(typeRow, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        view.addView(typeScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 多选顶部栏：全选 | 已选择 N 本 | 完成（对齐主程序截图）
        batchBar = new LinearLayout(this);
        batchBar.setOrientation(LinearLayout.HORIZONTAL);
        batchBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        batchBar.setPadding(dp(14), dp(10), dp(14), dp(10));
        batchBar.setVisibility(View.GONE);
        TextView allBtn = pillBtn("全选", new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (Entry e : entries) selected.add(e.key);
                updateSelectedCount();
                notifyAdapter();
            }
        });
        batchBar.addView(allBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        selectedCountView = new TextView(this);
        selectedCountView.setText("已选择 0 本");
        InkUI.setSp(selectedCountView, 17);
        selectedCountView.setTextColor(Theme.TEXT[0]);
        selectedCountView.setTypeface(Typeface.DEFAULT_BOLD);
        selectedCountView.setGravity(android.view.Gravity.CENTER);
        batchBar.addView(selectedCountView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f));
        TextView doneBtn = pillBtn("完成", new View.OnClickListener() {
            @Override public void onClick(View v) { toggleMulti(); }
        });
        batchBar.addView(doneBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        view.addView(batchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 多选底部操作模块：置顶 / 编辑信息 / 移至分类 / 移出书架
        multiActions = new LinearLayout(this);
        multiActions.setOrientation(LinearLayout.HORIZONTAL);
        multiActions.setPadding(dp(10), dp(8), dp(10), dp(8));
        multiActions.setBackgroundDrawable(InkUI.border());
        multiActions.setVisibility(View.GONE);
        addMultiAction(multiActions, "置顶", new View.OnClickListener() { @Override public void onClick(View v) { pinSelected(); } });
        addMultiAction(multiActions, "编辑信息", new View.OnClickListener() { @Override public void onClick(View v) { editSelectedInfo(); } });
        addMultiAction(multiActions, "移至分类", new View.OnClickListener() { @Override public void onClick(View v) { moveSelectedToGroup(); } });
        addMultiAction(multiActions, "移出书架", new View.OnClickListener() { @Override public void onClick(View v) { removeSelected(); } });
        view.addView(multiActions, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        shelfView = view;
        applyShelfLayout();
        return view;
    }

    /** 按偏好创建宫格或列表视图。 */
    private void applyShelfLayout() {
        int mode = prefs.shelfLayout();
        AdapterView<?> av;
        if (mode >= 10) {
            // 列表
            listView = new ListView(this);
            InkUI.list(listView);
            listAdapter = new ListAdapter();
            listView.setAdapter(listAdapter);
            listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                    if (pos < 0 || pos >= entries.size()) return;
                    Entry e = entries.get(pos);
                    if (e.folder) {
                        currentCategory = e.folderId;
                        renderCategoryRow();
                        applyFilterAndSort();
                        notifyAdapter();
                        p.setSelection(0);
                        return;
                    }
                    if (multiMode) {
                        if (selected.contains(e.key)) selected.remove(e.key); else selected.add(e.key);
                        updateSelectedCount();
                        listAdapter.notifyDataSetChanged();
                    } else open(e);
                }
            });
            listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                    if (pos >= 0 && pos < entries.size() && !entries.get(pos).folder)
                        showEntryMenu(entries.get(pos));
                    return true;
                }
            });
            grid = null;
            av = listView;
        } else {
            grid = new GridView(this);
            grid.setNumColumns(mode);
            grid.setVerticalSpacing(dp(16));
            grid.setHorizontalSpacing(dp(10));
            grid.setPadding(dp(14), dp(8), dp(14), dp(8));
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            adapter = new BookAdapter(mode);
            grid.setAdapter(adapter);
            grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                @Override public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                    if (pos < 0 || pos >= entries.size()) return;
                    Entry e = entries.get(pos);
                    if (e.folder) {
                        currentCategory = e.folderId;
                        renderCategoryRow();
                        applyFilterAndSort();
                        notifyAdapter();
                        parent.setSelection(0);
                        return;
                    }
                    if (multiMode) {
                        if (selected.contains(e.key)) selected.remove(e.key); else selected.add(e.key);
                        updateSelectedCount();
                        adapter.notifyDataSetChanged();
                    } else open(e);
                }
            });
            grid.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                    if (pos >= 0 && pos < entries.size() && !entries.get(pos).folder)
                        showEntryMenu(entries.get(pos));
                    return true;
                }
            });
            InkUI.list(grid);
            grid.setPadding(dp(14), dp(8), dp(14), dp(8));
            listView = null;
            av = grid;
        }
        // 放在 batchBar 之后
        int idx = shelfView.indexOfChild(batchBar) + 1;
        shelfView.addView((View) av, idx, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void chooseLayout() {
        final String[] labels = {"宫格 2 列", "宫格 3 列", "宫格 4 列", "宫格 5 列", "列表"};
        final int[] values = {2, 3, 4, 5, 10};
        int cur = 0;
        int mode = prefs.shelfLayout();
        for (int i = 0; i < values.length; i++) if (values[i] == mode) cur = i;
        new InkDialog(this).setTitle("书架布局")
                .setSingleChoiceItems(labels, cur, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        prefs.setShelfLayout(values[which]);
                        d.dismiss();
                        // 重建书架页布局
                        int batchIdx = shelfView.indexOfChild(batchBar);
                        // 移除旧列表/宫格（batchBar 之后第一个）
                        if (shelfView.getChildCount() > batchIdx + 1) {
                            shelfView.removeViewAt(batchIdx + 1);
                        }
                        applyShelfLayout();
                        reload();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private void notifyAdapter() {
        if (adapter != null) adapter.notifyDataSetChanged();
        if (listAdapter != null) listAdapter.notifyDataSetChanged();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从阅读页/设置页返回后：强制恢复底部导航。
        // （此前若在书架搜索框获焦状态下进入阅读页，navOuter 被隐藏，返回后不再显示）
        if (navOuter != null) navOuter.setVisibility(View.VISIBLE);
        if (searchBox != null) searchBox.clearFocus();
        // 从设置/阅读页返回后可能改过字体，刷新全局字体到当前页。
        InkUI.applyFont(getWindow().getDecorView());
        if (currentTab == TAB_SHELF) reload();
        maybeResumeSync();
    }

    /** 从后台/阅读页回到前台：距上次成功同步超过 30 分钟且确实联网才补一次。 */
    private void maybeResumeSync() {
        if (!hasResumedOnce) {
            hasResumedOnce = true; // 冷启动已由 onCreate 延后 4 秒触发，不重复
            return;
        }
        final SyncService svc = new SyncService(this);
        if (!svc.configured()) return;
        if (System.currentTimeMillis() - svc.lastSync() < RESUME_SYNC_INTERVAL_MS) return;
        if (!networkAvailable()) return;
        getWindow().getDecorView().postDelayed(new Runnable() {
            @Override public void run() { autoSync(); }
        }, 1200L);
    }

    private boolean networkAvailable() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            NetworkInfo info = cm == null ? null : cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Exception ignored) {
            return false;
        }
    }

    private void autoSync() {
        final SyncService autoSync = new SyncService(this);
        if (!autoSync.configured() || autoSyncInFlight || !networkAvailable()) return;
        autoSyncInFlight = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    autoSync.sync(shelf, onlineLib);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { if (currentTab == TAB_SHELF) reload(); }
                    });
                } catch (Throwable ignored) {
                    // 低配机极端内存下只放弃本次后台同步，不让界面进程被杀
                    android.util.Log.w("PearRead", "auto-sync aborted", ignored);
                } finally {
                    autoSyncInFlight = false;
                }
            }
        }, "pearead-auto-sync").start();
    }

    private void reload() {
        onlineLib.reload(); // 详情页/书城/后台同步在别的实例落盘后，回到书架即时可见
        entries.clear();
        Set<String> matchedFiles = new LinkedHashSet<String>();

        for (OnlineLibrary.OnlineBook b : onlineLib.books()) {
            if (!b.inShelf) continue; // 仅打开阅读、未手动加书架的书不进书架列表
            Entry e = new Entry();
            e.title = b.title.length() > 0 ? b.title : b.bookId;
            e.onlineId = b.id;
            e.key = b.id;
            e.coverUrl = b.cover;
            e.updated = b.updatedAt > 0 ? b.updatedAt : b.addedAt;
            e.author = b.author;
            e.tag = "在线 · " + (b.author.length() > 0 ? b.author : "番茄小说");
            if (b.chapterTotal > 0) e.progress = (int) (100L * (b.chapterIndex + 1) / b.chapterTotal);
            if (b.chapterTotal > 0 && b.chapterIndex + 1 >= b.chapterTotal) {
                e.subtitle = "已读完"; // 读到最后一章：角标直接显示「已读完」（与主程序一致）
            } else if (b.chapterTotal > 0) {
                e.subtitle = "第 " + (b.chapterIndex + 1) + " / " + b.chapterTotal + " 章";
            } else if (b.chapterIndex > 0 || b.pageIndex > 0) {
                e.subtitle = "第 " + (b.chapterIndex + 1) + " 章";
            } else {
                e.subtitle = "未读"; // 不再显示「在线书」占位，统一显示阅读进度
            }
            entries.add(e);
        }

        // 漫画 / 听书：与主程序 s|manga| / s|audio| 同步的独立书架
        for (MediaStore.Item m : new MediaStore(this).allShelf()) {
            Entry e = new Entry();
            e.title = m.title.length() > 0 ? m.title : m.id;
            e.subtitle = m.kind.equals(MediaStore.KIND_MANGA)
                    ? "漫画 · 第" + (m.chapterIndex + 1) + "章"
                    : "听书 · 第" + (m.chapterIndex + 1) + "章";
            e.tag = m.kind.equals(MediaStore.KIND_MANGA) ? "漫画" : "听书";
            e.mediaKey = m.kind + ":" + m.id;
            e.key = "media:" + e.mediaKey;
            e.coverUrl = m.cover;
            e.author = m.author;
            e.updated = m.updatedAt > 0 ? m.updatedAt : m.addedAt;
            if (m.progress >= 0 && m.progress <= 1) e.progress = (int) (m.progress * 100);
            entries.add(e);
        }

        for (File f : BookStore.scan()) {
            if (prefs.isLocalBookHidden(f.getAbsolutePath())) continue; // 已从书架移除的本地书
            LiteShelf.Book b = shelf.matchByFileName(f.getName());
            Entry e = new Entry();
            e.title = b != null && b.title.length() > 0 ? b.title : f.getName();
            e.file = f;
            e.key = f.getAbsolutePath();
            e.updated = f.lastModified();
            e.imported = b;
            e.author = b != null ? b.author : "";
            e.tag = "本机 TXT";
            e.subtitle = b != null ? progressText(b) : "本机";
            if (b != null && b.progress >= 0 && b.progress <= 1) {
                e.progress = (int) (b.progress * 100);
            }
            entries.add(e);
            matchedFiles.add(f.getName().toLowerCase());
        }

        for (LiteShelf.Book b : shelf.books()) {
            if (b.id.startsWith("fanqie:")) continue;
            if (b.id.startsWith("legado:")) continue; // 在线书由 onlineLib 展示
            if (b.file.length() > 0 && matchedFiles.contains(b.file.toLowerCase())) continue;
            Entry e = new Entry();
            e.title = b.title;
            e.subtitle = "缺文件 · " + b.file;
            e.tag = "导入条目";
            e.key = b.id;
            e.updated = b.time;
            e.imported = b;
            entries.add(e);
        }
        allEntries.clear();
        allEntries.addAll(entries);
        // 应用「编辑信息」重命名覆盖
        for (Entry e : allEntries) {
            String ov = prefs.getTitleOverride(e.key);
            if (ov != null && ov.length() > 0) e.title = ov;
        }
        renderCategoryRow();
        applyFilterAndSort();
        notifyAdapter();
    }

    /** 渲染分类胶囊行：全部·N / 已看完·N / 未分类·N / 分类按钮（当前分类高亮）。 */
    private void renderCategoryRow() {
        if (categoryRow == null) return;
        categoryRow.removeAllViews();
        int all = allEntries.size(), unfiled = 0;
        for (Entry e : allEntries) {
            if (ShelfGroups.UNFILED.equals(groups.categoryOf(e.key))) unfiled++;
        }
        addCategoryChip(ShelfGroups.ALL, "全部·" + all);
        // 对齐主程序：不设内置「已看完」动态分类。已看完的书通过「阅读状态筛选」或
        // 具名分组管理，避免出现两个「已看完」（内置空分类 + 具名分组）且内置那个删不掉。
        addCategoryChip(ShelfGroups.UNFILED, "未分类·" + unfiled);
        // 具名分组胶囊
        for (ShelfGroups.Group g : groups.groups()) {
            int n = 0;
            for (Entry e : allEntries) if (groups.categoryOf(e.key).equals(g.id)) n++;
            addCategoryChip(g.id, g.name + "·" + n);
        }
        // 当前作者分类胶囊
        if (currentCategory.startsWith(ShelfGroups.AUTHOR_PREFIX)) {
            String an = currentCategory.substring(ShelfGroups.AUTHOR_PREFIX.length());
            addCategoryChip(currentCategory, "作者:" + an);
        }
        // 「分类」按钮已去掉：与上方「全部书籍」弹窗功能重复，统一由「全部书籍 ▾」入口分类。
        renderTypeRow();
    }

    /** 书架内容类型胶囊：全部 / 小说 / 漫画 / 听书 / 出版。 */
    private void renderTypeRow() {
        if (typeRow == null) return;
        typeRow.removeAllViews();
        addTypeChip(ShelfGroups.ALL, "全部");
        for (int i = 0; i < ShelfGroups.TYPE_IDS.length; i++) {
            addTypeChip(ShelfGroups.TYPE_IDS[i], ShelfGroups.TYPE_NAMES[i]);
        }
    }

    private void addTypeChip(final String cat, String label) {
        TextView chip = pillBtn(label, new View.OnClickListener() {
            @Override public void onClick(View v) {
                currentCategory = cat;
                renderCategoryRow();
                applyFilterAndSort();
                notifyAdapter();
            }
        });
        boolean on = cat.equals(currentCategory);
        chip.setBackgroundDrawable(InkUI.pill(on));
        if (on) chip.setTextColor(Theme.BG[0]);
        chip.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(10), 0);
        typeRow.addView(chip, lp);
    }

    private void addCategoryChip(final String cat, String label) {
        TextView chip = pillBtn(label, new View.OnClickListener() {
            @Override public void onClick(View v) {
                currentCategory = cat;
                renderCategoryRow();
                applyFilterAndSort();
                notifyAdapter();
            }
        });
        boolean on = cat.equals(currentCategory);
        chip.setBackgroundDrawable(InkUI.pill(on));
        if (on) chip.setTextColor(Theme.BG[0]);
        // 分类胶囊横向/纵向加宽一点，凹屏更好点
        chip.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(10), 0);
        categoryRow.addView(chip, lp);
    }

    private void applyFilterAndSort() {
        entries.clear();
        entries.addAll(allEntries);
        String q = searchBox == null ? "" : searchBox.getText().toString().trim().toLowerCase(Locale.US);
        if (!q.isEmpty()) {
            List<Entry> filtered = new ArrayList<Entry>();
            for (Entry e : entries) {
                String hay = (e.title + " " + e.subtitle + " " + e.tag).toLowerCase(Locale.US);
                if (hay.contains(q)) filtered.add(e);
            }
            entries.clear();
            entries.addAll(filtered);
        }
        // 顶栏模式过滤：书架=全部；浏览历史=按最近阅读；已缓存=仅已缓存在线书
        if (shelfMode == 1) {
            List<Entry> filtered = new ArrayList<Entry>();
            for (Entry e : entries) if (e.updated > 0) filtered.add(e);
            entries.clear();
            entries.addAll(filtered);
        } else if (shelfMode == 2) {
            List<Entry> filtered = new ArrayList<Entry>();
            for (Entry e : entries) {
                if (e.onlineId.length() > 0 && onlineLib.cachedCount(e.onlineId) > 0) filtered.add(e);
            }
            entries.clear();
            entries.addAll(filtered);
        }
        // 分类过滤（第4项）
        if (!ShelfGroups.ALL.equals(currentCategory)) {
            List<Entry> filtered = new ArrayList<Entry>();
            for (Entry e : entries) {
                if (groups.matches(currentCategory, e.key, e.author, e.progress)) filtered.add(e);
            }
            entries.clear();
            entries.addAll(filtered);
        } else if (shelfMode == 0 && !multiMode && q != null && q.isEmpty()) {
            // 主程序原理（library_shelf_views._groupFolderCards）：书架「全部」视图、
            // 非编辑态下，具名分组以「分类文件夹」卡片出现在书的同级；已归组的书从
            // 「全部」隐藏，改为点进文件夹查看。计数按全量书架统计（含被隐藏的书）。
            final List<ShelfGroups.Group> gs = groups.groups();
            if (!gs.isEmpty()) {
                java.util.Map<String, Integer> counts = new java.util.HashMap<String, Integer>();
                for (ShelfGroups.Group g : gs) counts.put(g.id, 0);
                for (Entry e : allEntries) {
                    String cat = groups.categoryOf(e.key);
                    if (counts.containsKey(cat)) counts.put(cat, counts.get(cat) + 1);
                }
                // 移除已归组书（folder 卡片代替它们出现在全部视图）
                java.util.Iterator<Entry> it = entries.iterator();
                while (it.hasNext()) {
                    Entry e = it.next();
                    if (counts.containsKey(groups.categoryOf(e.key))) it.remove();
                }
                // 文件夹卡片插到最前面
                List<Entry> folderCards = new ArrayList<Entry>();
                for (ShelfGroups.Group g : gs) {
                    Entry f = new Entry();
                    f.folder = true;
                    f.folderId = g.id;
                    f.title = g.name;
                    f.folderCount = counts.get(g.id);
                    folderCards.add(f);
                }
                entries.addAll(0, folderCards);
            }
        }
        final int mode = shelfMode == 1 ? 0 : sortMode; // 浏览历史固定按最近阅读
        Collections.sort(entries, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                // 分类文件夹卡片始终排在最前（对齐主程序：文件夹在书籍之前）
                if (a.folder != b.folder) return a.folder ? -1 : 1;
                // 置顶书始终排在最前
                boolean pa = prefs.isPinned(a.key), pb = prefs.isPinned(b.key);
                if (pa != pb) return pa ? -1 : 1;
                if (mode == 1) return a.title.compareTo(b.title);
                if (mode == 2) {
                    int x = a.progress > 0 ? a.progress : 0;
                    int y = b.progress > 0 ? b.progress : 0;
                    return y > x ? 1 : (y < x ? -1 : 0);
                }
                return a.updated > b.updated ? -1 : (a.updated < b.updated ? 1 : 0);
            }
        });
    }

    /** 书籍分类弹窗（第4项/截图4：全部书籍/未分类/已看完/按作者/具名分组/新建分类）。 */
    private void showCategoryDialog() {
        final java.util.List<String> ids = new ArrayList<String>();
        final java.util.List<String> names = new ArrayList<String>();
        ids.add(ShelfGroups.ALL); names.add("全部书籍");
        ids.add(ShelfGroups.UNFILED); names.add("未分类");
        // 内容类型分类：小说 / 漫画 / 听书 / 文学
        for (int i = 0; i < ShelfGroups.TYPE_IDS.length; i++) {
            ids.add(ShelfGroups.TYPE_IDS[i]); names.add(ShelfGroups.TYPE_NAMES[i]);
        }
        // 对齐主程序：不设内置「已看完」分类，已看完的书用「阅读状态筛选」或具名分组管理
        ids.add(ShelfGroups.AUTHOR); names.add("按作者分类");
        for (ShelfGroups.Group g : groups.groups()) { ids.add(g.id); names.add(g.name); }
        int cur = ids.indexOf(currentCategory);
        if (cur < 0) cur = 0;
        new InkDialog(this).setTitle("书籍分类")
            .setSingleChoiceItems(names.toArray(new String[0]), cur, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    String cat = ids.get(which);
                    d.dismiss();
                    if (ShelfGroups.AUTHOR.equals(cat)) { showAuthorPicker(); return; }
                    currentCategory = cat;
                    renderCategoryRow();
                    applyFilterAndSort();
                    notifyAdapter();
                }
            })
            .setNeutralButton("新建分类", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { promptNewGroup(); }
            })
            .setPositiveButton("管理分组", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { showGroupManager(); }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 按作者分类：列出所有作者供选择，选中后只看该作者的书。 */
    private void showAuthorPicker() {
        final java.util.List<String> authors = new ArrayList<String>();
        for (Entry e : allEntries) {
            String a = ShelfGroups.authorName(e.author);
            if (!authors.contains(a)) authors.add(a);
        }
        if (authors.isEmpty()) {
            Toast.makeText(this, "书架还没有书籍", Toast.LENGTH_SHORT).show();
            return;
        }
        java.util.Collections.sort(authors);
        new InkDialog(this).setTitle("按作者分类").setItems(
                authors.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        currentCategory = ShelfGroups.authorCategory(authors.get(which));
                        renderCategoryRow();
                        applyFilterAndSort();
                        notifyAdapter();
                    }
                }).show();
    }

    private void promptNewGroup() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("分类名称");
        et.setSingleLine(true);
        new InkDialog(this).setTitle("新建分类")
            .setView(et)
            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String name = et.getText().toString().trim();
                    if (name.length() == 0) return;
                    String id = groups.addGroup(name);
                    currentCategory = id;
                    reload();
                    Toast.makeText(MainActivity.this, "已新建分类：" + name, Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 管理具名分组：重命名/删除（截图4中分组右侧的编辑/删除图标）。 */
    private void showGroupManager() {
        final java.util.List<ShelfGroups.Group> gs = groups.groups();
        if (gs.isEmpty()) {
            Toast.makeText(this, "还没有具名分组，请先新建分类", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[gs.size()];
        for (int i = 0; i < gs.size(); i++) names[i] = gs.get(i).name;
        new InkDialog(this).setTitle("管理分组").setItems(names, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                final ShelfGroups.Group g = gs.get(which);
                new InkDialog(MainActivity.this).setTitle("「" + g.name + "」")
                    .setItems(new String[]{"重命名", "删除分类"}, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dd, int w) {
                            if (w == 0) promptRenameGroup(g);
                            else {
                                groups.removeGroup(g.id);
                                if (currentCategory.equals(g.id)) currentCategory = ShelfGroups.ALL;
                                reload();
                            }
                        }
                    }).show();
            }
        }).show();
    }

    private void promptRenameGroup(final ShelfGroups.Group g) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(g.name);
        et.setSingleLine(true);
        new InkDialog(this).setTitle("重命名分类").setView(et)
            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String name = et.getText().toString().trim();
                    if (name.length() > 0) { groups.renameGroup(g.id, name); reload(); }
                }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 把某本书归类到指定分组（长按书条目菜单里调用）。 */
    private void assignBookToGroup(final Entry e) {
        final java.util.List<String> ids = new ArrayList<String>();
        final java.util.List<String> names = new ArrayList<String>();
        ids.add(ShelfGroups.UNFILED); names.add("未分类");
        for (ShelfGroups.Group g : groups.groups()) { ids.add(g.id); names.add(g.name); }
        new InkDialog(this).setTitle("归类「" + e.title + "」")
            .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    groups.assign(e.key, ids.get(which));
                    Toast.makeText(MainActivity.this, "已归类到：" + names.get(which), Toast.LENGTH_SHORT).show();
                    reload();
                }
            })
            .setNeutralButton("新建分类并归类", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    final android.widget.EditText et = new android.widget.EditText(MainActivity.this);
                    et.setHint("分类名称");
                    new InkDialog(MainActivity.this).setTitle("新建分类").setView(et)
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dd, int ww) {
                                String name = et.getText().toString().trim();
                                if (name.length() == 0) return;
                                String id = groups.addGroup(name);
                                groups.assign(e.key, id);
                                reload();
                            }
                        }).setNegativeButton("取消", null).show();
                }
            }).show();
    }

    private void chooseSort() {
        new InkDialog(this).setTitle("书架排序")
            .setItems(new String[]{"最近阅读", "书名", "阅读进度"}, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    sortMode = which;
                    sortBtn.setText(new String[]{"排序：最近", "排序：书名", "排序：进度"}[which]);
                    reload();
                }
            }).show();
    }

    private void toggleMulti() {
        multiMode = !multiMode;
        selected.clear();
        multiBtn.setText(multiMode ? "完成" : "多选");
        batchBar.setVisibility(multiMode ? View.VISIBLE : View.GONE);
        if (multiActions != null) multiActions.setVisibility(multiMode ? View.VISIBLE : View.GONE);
        updateSelectedCount();
        notifyAdapter();
    }

    private void updateSelectedCount() {
        if (selectedCountView != null) selectedCountView.setText("已选择 " + selected.size() + " 本");
    }

    /** 置顶所选：写入分组的置顶标记（用 ShelfGroups 的置顶集合）。 */
    private void pinSelected() {
        if (selected.isEmpty()) { Toast.makeText(this, "请先选择书籍", Toast.LENGTH_SHORT).show(); return; }
        for (String key : selected) prefs.setPinned(key, true);
        Toast.makeText(this, "已置顶 " + selected.size() + " 本", Toast.LENGTH_SHORT).show();
        applyFilterAndSort();
        notifyAdapter();
    }

    /** 编辑信息：对第一本所选书弹出重命名（多选时逐本太重，取第一本）。 */
    private void editSelectedInfo() {
        if (selected.isEmpty()) { Toast.makeText(this, "请先选择书籍", Toast.LENGTH_SHORT).show(); return; }
        String key = selected.iterator().next();
        Entry target = null;
        for (Entry e : allEntries) if (e.key.equals(key)) { target = e; break; }
        if (target == null) { Toast.makeText(this, "未找到书籍", Toast.LENGTH_SHORT).show(); return; }
        final Entry te = target;
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setText(te.title);
        et.setSingleLine(true);
        InkUI.setSp(et, 16);
        new InkDialog(this).setTitle("编辑书名").setView(et)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String name = et.getText().toString().trim();
                    if (name.length() > 0) {
                        prefs.setTitleOverride(te.key, name);
                        te.title = name;
                        reload();
                        Toast.makeText(MainActivity.this, "已保存", Toast.LENGTH_SHORT).show();
                    }
                }
            }).setNegativeButton("取消", null).show();
    }

    /** 移至分类：把所选书归入一个具名分组（复用现有分组弹窗）。 */
    private void moveSelectedToGroup() {
        if (selected.isEmpty()) { Toast.makeText(this, "请先选择书籍", Toast.LENGTH_SHORT).show(); return; }
        final List<ShelfGroups.Group> gs = groups.groups();
        String[] names = new String[gs.size() + 1];
        names[0] = "未分类";
        for (int i = 0; i < gs.size(); i++) names[i + 1] = gs.get(i).name;
        new InkDialog(this).setTitle("移至分类").setItems(names, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                String cat = which == 0 ? ShelfGroups.UNFILED : gs.get(which - 1).id;
                for (String key : selected) groups.assign(key, cat);
                Toast.makeText(MainActivity.this, "已移动 " + selected.size() + " 本", Toast.LENGTH_SHORT).show();
                notifyAdapter();
            }
        }).show();
    }

    private void removeSelected() {
        int n = 0;
        for (Entry e : new ArrayList<Entry>(entries)) {
            if (!selected.contains(e.key)) continue;
            if (e.onlineId.length() > 0) { onlineLib.remove(e.onlineId); n++; }
            else {
                if (e.file != null) prefs.hideLocalBook(e.file.getAbsolutePath());
                if (e.imported != null) {
                    shelf.remove(e.imported.id);
                    SyncService.markDeleted(this, e.imported.id);
                }
                n++;
            }
        }
        selected.clear();
        toggleMulti();
        reload();
        Toast.makeText(this, "已移除 " + n + " 本", Toast.LENGTH_SHORT).show();
    }

    private static String progressText(LiteShelf.Book b) {
        // 读到最后一章（进度到 100%，或章节号到末章）：角标直接显示「已看完」。
        if (b.progress >= 1) return "已读完";
        if (b.chapterCount > 0 && b.chapter >= 0 && b.chapter + 1 >= b.chapterCount) return "已读完";
        if (b.progress >= 0 && b.progress <= 1 && b.chapterCount > 0) {
            return "续读 " + (int) (b.progress * 100) + "%";
        }
        if (b.chapter >= 0) return "第 " + (b.chapter + 1) + " 章";
        return "本机";
    }

    private void open(Entry e) {
        if (e.mediaKey.length() > 0) {
            String[] p = e.mediaKey.split(":", 2);
            MediaStore.Item m = new MediaStore(this).get(p[0], p[1]);
            if (m == null) return;
            Intent mi;
            if (MediaStore.KIND_MANGA.equals(p[0])) {
                if (m.source.length() == 0 || "legado".equals(m.source)) {
                    mi = new Intent(this, ComicReaderActivity.class);
                    mi.putExtra("sourceKey", m.sourceKey);
                    mi.putExtra("url", m.url);
                    mi.putExtra("mediaId", m.id);
                } else {
                    Toast.makeText(this, "该书来自主程序同步，请到主程序阅读", Toast.LENGTH_SHORT).show();
                    return;
                }
            } else {
                mi = new Intent(this, AudioPlayerActivity.class);
                mi.putExtra("mediaId", m.id);
                mi.putExtra("bookId", m.id);
                mi.putExtra("chapterIndex", m.chapterIndex);
            }
            mi.putExtra("title", m.title);
            mi.putExtra("author", m.author);
            mi.putExtra("cover", m.cover);
            mi.putExtra("intro", m.intro);
            startActivity(mi);
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        if (e.onlineId.length() > 0) {
            i.putExtra("onlineId", e.onlineId);
            i.putExtra("title", e.title);
        } else if (e.file != null) {
            i.putExtra("path", e.file.getAbsolutePath());
            i.putExtra("title", e.title);
            if (e.imported != null) {
                i.putExtra("importChapterTitle", e.imported.chapterTitle);
                i.putExtra("importChapter", e.imported.chapter);
                i.putExtra("importChapterCount", e.imported.chapterCount);
                i.putExtra("importProgress", e.imported.progress);
            }
        } else {
            Toast.makeText(this, "这本书只有书架条目，请把同名 TXT 拷到 /sdcard/Books",
                    Toast.LENGTH_LONG).show();
            return;
        }
        startActivity(i);
    }

    private void showEntryMenu(final Entry e) {
        if (e.mediaKey.length() > 0) {
            new InkDialog(this).setTitle(e.title)
                .setItems(new String[]{"打开", "从书架移除"}, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) { open(e); return; }
                        String[] p = e.mediaKey.split(":", 2);
                        MediaStore ms = new MediaStore(MainActivity.this);
                        ms.setInShelf(p[0], p[1], false);
                        Toast.makeText(MainActivity.this, "已移出书架", Toast.LENGTH_SHORT).show();
                        reload();
                        notifyAdapter();
                    }
                }).show();
            return;
        }
        String[] items = e.onlineId.length() > 0
                ? new String[]{"在线阅读", "缓存后 20 章", "分类与分组", "设置类型", "从书架移除"}
                : new String[]{"打开阅读", "查看文件位置", "分类与分组", "设置类型", "从书架移除"};
        new InkDialog(this).setTitle(e.title)
            .setItems(items, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    if (which == 0) { open(e); return; }
                    if (which == 2) { assignBookToGroup(e); return; } // 分类与分组
                    if (which == 3) { chooseBookType(e); return; }    // 设置类型
                    int last = items.length - 1;
                    if (e.onlineId.length() > 0) {
                        if (which == 1) cacheOnline(e);
                        else if (which == last) removeOnline(e);
                    } else {
                        if (which == 1 && e.file != null) {
                            Toast.makeText(MainActivity.this,
                                    e.file.getAbsolutePath(), Toast.LENGTH_LONG).show();
                        } else if (which == last) {
                            removeLocal(e);
                        }
                    }
                }
            }).show();
    }

    /** 设置书籍内容类型（小说/漫画/听书/文学），用于书架按类型筛选。 */
    private void chooseBookType(final Entry e) {
        final String[] typeIds = {ShelfGroups.TYPE_NOVEL, ShelfGroups.TYPE_COMIC,
                ShelfGroups.TYPE_AUDIO, ShelfGroups.TYPE_LITERATURE};
        final String[] typeNames = ShelfGroups.TYPE_NAMES;
        String cur = groups.typeOf(e.key);
        int curIdx = 0;
        for (int i = 0; i < typeIds.length; i++) if (typeIds[i].equals(cur)) { curIdx = i; break; }
        new InkDialog(this).setTitle("设置「" + e.title + "」类型")
            .setSingleChoiceItems(typeNames, curIdx, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    groups.setType(e.key, typeIds[which]);
                    d.dismiss();
                    Toast.makeText(MainActivity.this, "已设为：" + typeNames[which], Toast.LENGTH_SHORT).show();
                    reload();
                }
            }).setNegativeButton("取消", null).show();
    }

    /** 顶栏切换：书架 / 浏览历史 / 已缓存，全部在当前页完成。 */
    private void selectShelfMode(int mode) {
        shelfMode = mode;
        currentCategory = ShelfGroups.ALL;
        if (shelfTabView != null) shelfTabView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, mode == 0 ? 18 : 16);
        if (histTabView != null) histTabView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, mode == 1 ? 18 : 16);
        if (cachedTabView != null) cachedTabView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, mode == 2 ? 18 : 16);
        if (shelfTabView != null) shelfTabView.setTypeface(Typeface.DEFAULT, mode == 0 ? Typeface.BOLD : Typeface.NORMAL);
        if (histTabView != null) histTabView.setTypeface(Typeface.DEFAULT, mode == 1 ? Typeface.BOLD : Typeface.NORMAL);
        if (cachedTabView != null) cachedTabView.setTypeface(Typeface.DEFAULT, mode == 2 ? Typeface.BOLD : Typeface.NORMAL);
        applyFilterAndSort();
        notifyAdapter();
        if (mode == 1) Toast.makeText(this, "按最近阅读排序", Toast.LENGTH_SHORT).show();
        if (mode == 2) Toast.makeText(this, "仅显示已缓存在线书", Toast.LENGTH_SHORT).show();
    }

    /** 书架顶部标签（书架选中加粗，其余常规）。 */
    private TextView shelfTopTab(String label, boolean selected) {
        TextView t = new TextView(this);
        t.setText(label);
        InkUI.setSp(t, selected ? 18 : 16);
        t.setTextColor(Theme.TEXT[0]);
        t.setFocusable(false);
        t.setPadding(0, dp(4), 0, dp(6));
        if (selected) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        return t;
    }

    /** 书架右上三点菜单（对齐主程序截图）。 */
    private void showShelfMoreMenu() {
        final String[] items = {
                "导入图书", "离线缓存", "切换为宫格", "切换为双列", "切换为列表",
                "排序与筛选", "分类与分组", "清除筛选", "编辑书架", "清空历史"
        };
        new InkDialog(this).setTitle("书架操作").setItems(items,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: importBooks(); break;
                            case 1: offlineCacheAll(); break;
                            case 2: setLayoutAndRebuild(3); break;
                            case 3: setLayoutAndRebuild(2); break;
                            case 4: setLayoutAndRebuild(10); break;
                            case 5: chooseSort(); break;
                            case 6: showCategoryDialog(); break;
                            case 7: clearFilter(); break;
                            case 8: toggleMulti(); break;
                            case 9: clearReadingHistory(); break;
                        }
                    }
                }).show();
    }

    private void setLayoutAndRebuild(int mode) {
        prefs.setShelfLayout(mode);
        int batchIdx = shelfView.indexOfChild(batchBar);
        if (batchIdx >= 0 && shelfView.getChildCount() > batchIdx + 1) {
            shelfView.removeViewAt(batchIdx + 1);
        }
        applyShelfLayout();
        reload();
    }

    private void importBooks() {
        int n = shelf.scanAndImport();
        reload();
        Toast.makeText(this, n > 0 ? "已导入 " + n + " 本" : "没有发现新书籍", Toast.LENGTH_SHORT).show();
    }

    private void offlineCacheAll() {
        final int onlineCount = countOnlineBooks();
        if (onlineCount == 0) {
            Toast.makeText(this, "书架暂无在线书可缓存", Toast.LENGTH_SHORT).show();
            return;
        }
        new InkDialog(this).setTitle("离线缓存")
                .setMessage("缓存书架中 " + onlineCount + " 本在线书的前 20 章？")
                .setPositiveButton("缓存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        for (Entry e : allEntries) {
                            if (e.onlineId.length() > 0) cacheOnline(e);
                        }
                        Toast.makeText(MainActivity.this, "已开始缓存 " + onlineCount + " 本在线书", Toast.LENGTH_SHORT).show();
                    }
                }).setNegativeButton("取消", null).show();
    }

    private int countOnlineBooks() {
        int onlineCount = 0;
        for (Entry e : allEntries) if (e.onlineId.length() > 0) onlineCount++;
        return onlineCount;
    }

    private void clearFilter() {
        currentCategory = ShelfGroups.ALL;
        if (searchBox != null) searchBox.setText("");
        renderCategoryRow();
        applyFilterAndSort();
        notifyAdapter();
        Toast.makeText(this, "已清除筛选", Toast.LENGTH_SHORT).show();
    }

    private void clearReadingHistory() {
        new InkDialog(this).setTitle("清空历史")
                .setMessage("仅清空本机阅读时长统计，不影响书籍与阅读进度。确定？")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        prefs.clearAllReadSeconds();
                        Toast.makeText(MainActivity.this, "已清空本机阅读统计", Toast.LENGTH_SHORT).show();
                        mineView = null; // 下次切到「我的」时重建视图刷新统计
                    }
                }).setNegativeButton("取消", null).show();
    }

    /** 浏览历史：按最近阅读排序显示，复用书架网格（仅筛选提示）。 */
    private void showReadingHistory() {
        sortMode = 0;
        currentCategory = ShelfGroups.ALL;
        applyFilterAndSort();
        notifyAdapter();
        Toast.makeText(this, "已按最近阅读排序", Toast.LENGTH_SHORT).show();
    }

    /** 已缓存：进入离线缓存页（真实列表 + 删除 + 打开阅读），不再只弹 Toast。 */
    private void showCachedBooks() {
        startActivity(new Intent(this, CachedBooksActivity.class));
    }

    private void removeOnline(final Entry e) {
        new InkDialog(this).setTitle("移除「" + e.title + "」？")
            .setMessage("书架条目与已缓存章节会一并删除。")
            .setPositiveButton("移除", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    onlineLib.remove(e.onlineId);
                    reload();
                }
            })
            .setNegativeButton("取消", null).show();
    }

    /** 本地 TXT 从书架移除：可选是否同时删除本地文件。 */
    private void removeLocal(final Entry e) {
        // 勾选框：同时删除 /sdcard/Books 里的本地 TXT 文件（默认不勾，保守）。
        final CheckBox delFile = new CheckBox(this);
        delFile.setText("同时删除本地 TXT 文件（不可恢复）");
        InkUI.setSp(delFile, 15);
        delFile.setTextColor(Theme.TEXT[0]);
        int pad = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14,
                getResources().getDisplayMetrics()));
        delFile.setPadding(pad, pad / 2, pad, pad / 2);

        new InkDialog(this).setTitle("移除「" + e.title + "」？")
            .setMessage("默认仅从书架移除，TXT 文件会保留。如需一并删除本地文件请勾选下方选项。")
            .setView(delFile)
            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    boolean deletedFile = false;
                    if (delFile.isChecked() && e.file != null && e.file.exists()) {
                        deletedFile = e.file.delete();
                    }
                    if (e.file != null) prefs.hideLocalBook(e.file.getAbsolutePath());
                    if (e.imported != null) shelf.remove(e.imported.id);
                    reload();
                    Toast.makeText(MainActivity.this,
                            deletedFile ? "已从书架移除并删除本地文件" : "已从书架移除（本地文件保留）",
                            Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("取消", null).show();
    }

    private void cacheOnline(final Entry e) {
        final OnlineLibrary.OnlineBook book = onlineLib.get(e.onlineId);
        final List<NetSource.Chapter> chapters = onlineLib.loadChapters(e.onlineId);
        if (book == null || chapters.isEmpty()) {
            Toast.makeText(this, "请先打开一次书籍以加载目录", Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.Dialog pd = InkProgress.showDeterminate(
                this, "缓存章节", 20, false);
        new AsyncTask<Void, Integer, Integer>() {
            @Override protected Integer doInBackground(Void... params) {
                return onlineLib.cacheRange(book, chapters, 0, 20,
                        new OnlineLibrary.ProgressCallback() {
                            @Override public void onProgress(int done, int total) { publishProgress(done); }
                        });
            }
            @Override protected void onProgressUpdate(Integer... v) { InkProgress.progress(pd, v[0]); }
            @Override protected void onPostExecute(Integer done) {
                pd.dismiss();
                Toast.makeText(MainActivity.this, "已缓存 " + done + " 章", Toast.LENGTH_SHORT).show();
                reload();
            }
        }.execute();
    }

    /** 宫格卡片。 */
    private final class BookAdapter extends BaseAdapter {
        private final int columns;
        BookAdapter(int columns) { this.columns = columns; }
        @Override public int getCount() { return entries.isEmpty() ? 1 : entries.size(); }
        @Override public Object getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout card;
            TextView title, sub, badge, coverText, coverBadge;
            ImageView coverImg;
            FrameLayout coverBox;
            ProgressBar bar;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof VH) {
                card = (LinearLayout) convertView;
                VH h = (VH) card.getTag();
                title = h.title; sub = h.sub; badge = h.badge; bar = h.bar;
                coverText = h.coverText; coverImg = h.coverImg; coverBox = h.coverBox;
                coverBadge = h.coverBadge;
            } else {
                card = new LinearLayout(MainActivity.this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(4), dp(6), dp(4), dp(6));
                card.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
                VH h = new VH();
                int coverH = coverHeight(columns);
                coverBox = new FrameLayout(MainActivity.this);
                coverBox.setBackgroundDrawable(InkUI.coverCardBorder());
                coverText = new TextView(MainActivity.this);
                coverText.setTextColor(Theme.TEXT[0]);
                InkUI.setSp(coverText, 30);
                coverText.setGravity(android.view.Gravity.CENTER);
                coverBox.addView(coverText, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                coverImg = new InkUI.CoverImageView(MainActivity.this);
                coverImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
                coverImg.setAdjustViewBounds(false);
                coverBox.addView(coverImg, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                // 章节进度角标（参考主程序 ShelfCoverBadge）：白底黑字、圆角，覆在封面右上角。
                coverBadge = new TextView(MainActivity.this);
                InkUI.setSp(coverBadge, columns >= 5 ? 9 : 10);
                coverBadge.setTextColor(Theme.TEXT[0]);
                coverBadge.setBackgroundColor(Theme.BG[0]);
                coverBadge.setSingleLine(true);
                coverBadge.setEllipsize(android.text.TextUtils.TruncateAt.END);
                coverBadge.setPadding(dp(4), dp(2), dp(4), dp(2));
                coverBadge.setBackgroundDrawable(coverBadgeDrawable());
                android.widget.FrameLayout.LayoutParams bp = new android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.TOP | android.view.Gravity.RIGHT);
                bp.setMargins(0, dp(3), dp(3), 0);
                coverBox.addView(coverBadge, bp);
                // 多选圆圈标记（左上）：未选中空心圆，选中黑圆白对号
                TextView checkCircle = new TextView(MainActivity.this);
                InkUI.setSp(checkCircle, 15);
                checkCircle.setGravity(android.view.Gravity.CENTER);
                checkCircle.setVisibility(View.GONE);
                android.widget.FrameLayout.LayoutParams cp = new android.widget.FrameLayout.LayoutParams(
                        dp(26), dp(26), android.view.Gravity.TOP | android.view.Gravity.LEFT);
                cp.setMargins(dp(5), dp(5), 0, 0);
                coverBox.addView(checkCircle, cp);
                h.coverText = coverText; h.coverImg = coverImg; h.coverBox = coverBox;
                h.coverBadge = coverBadge; h.checkCircle = checkCircle;
                card.addView(coverBox, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, coverH));

                title = new TextView(MainActivity.this);
                InkUI.setSp(title, columns >= 5 ? 12 : 14);
                title.setTextColor(Theme.TEXT[0]);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setMaxLines(1);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                h.title = title;
                card.addView(title, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                sub = new TextView(MainActivity.this);
                InkUI.setSp(sub, columns >= 5 ? 11 : 12);
                sub.setTextColor(Theme.TEXT[0]);
                sub.setMaxLines(1);
                sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                h.sub = sub;
                card.addView(sub, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                badge = new TextView(MainActivity.this);
                InkUI.setSp(badge, columns >= 5 ? 10 : 11);
                badge.setTextColor(Theme.TEXT[0]);
                badge.setMaxLines(1);
                h.badge = badge;
                card.addView(badge, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                bar = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
                InkUI.progress(bar);
                bar.setMax(100);
                h.bar = bar;
                card.addView(bar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
                card.setTag(h);
            }
            VH h = (VH) card.getTag();
            if (entries.isEmpty()) {
                title.setText(R.string.empty_hint);
                sub.setText(""); badge.setText("");
                coverBadge.setVisibility(View.GONE);
                coverText.setText("梨");
                coverImg.setImageBitmap(null);
                bar.setProgress(0);
                return card;
            }
            Entry e = entries.get(position);
            if (e.folder) {
                // 分类文件夹卡片：与书封面同尺寸的矢量文件夹图标 + 分类名 + N本（对齐主程序 ShelfGroupFolderTile）
                coverBox.setBackgroundDrawable(InkUI.coverCardBorder()); // 小圆角，与书籍封面一致
                coverText.setVisibility(View.GONE);
                coverImg.setVisibility(View.VISIBLE);
                // IconDrawable 的 strokeWidth 处于 scale 后的坐标系：实际笔画 = strokeWidth * (min(w,h)*contentScale/24)。
                // 此前 1.8f/0.66f 在 80dp 宽封面上等效约 4dp 粗线、52dp 大图标；改细改小对齐主程序 Lucide folder(34dp, 细线)。
                coverImg.setImageDrawable(NavIcons.get(NavIcons.FOLDER, false, 0.9f, 0.36f));
                coverImg.setColorFilter(null); // 描边图标，不填黑，避免粗黑块
                coverBadge.setVisibility(View.VISIBLE);
                coverBadge.setText(e.folderCount + " 本");
                title.setText(e.title);
                sub.setText("分类文件夹");
                badge.setVisibility(View.GONE);
                bar.setVisibility(View.GONE);
                if (h.checkCircle != null) h.checkCircle.setVisibility(View.GONE);
                return card;
            }
            coverBox.setBackgroundDrawable(InkUI.coverCardBorder()); // 普通书恢复小圆角框（convertView 复用）
            coverImg.setVisibility(View.VISIBLE);
            coverImg.setColorFilter(null);
            coverText.setVisibility(View.VISIBLE);
            coverText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(30));
            boolean picked = multiMode && selected.contains(e.key);
            card.setBackgroundColor(Theme.BG[prefs.themeIndex()]); // 不再整块涂黑，改圆圈标记
            title.setText(e.title);
            // 第X章进度移到封面右上角角标；封面下保留作者/来源一行。
            if (e.subtitle.length() > 0) {
                coverBadge.setText(e.subtitle);
                coverBadge.setVisibility(View.VISIBLE);
            } else {
                coverBadge.setVisibility(View.GONE);
            }
            sub.setText(e.tag);
            badge.setVisibility(View.GONE);
            bar.setProgress(e.progress > 0 ? e.progress : 0);
            coverText.setText(e.title.length() > 0 ? e.title.substring(0, 1) : "书");
            coverImg.setTag(e.key);
            coverImg.setImageBitmap(null);
            if (e.coverUrl.length() > 0) coverLoader.load(coverImg, e.key, e.coverUrl);

            // 多选模式：保留封面下文字信息，只在左上角叠加圆圈，避免滑动时条目高度跳变/错乱。
            title.setVisibility(View.VISIBLE);
            sub.setVisibility(View.VISIBLE);
            bar.setVisibility(View.VISIBLE);
            if (e.subtitle.length() > 0) {
                coverBadge.setText(e.subtitle);
                coverBadge.setVisibility(View.VISIBLE);
            }
            if (multiMode) {
                TextView circle = h.checkCircle;
                circle.setVisibility(View.VISIBLE);
                if (picked) {
                    circle.setText("✓");
                    circle.setTextColor(Theme.BG[0]);
                    circle.setBackgroundDrawable(checkCircleDrawable(true));
                } else {
                    circle.setText("");
                    circle.setTextColor(Theme.TEXT[0]);
                    circle.setBackgroundDrawable(checkCircleDrawable(false));
                }
            } else if (h.checkCircle != null) {
                h.checkCircle.setVisibility(View.GONE);
            }
            return card;
        }

        /** 多选圆圈标记：选中=黑底白对号，未选中=白底黑圈空心。 */
        private android.graphics.drawable.Drawable checkCircleDrawable(boolean checked) {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            d.setColor(checked ? Theme.TEXT[0] : Theme.BG[0]);
            d.setStroke(2, Theme.TEXT[0]);
            return d;
        }

        /** 封面角标背景：白底、1px 黑框、圆角 4dp（对齐主程序 ShelfCoverBadge）。 */
        private android.graphics.drawable.Drawable coverBadgeDrawable() {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(Theme.BG[0]);
            d.setCornerRadius(dp(4));
            d.setStroke(1, Theme.LINE[0]);
            return d;
        }

        private final class VH {
            TextView coverText, title, badge, sub, coverBadge;
            TextView checkCircle; // 多选圆圈：未选中空心 ○ / 选中黑底白 ✓
            ImageView coverImg;
            FrameLayout coverBox;
            ProgressBar bar;
        }
    }

    /** 列表卡片（每行书名/副标题/进度）。 */
    private final class ListAdapter extends BaseAdapter {
        @Override public int getCount() { return entries.isEmpty() ? 1 : entries.size(); }
        @Override public Object getItem(int p) { return entries.get(p); }
        @Override public long getItemId(int p) { return p; }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView t, s, tag;
            ProgressBar bar;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof String) {
                row = (LinearLayout) convertView;
                t = (TextView) row.getChildAt(0);
                s = (TextView) row.getChildAt(1);
                tag = (TextView) row.getChildAt(2);
                bar = (ProgressBar) row.getChildAt(3);
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(8), dp(14), dp(8));
                t = new TextView(MainActivity.this);
                InkUI.setSp(t, 16);
                t.setTextColor(Theme.TEXT[0]);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                s = new TextView(MainActivity.this);
                InkUI.setSp(s, 13);
                s.setTextColor(Theme.TEXT[0]);
                tag = new TextView(MainActivity.this);
                InkUI.setSp(tag, 12);
                tag.setTextColor(Theme.TEXT[0]);
                bar = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
                InkUI.progress(bar);
                bar.setMax(100);
                row.addView(t); row.addView(s); row.addView(tag);
                row.addView(bar, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
                row.setTag("vh");
            }
            if (entries.isEmpty()) { t.setText(R.string.empty_hint); s.setText(""); tag.setText(""); bar.setProgress(0); return row; }
            Entry e = entries.get(position);
            if (e.folder) {
                row.setBackgroundColor(Theme.BG[prefs.themeIndex()]);
                t.setText("[分类] " + e.title);
                s.setText("点击进入，查看该分类下的书籍");
                tag.setText(e.folderCount + " 本");
                bar.setVisibility(View.GONE);
                return row;
            }
            bar.setVisibility(View.VISIBLE);
            row.setBackgroundColor(multiMode && selected.contains(e.key)
                    ? Theme.LINE[0] : Theme.BG[prefs.themeIndex()]);
            t.setText(e.title);
            s.setText(e.subtitle);
            tag.setText(e.tag);
            bar.setProgress(e.progress > 0 ? e.progress : 0);
            return row;
        }
    }

    private int coverHeight(int columns) {
        int usable = getResources().getDisplayMetrics().widthPixels - dp(28) - dp(10) * (columns - 1);
        int colW = usable / columns;
        return Math.round(colW * 1.4f);
    }

    @Override
    public void onBackPressed() {
        // 无物理返回键设备：底部页签即导航；书架/首页/我的之间回退到首页。
        if (currentTab != TAB_HOME) switchTab(TAB_HOME);
        else super.onBackPressed();
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
