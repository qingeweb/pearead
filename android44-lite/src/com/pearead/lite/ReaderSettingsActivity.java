package com.pearead.lite;

import android.app.Activity;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 阅读设置：主程序 ReaderSettings 页面在 4.4/Canvas 能力内的完整复刻。
 *  v0.25 起改为「主页 + 二级子页」结构：字体 / 排版 / 外观与操作 / 墨水屏。
 *  自动阅读间隔已移到正文阅读页（即开即用），不再放在设置里。 */
public class ReaderSettingsActivity extends Activity {

    private Prefs prefs;
    private LinearLayout root;
    private ScrollView scroll;
    private boolean inSubPage = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("阅读设置");
        prefs = new Prefs(this);

        scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(32));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        InkUI.apply(this);

        showHome();
    }

    /** 主页：四个功能入口，各自显示当前摘要。 */
    private void showHome() {
        inSubPage = false;
        root.removeAllViews();
        root.addView(InkUI.pageHeader(this, "阅读设置"),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        section(root, "阅读偏好");

        row(root, "字体", fontSummary(), new Runnable() {
            @Override public void run() { showSub("字体", 0); }
        });
        row(root, "排版", layoutSummary(), new Runnable() {
            @Override public void run() { showSub("排版", 1); }
        });
        row(root, "外观与操作", appearanceSummary(), new Runnable() {
            @Override public void run() { showSub("外观与操作", 2); }
        });
        row(root, "墨水屏", einkSummary(), new Runnable() {
            @Override public void run() { showSub("墨水屏", 3); }
        });
        InkUI.apply(root);
    }

    private String fontSummary() {
        return prefs.fontName() + " · " + prefs.fontScalePercent() + "%";
    }

    private String layoutSummary() {
        return "字号 " + prefs.textSize() + " · 行距 " + prefs.lineSpacing()
                + (prefs.boldText() ? " · 加粗" : "");
    }

    private String appearanceSummary() {
        return Prefs.TURN_LABELS[prefs.pageTurn()];
    }

    private String einkSummary() {
        return prefs.einkFollowSystem() ? "全刷跟随系统"
                : "自定义 " + prefs.einkRefreshInterval() + " 页";
    }

    /** 二级子页：which 0=字体 1=排版 2=外观与操作 3=墨水屏。 */
    private void showSub(String title, int which) {
        inSubPage = true;
        root.removeAllViews();
        root.addView(subHeader(title),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        switch (which) {
            case 0: buildFontPage(); break;
            case 1: buildLayoutPage(); break;
            case 2: buildAppearancePage(); break;
            case 3: buildEinkPage(); break;
            default: break;
        }
        InkUI.apply(root);
    }

    /** 子页顶栏：复用全局统一顶栏（返回键位置与书城搜索等所有页面完全一致），点击回主页。 */
    private LinearLayout subHeader(String title) {
        return InkUI.pageHeader(this, title, new Runnable() {
            @Override public void run() { showHome(); }
        });
    }

    // ---------- 二级页内容 ----------

    private void buildFontPage() {
        section(root, "字体");
        row(root, "字体", prefs.fontName(), new Runnable() {
            @Override public void run() { pickFont(root); }
        });
        row(root, "全局字体百分比", prefs.fontScalePercent() + "%", new Runnable() {
            @Override public void run() { pickFontScale(root); }
        });
        row(root, "清除字体缓存并应用全局字体", "如字体未生效可点此", new Runnable() {
            @Override public void run() {
                InkUI.resetFontCache();
                InkUI.initFontScale(ReaderSettingsActivity.this);
                InkUI.apply(getWindow().getDecorView());
                Toast.makeText(ReaderSettingsActivity.this, "已刷新全局字体", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void buildLayoutPage() {
        section(root, "排版");
        row(root, "字号", String.valueOf(prefs.textSize()), new Runnable() {
            @Override public void run() {
                new SizeStepper(ReaderSettingsActivity.this, "字号", prefs.textSize(), 5, 50,
                        new SizeStepper.Listener() {
                            @Override public void onValue(int value) {
                                prefs.setTextSize(value);
                                refresh(root);
                            }
                        }).show();
            }
        });
        row(root, "行距", String.valueOf(prefs.lineSpacing()), new Runnable() {
            @Override public void run() {
                new FloatStepper(ReaderSettingsActivity.this, "行距", prefs.lineSpacing(),
                        1.0f, 3.0f, 0.05f, "", new FloatStepper.Listener() {
                            @Override public void onValue(float v) {
                                prefs.setLineSpacing(v);
                                refresh(root);
                            }
                        }).show();
            }
        });
        row(root, "段距", String.valueOf(prefs.paragraphSpacing()), new Runnable() {
            @Override public void run() {
                new FloatStepper(ReaderSettingsActivity.this, "段距", prefs.paragraphSpacing(),
                        0f, 3.0f, 0.05f, "", new FloatStepper.Listener() {
                            @Override public void onValue(float v) {
                                prefs.setParagraphSpacing(v);
                                refresh(root);
                            }
                        }).show();
            }
        });
        row(root, "左右边距", prefs.marginH() + " px", new Runnable() {
            @Override public void run() {
                new FloatStepper(ReaderSettingsActivity.this, "左右边距", prefs.marginH(),
                        0f, 80f, 2f, " px", new FloatStepper.Listener() {
                            @Override public void onValue(float v) {
                                prefs.setMarginH((int) v);
                                refresh(root);
                            }
                        }).show();
            }
        });
        row(root, "上边距", prefs.marginTop() + " px", new Runnable() {
            @Override public void run() {
                new FloatStepper(ReaderSettingsActivity.this, "上边距", prefs.marginTop(),
                        0f, 80f, 2f, " px", new FloatStepper.Listener() {
                            @Override public void onValue(float v) {
                                prefs.setMarginTop((int) v);
                                refresh(root);
                            }
                        }).show();
            }
        });
        row(root, "下边距", prefs.marginBottom() + " px", new Runnable() {
            @Override public void run() {
                new FloatStepper(ReaderSettingsActivity.this, "下边距", prefs.marginBottom(),
                        0f, 80f, 2f, " px", new FloatStepper.Listener() {
                            @Override public void onValue(float v) {
                                prefs.setMarginBottom((int) v);
                                refresh(root);
                            }
                        }).show();
            }
        });
        toggle(root, "字体加粗", prefs.boldText(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) {
                prefs.setBoldText(v);
            }
        });
        toggle(root, "首行缩进", prefs.firstLineIndent(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setFirstLineIndent(v); }
        });
        toggle(root, "两端对齐", prefs.justifyText(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setJustifyText(v); }
        });
        toggle(root, "显示页眉", prefs.showHeader(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setShowHeader(v); }
        });
        toggle(root, "显示页码", prefs.showFooter(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setShowFooter(v); }
        });
        toggle(root, "底部状态栏", prefs.showReaderStatus(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setShowReaderStatus(v); }
        });
    }

    private void buildAppearancePage() {
        section(root, "外观与操作");
        row(root, "阅读背景", "墨水屏（固定）", null);
        row(root, "翻页动画", Prefs.TURN_LABELS[prefs.pageTurn()], new Runnable() {
            @Override public void run() { pickIndex(root, "翻页动画", Prefs.TURN_LABELS,
                    prefs.pageTurn(), new ValueSetter() {
                        @Override public void set(int v) { prefs.setPageTurn(v); refresh(root); }
                    }); }
        });
        row(root, "点击区域（九宫格）", configuredZonesHint(), new Runnable() {
            @Override public void run() { editTapZones(root); }
        });
        toggle(root, "音量键翻页", prefs.volumeKeyTurn(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setVolumeKeyTurn(v); }
        });
        toggle(root, "屏幕常亮", prefs.keepScreenOn(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setKeepScreenOn(v); }
        });
        toggle(root, "章末自动连读", prefs.continuousReading(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setContinuousReading(v); }
        });
    }

    private void buildEinkPage() {
        section(root, "墨水屏");
        toggle(root, "全刷跟随系统", prefs.einkFollowSystem(), new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean v) { prefs.setEinkFollowSystem(v); }
        });
        row(root, "自定义全刷间隔", prefs.einkRefreshInterval() + " 页", new Runnable() {
            @Override public void run() { pickNumber(root, "全刷间隔", new int[]{0,2,5,10,20,50},
                    prefs.einkRefreshInterval(), new ValueSetter() {
                        @Override public void set(int v) { prefs.setEinkRefreshInterval(v); refresh(root); }
                    }); }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (root != null) refresh(root);
    }

    @Override
    public void onBackPressed() {
        // 在二级页按返回键回主页，主页再按才退出。
        if (inSubPage) { showHome(); return; }
        super.onBackPressed();
    }

    // ---------- 通用组件 ----------

    private interface ValueSetter { void set(int value); }

    private void refresh(LinearLayout container) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View v = container.getChildAt(i);
            if (v.getTag() instanceof String) {
                String key = (String) v.getTag();
                TextView value = (TextView) v.findViewWithTag("value_" + key);
                if (value == null) continue;
                value.setText(valueOf(key));
            }
        }
    }

    private String valueOf(String key) {
        if ("字体".equals(key)) return prefs.fontName();
        if ("全局字体百分比".equals(key)) return prefs.fontScalePercent() + "%";
        if ("清除字体缓存并应用全局字体".equals(key)) return "如字体未生效可点此";
        if ("字号".equals(key)) return String.valueOf(prefs.textSize());
        if ("字体加粗".equals(key)) return prefs.boldText() ? "已开启" : "关闭";
        if ("行距".equals(key)) return String.valueOf(prefs.lineSpacing());
        if ("段距".equals(key)) return String.valueOf(prefs.paragraphSpacing());
        if ("左右边距".equals(key)) return prefs.marginH() + " px";
        if ("上边距".equals(key)) return prefs.marginTop() + " px";
        if ("下边距".equals(key)) return prefs.marginBottom() + " px";
        if ("阅读背景".equals(key)) return "墨水屏（固定）";
        if ("翻页动画".equals(key)) return Prefs.TURN_LABELS[prefs.pageTurn()];
        if ("点击区域（九宫格）".equals(key)) return configuredZonesHint();
        if ("自定义全刷间隔".equals(key)) return prefs.einkRefreshInterval() + " 页";
        return "";
    }

    private String configuredZonesHint() {
        int[] zones = prefs.tapZones();
        int menu = 0;
        for (int z : zones) if (z == Prefs.ZONE_MENU) menu++;
        return "9 区 · " + menu + " 个菜单区";
    }

    private void section(LinearLayout container, String title) {
        TextView t = new TextView(this);
        t.setText(title);
        InkUI.setSp(t, 17);
        t.setTextColor(Theme.TEXT[0]);
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(dp(2), dp(16), 0, dp(6));
        container.addView(t);
    }

    /** 二级设置行：图标胶囊 + 标题 + 当前值 + 箭头，圆角细框。 */
    private void row(LinearLayout container, String label, String value, Runnable onClick) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setTag(label);
        box.setBackgroundDrawable(InkUI.outlinePill());
        box.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.bottomMargin = dp(6);
        box.setLayoutParams(boxLp);

        TextView icon = new TextView(this);
        icon.setText(label.length() > 0 ? label.substring(0, 1) : "设");
        InkUI.setSp(icon, 14);
        icon.setTextColor(Theme.TEXT[0]);
        icon.setBackgroundDrawable(InkUI.outlinePill());
        icon.setGravity(Gravity.CENTER);
        box.addView(icon, new LinearLayout.LayoutParams(dp(32), dp(32)));

        TextView l = new TextView(this);
        l.setText(label);
        InkUI.setSp(l, 15);
        l.setTextColor(Theme.TEXT[0]);
        l.setTypeface(l.getTypeface(), android.graphics.Typeface.BOLD);
        l.setPadding(dp(10), 0, 0, 0);
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(l);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTag("value_" + label);
        InkUI.setSp(v, 12);
        v.setTextColor(Theme.TEXT[0]);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(v, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(this);
        arrow.setText("›");
        InkUI.setSp(arrow, 16);
        arrow.setTextColor(Theme.TEXT[0]);
        arrow.setPadding(dp(8), 0, 0, 0);
        box.addView(arrow);

        if (onClick != null) {
            box.setFocusable(false);
            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) { onClick.run(); }
            });
        }
        container.addView(box);
    }

    /** 按钮开关：整行可点，开=黑底白字、关=白底黑框，与排版设置弹窗一致。 */
    private void toggle(LinearLayout container, final String label, boolean checked,
                        final CompoundButton.OnCheckedChangeListener listener) {
        final Button b = new Button(this);
        b.setTag("keep_inverse");
        b.setFocusable(false);
        InkUI.setSp(b, 15);
        b.setMinHeight(dp(42));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        final boolean[] on = {checked};
        final Runnable refresh = new Runnable() {
            @Override public void run() {
                android.graphics.drawable.GradientDrawable d =
                        new android.graphics.drawable.GradientDrawable();
                d.setCornerRadius(dp(10));
                if (on[0]) {
                    d.setColor(Theme.TEXT[0]);
                    d.setStroke(1, Theme.TEXT[0]);
                    b.setTextColor(Theme.BG[0]);
                } else {
                    d.setColor(Theme.BG[0]);
                    d.setStroke(1, Theme.LINE[0]);
                    b.setTextColor(Theme.TEXT[0]);
                }
                b.setBackgroundDrawable(d);
                b.setText(label + "    " + (on[0] ? "开" : "关"));
            }
        };
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                on[0] = !on[0];
                refresh.run();
                listener.onCheckedChanged(null, on[0]);
            }
        });
        refresh.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        b.setLayoutParams(lp);
        container.addView(b);
    }

    private int dp(float v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void pickFont(final LinearLayout container) {
        final java.util.List<String[]> fonts = Prefs.fontFiles();
        String[] names = new String[fonts.size()];
        for (int i = 0; i < fonts.size(); i++) names[i] = fonts.get(i)[1];
        new InkDialog(this).setTitle("字体")
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    String path = fonts.get(which)[0];
                    if (path.length() > 0 && !new java.io.File(path).exists()) {
                        Toast.makeText(ReaderSettingsActivity.this, "字体文件不存在", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.setFontPath(path);
                    prefs.setFontName(fonts.get(which)[1]);
                    InkUI.resetFontCache();
                    refresh(container);
                }
            }).show();
    }

    private void pickFontScale(final LinearLayout container) {
        final int[] values = {80, 90, 100, 110, 120, 130, 140, 150, 160};
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] + "%";
        int cur = prefs.fontScalePercent(), sel = 2;
        for (int i = 0; i < values.length; i++) if (values[i] == cur) sel = i;
        new InkDialog(this).setTitle("软件全局字体百分比")
            .setSingleChoiceItems(labels, sel, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    prefs.setFontScalePercent(values[which]);
                    InkUI.initFontScale(ReaderSettingsActivity.this);
                    d.dismiss();
                    // 重建当前子页，让新的全局字号立即生效。
                    showSub("字体", 0);
                }
            }).show();
    }

    private void pickIndex(LinearLayout container, String title, String[] labels,
                           int current, final ValueSetter setter) {
        new InkDialog(this).setTitle(title)
            .setSingleChoiceItems(labels, current, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    setter.set(which);
                    d.dismiss();
                }
            }).show();
    }

    private void pickNumber(LinearLayout container, String title, final int[] values,
                            int current, final ValueSetter setter) {
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = values[i] == 0 ? "关闭" : String.valueOf(values[i]);
        int selected = 0;
        for (int i = 0; i < values.length; i++) if (values[i] == current) selected = i;
        new InkDialog(this).setTitle(title)
            .setSingleChoiceItems(labels, selected, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    setter.set(values[which]);
                    d.dismiss();
                }
            }).show();
    }

    /** 九宫格点击区域：每格循环切换动作，至少保留一个菜单区。 */
    private void editTapZones(final LinearLayout container) {
        final int[] zones = prefs.tapZones();
        final String[] names = Prefs.ZONE_LABELS;
        StringBuilder b = new StringBuilder("点击九宫格中的格子切换动作：\n");
        for (int i = 0; i < 9; i++) {
            b.append(i / 3 + 1).append("行").append(i % 3 + 1).append("列：")
             .append(names[zones[i] < names.length ? zones[i] : 0]).append("\n");
        }
        new InkDialog(this).setTitle("点击区域（九宫格）")
            .setMessage(b.toString())
            .setPositiveButton("编辑", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { editZoneAt(container, zones, 0); }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void editZoneAt(final LinearLayout container, final int[] zones, final int index) {
        if (index >= 9) {
            prefs.setTapZones(zones);
            refresh(container);
            return;
        }
        new InkDialog(this)
            .setTitle("第 " + (index / 3 + 1) + " 行 第 " + (index % 3 + 1) + " 列")
            .setItems(Prefs.ZONE_LABELS, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    zones[index] = which;
                    editZoneAt(container, zones, index + 1);
                }
            }).show();
    }
}
