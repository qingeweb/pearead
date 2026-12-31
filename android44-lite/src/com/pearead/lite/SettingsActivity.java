package com.pearead.lite;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 设置主页（一级页面跳转，不再用弹窗罗列所有项）。
 * 点击每项进入对应子页 / 子 Activity；WebDAV 与默认页在本 Activity 内切换视图。
 * 纯黑白墨水屏样式。
 */
public class SettingsActivity extends Activity {

    private Prefs prefs;
    private SyncService sync;
    private LinearLayout root;          // 主列表容器
    private LinearLayout mainPage;      // 主列表
    private ScrollView scroll;
    private android.widget.EditText searchBox;
    private View headerView;            // 顶部标题栏（过滤时保留）
    private TextView noResultView;      // 搜索无结果提示
    private LinearLayout currentGroup;  // 当前分组卡片（row 加入其中）

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("");
        prefs = new Prefs(this);
        sync = new SyncService(this);
        // 进入设置页不自动弹软键盘（搜索框点一下才会弹）
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);

        scroll = new ScrollView(this);
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);
        root.setPadding(dp(16), dp(6), dp(16), dp(28));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        buildMainPage();
        InkUI.apply(this);
        // InkUI.apply 会给所有 EditText 套外框，这里搜索框外框已由父容器统一绘制
        if (searchBox != null) {
            searchBox.setBackgroundColor(0x00000000);
            searchBox.setPadding(dp(8), dp(4), 0, dp(4));
        }
    }

    private void buildMainPage() {
        mainPage = new LinearLayout(this);
        mainPage.setOrientation(LinearLayout.VERTICAL);

        // 统一顶栏：大返回键 + 大标题，与备份导入页一致
        LinearLayout header = InkUI.pageHeader(this, "应用设置");
        headerView = header;
        mainPage.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 搜索设置项（对齐主程序）：真实过滤，输入关键词隐藏不匹配的分项
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        searchBar.setBackgroundDrawable(InkUI.outlinePill());
        searchBar.setPadding(dp(12), dp(6), dp(12), dp(6));
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageDrawable(NavIcons.get(NavIcons.SEARCH, false, 1.9f, 0.82f));
        searchBar.addView(searchIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        searchBox = new android.widget.EditText(this);
        searchBox.setHint("搜索设置项...");
        InkUI.setSp(searchBox, 15);
        searchBox.setTextColor(Theme.TEXT[0]);
        searchBox.setHintTextColor(Theme.TEXT[0]);
        searchBox.setBackgroundColor(0x00000000);
        searchBox.setPadding(dp(8), dp(4), 0, dp(4));
        searchBox.setSingleLine(true);
        searchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { filterSettings(s.toString()); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        searchBar.addView(searchBox, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        mainPage.addView(searchBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        section(mainPage, "同步与数据");
        row(mainPage, "默认页面", prefs.defaultPage() == 1 ? "书架" : "首页（书城）", NavIcons.HOME, new Runnable() {
            @Override public void run() { chooseDefaultPage(); }
        });
        row(mainPage, "备份导入", "备份恢复 · WebDAV 多端同步 · 自动清理", NavIcons.CLOUD, new Runnable() {
            @Override public void run() {
                startActivity(new Intent(SettingsActivity.this, BackupImportActivity.class));
            }
        });

        section(mainPage, "阅读");
        row(mainPage, "阅读设置", "字号、行距、边距、点击区域", NavIcons.TYPE, new Runnable() {
            @Override public void run() { startActivity(new Intent(SettingsActivity.this, ReaderSettingsActivity.class)); }
        });
        row(mainPage, "阅读统计", "时长、连续天数、书架排行", NavIcons.CHART, new Runnable() {
            @Override public void run() { startActivity(new Intent(SettingsActivity.this, StatsActivity.class)); }
        });

        section(mainPage, "书源与书城");
        row(mainPage, "书源管理", "导入 / 管理书源", NavIcons.SHELF, new Runnable() {
            @Override public void run() { startActivity(new Intent(SettingsActivity.this, LegadoSourceActivity.class)); }
        });
        row(mainPage, "书城搜索", "按书源搜索在线书", NavIcons.SEARCH, new Runnable() {
            @Override public void run() { startActivity(new Intent(SettingsActivity.this, NetSearchActivity.class)); }
        });

        section(mainPage, "更新");
        row(mainPage, "检查更新", "lite 新版 · 上游核心状态 · 镜像加速", NavIcons.CLOUD, new Runnable() {
            @Override public void run() { showUpdateCheck(); }
        });

        TextView about = new TextView(this);
        about.setText("梨子阅读 · lite版");
        InkUI.setSp(about, 13);
        about.setTextColor(Theme.TEXT[0]);
        about.setPadding(0, dp(20), 0, dp(4));
        mainPage.addView(about);

        noResultView = new TextView(this);
        noResultView.setText("没有匹配的设置项");
        InkUI.setSp(noResultView, 14);
        noResultView.setTextColor(Theme.TEXT[0]);
        noResultView.setPadding(dp(2), dp(18), dp(2), dp(8));
        noResultView.setTag("NO_RESULT");
        noResultView.setVisibility(View.GONE);
        mainPage.addView(noResultView);

        root.addView(mainPage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void chooseDefaultPage() {
        final String[] labels = {"首页（书城）", "书架"};
        new InkDialog(this).setTitle("打开软件默认显示")
                .setSingleChoiceItems(labels, prefs.defaultPage(), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        prefs.setDefaultPage(which);
                        d.dismiss();
                        Toast.makeText(SettingsActivity.this, "已设为：" + labels[which], Toast.LENGTH_SHORT).show();
                    }
                }).setNegativeButton("取消", null).show();
    }

    /** 与主程序一致的软件内检查更新：蓝奏云 lite 新版 + 上游核心状态（国内镜像优先）。 */
    private void showUpdateCheck() {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在检查更新（国内镜像优先）…");
        pd.setCancelable(false);
        pd.show();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                final LiteUpstreamUpdater.Status status = LiteUpstreamUpdater.check(SettingsActivity.this);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!isFinishing()) {
                            try { pd.dismiss(); } catch (Exception ignored) {}
                        }
                        if (isFinishing()) return;
                        StringBuilder msg = new StringBuilder();
                        msg.append("当前 lite 版本：").append(status.currentVersion).append("\n");
                        if (status.liteUpdateAvailable && status.liteResult != null) {
                            msg.append("发现新版：").append(status.liteResult.version)
                                    .append("（").append(status.liteResult.size).append("）\n");
                        } else {
                            msg.append("lite 已是最新版\n");
                        }
                        InkDialog d = new InkDialog(SettingsActivity.this)
                                .setTitle("检查更新")
                                .setMessage(msg.toString().trim())
                                .setNegativeButton("关闭", null);
                        if (status.liteUpdateAvailable && status.liteResult != null) {
                            final LanzouUpdate.Result target = status.liteResult;
                            d.setPositiveButton("下载安装", new DialogInterface.OnClickListener() {
                                @Override public void onClick(DialogInterface dialog, int which) {
                                    LanzouUpdate.installApkAsync(SettingsActivity.this, target);
                                }
                            });
                        }
                        AlertDialog shown = d.show();
                        // 底部两个按钮之间留出明显间距，避免贴在一起
                        int gap = dp(10);
                        View btn1 = shown.findViewById(android.R.id.button1);
                        View btn2 = shown.findViewById(android.R.id.button2);
                        if (btn1 != null && btn2 != null) {
                            setButtonGap(btn1, 0, gap);
                            setButtonGap(btn2, gap, 0);
                        }
                    }
                });
            }
        }, "lite-update-check").start();
    }

    /** 创建带细框的卡片容器（不显示分组标题，直接列设置项）。 */
    private void section(LinearLayout parent, String text) {
        // 分组之间用一段间距分隔，替代原来的模块标题文字
        if (parent.getChildCount() > 0) {
            View gap = new View(this);
            gap.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(12)));
            parent.addView(gap);
        }

        LinearLayout group = new LinearLayout(this);
        group.setTag("SEC_G:" + text);
        group.setOrientation(LinearLayout.VERTICAL);
        group.setBackgroundDrawable(InkUI.border());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        group.setLayoutParams(glp);
        parent.addView(group);
        currentGroup = group;
    }

    /** 按关键词过滤设置项：隐藏不匹配的分项与整组（对齐主程序搜索框功能）。 */
    private void filterSettings(String q) {
        String query = q == null ? "" : q.trim().toLowerCase(Locale.CHINA);
        boolean matched = false;
        for (int i = 0; i < mainPage.getChildCount(); i++) {
            View child = mainPage.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof String && ((String) tag).startsWith("SEC_G:")) {
                LinearLayout group = (LinearLayout) child;
                String secName = ((String) tag).substring(6);
                boolean anyMatch = false;
                for (int j = 0; j < group.getChildCount(); j++) {
                    View row = group.getChildAt(j);
                    Object rt = row.getTag();
                    boolean match = true;
                    if (rt instanceof String && ((String) rt).startsWith("ROW:")) {
                        match = query.isEmpty() || ((String) rt).substring(4).toLowerCase(Locale.CHINA).contains(query);
                        row.setVisibility(match ? View.VISIBLE : View.GONE);
                        if (match) anyMatch = true;
                    }
                }
                group.setVisibility(anyMatch ? View.VISIBLE : View.GONE);
                matched |= anyMatch;
                // 对应分组标题同步显隐
                for (int k = 0; k < mainPage.getChildCount(); k++) {
                    View t = mainPage.getChildAt(k);
                    Object tt = t.getTag();
                    if (tt instanceof String && ((String) tt).equals("SEC_T:" + secName)) {
                        t.setVisibility(anyMatch ? View.VISIBLE : View.GONE);
                    }
                }
            } else if (child != searchBox && child != headerView
                    && !(tag instanceof String && ((String) tag).startsWith("SEC_T:"))
                    && !"NO_RESULT".equals(tag)) {
                // 搜索时把不属于分组的开关/署名也隐藏，避免留下看似无关的孤岛
                child.setVisibility(query.isEmpty() ? View.VISIBLE : View.GONE);
            }
        }
        if (noResultView != null) {
            noResultView.setVisibility(!query.isEmpty() && !matched ? View.VISIBLE : View.GONE);
        }
    }

    /** 一行设置项：图标框 + 标题 + 副标题 + 右箭头，组内分隔线，点击进入。 */
    private void row(LinearLayout parent, String label, String value, Runnable onClick) {
        row(parent, label, value, null, onClick);
    }

    /** 带自绘图形图标的一行设置项（对齐主程序 Lucide 图标，零图片资源）。 */
    private void row(LinearLayout parent, String label, String value, String iconType, Runnable onClick) {
        LinearLayout target = currentGroup != null ? currentGroup : parent;
        if (target.getChildCount() > 0) {
            View sep = new View(this);
            sep.setBackgroundColor(Theme.LINE[0]);
            target.addView(sep, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        box.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setTag("ROW:" + label + "|" + (value == null ? "" : value));

        // 图标框：自绘图形图标（对齐主程序 Lucide 风格，纯黑白、零资源依赖）
        View icon;
        if (iconType != null) {
            ImageView iv = new ImageView(this);
            // 设置页图标：更细的描边(1.4f)+更小的内容占比(0.76)，轮廓轻盈不笨重
            iv.setImageDrawable(NavIcons.get(iconType, false, 1.4f, 0.76f));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon = iv;
        } else {
            TextView tv = new TextView(this);
            tv.setText(label.substring(0, 1));
            InkUI.setSp(tv, 15);
            tv.setTextColor(Theme.TEXT[0]);
            tv.setGravity(Gravity.CENTER);
            icon = tv;
        }
        icon.setBackgroundDrawable(InkUI.outlinePill());
        box.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        textBox.setPadding(dp(12), 0, 0, 0);
        TextView t = new TextView(this);
        InkUI.setSp(t, 16);
        t.setText(label);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        textBox.addView(t);
        TextView v = new TextView(this);
        InkUI.setSp(v, 12);
        v.setText(value == null ? "" : value);
        v.setTextColor(Theme.TEXT[0]);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textBox.addView(v);
        box.addView(textBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(this);
        InkUI.setSp(arrow, 18);
        arrow.setText("›");
        arrow.setTextColor(Theme.TEXT[0]);
        box.addView(arrow);
        box.setFocusable(false);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { onClick.run(); }
        });
        target.addView(box);
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    /** 给 AlertDialog 底部按钮加左右外边距，拉开相邻按钮间距。 */
    private static void setButtonGap(View button, int leftDpPx, int rightDpPx) {
        ViewGroup.LayoutParams lp = button.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams mlp = (LinearLayout.LayoutParams) lp;
            mlp.leftMargin += leftDpPx;
            mlp.rightMargin += rightDpPx;
            button.setLayoutParams(mlp);
        }
    }
}
