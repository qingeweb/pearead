package com.pearead.lite;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * 墨水屏 UI 统一处理：纯白底、纯黑字、纯黑框线；无按压渐变/涟漪、无滚动缓存残影。
 * 所有字号用 sp，保证在 300dpi 墨水屏上可读。
 * 统一在此处承载「全局字体」：任何 TextView 只要经过 setSp/button/text 或
 * applyFont()，就会套用用户在「阅读设置→字体」里选定的字体（第11项）。
 */
final class InkUI {

    // 全局字体缓存：字体文件较大，用静态单例避免每次 inflate 都重新解析。
    private static Typeface cachedFont;
    private static String cachedFontPath = "";
    private static boolean fontPrefLoaded = false;
    private static String fontPrefPath = "";
    // 全局字体百分比：影响所有走 setSp 的 UI 文字（阅读正文由 PageView 自行排版，不受影响）。
    // NaN 表示尚未初始化，setSp 会按当前 Context 惰性读取一次。
    private static float fontScale = Float.NaN;

    /** 从 Prefs 刷新全局字体百分比（页面 onCreate / 设置变更后调用）。 */
    static void initFontScale(Context c) {
        try { fontScale = new Prefs(c).fontScalePercent() / 100f; }
        catch (Exception ignored) { fontScale = 1.0f; }
    }

    static void apply(Activity activity) {
        initFontScale(activity);
        if (activity.getActionBar() != null) {
            activity.getActionBar().setBackgroundDrawable(new ColorDrawable(Theme.BG[0]));
        }
        View root = activity.getWindow().getDecorView();
        apply(root);
    }

    static void apply(View v) {
        if (v == null) return;
        // 反色按钮（黑底白字，如「开始阅读」）用 tag 标记，跳过全局文字色覆盖，
        // 否则 text() 会把白字改成黑字导致黑底黑字看不见。
        if ("keep_inverse".equals(v.getTag())) {
            applyFont(v);
            return;
        }
        // CheckBox 继承自 Button，必须先判 CheckBox，否则会被 button() 套上
        // 圆角按钮背景与内边距，黑白勾选框就会压在边框左上角错位。
        if (v instanceof CheckBox) check((CheckBox) v);
        else if (v instanceof Button) button((Button) v);
        else if (v instanceof EditText) edit((EditText) v);
        else if (v instanceof AbsListView) list((AbsListView) v);
        else if (v instanceof TextView) text((TextView) v);
        applyFont(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) apply(g.getChildAt(i));
        }
    }

    /** 仅递归套用全局字体，不改背景/字号——供动态构建的自定义 View 收尾调用。 */
    static void applyFont(View v) {
        if (v == null) return;
        if (v instanceof TextView) {
            Typeface f = font(v.getContext());
            if (f != null) ((TextView) v).setTypeface(f);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyFont(g.getChildAt(i));
        }
    }

    /** 读取用户选定字体（null 表示系统默认）。 */
    static Typeface font(Context c) {
        // 低配机启动优化：字体路径 SP 只读一次，避免每个 TextView 都创建 Prefs 读 SP。
        if (!fontPrefLoaded) {
            fontPrefPath = new Prefs(c).fontPath();
            fontPrefLoaded = true;
        }
        String path = fontPrefPath;
        if (path == null || path.length() == 0) return null;
        if (path.equals(cachedFontPath) && cachedFont != null) return cachedFont;
        try {
            cachedFont = Typeface.createFromFile(path);
            cachedFontPath = path;
            return cachedFont;
        } catch (Exception e) {
            cachedFontPath = "";
            cachedFont = null;
            return null;
        }
    }

    /** 字体变化后调用，清缓存，下次取用重新加载。 */
    static void resetFontCache() {
        cachedFont = null;
        cachedFontPath = "";
        fontPrefLoaded = false;
        fontPrefPath = "";
    }

    /**
     * 海信/JDRead 墨水屏整屏全刷（对齐主程序 EinkRefreshPlugin）：
     * 反射调用 com.hmct.epd.EpdManager.forceClear()，压制 View 切换后的残影。
     * 非海信设备或接口不存在时静默跳过。
     */
    static void fullRefresh(android.content.Context context, View view) {
        // 海信：EpdManager.forceClear()
        try {
            Class<?> cls = Class.forName("com.hmct.epd.EpdManager");
            java.lang.reflect.Method m = cls.getMethod("forceClear");
            Object service = context.getSystemService("epd");
            if (service != null) m.invoke(service);
            return;
        } catch (Throwable ignored) {
        }
        // JDRead / Onyx：EpdController.repaintEveryThing(UpdateMode.GC)
        try {
            Class<?> epd = Class.forName("com.onyx.android.sdk.api.device.epd.EpdController");
            Class<?> mode = Class.forName("com.onyx.android.sdk.api.device.epd.UpdateMode");
            Object gc = Enum.valueOf((Class<? extends Enum>) mode, "GC");
            java.lang.reflect.Method repaint = epd.getMethod("repaintEveryThing", mode);
            repaint.invoke(null, gc);
            return;
        } catch (Throwable ignored) {
        }
        // 老版 Onyx：invalidate(view, UpdateMode.GC)
        try {
            Class<?> epd = Class.forName("com.onyx.android.sdk.api.device.epd.EpdController");
            Class<?> mode = Class.forName("com.onyx.android.sdk.api.device.epd.UpdateMode");
            Object gc = Enum.valueOf((Class<? extends Enum>) mode, "GC");
            java.lang.reflect.Method inv = epd.getMethod("invalidate", View.class, mode);
            inv.invoke(null, view, gc);
        } catch (Throwable ignored) {
        }
    }

    /** 按钮：白底、纯黑 1px 框、纯黑字、sp 字号、无 focus 高亮。 */
    static void button(Button b) {
        b.setBackgroundDrawable(border());
        b.setTextColor(Theme.TEXT[0]);
        setSp(b, 16);
        b.setMinHeight(0);
        b.setPadding(dp(b, 12), dp(b, 10), dp(b, 12), dp(b, 10));
        b.setFocusable(false);
        Typeface f = font(b.getContext());
        if (f != null) b.setTypeface(f);
    }

    static void edit(EditText e) {
        e.setBackgroundDrawable(border());
        e.setTextColor(Theme.TEXT[0]);
        e.setHintTextColor(Theme.TEXT[0]);
        setSp(e, 16);
        e.setPadding(dp(e, 10), dp(e, 10), dp(e, 10), dp(e, 10));
        Typeface f = font(e.getContext());
        if (f != null) e.setTypeface(f);
    }

    static void check(CheckBox c) {
        // 原生 CheckBox 的勾选框是系统蓝色对勾，在墨水屏上既非黑白也留残影；
        // 统一换成纯黑白方框 + 对勾（API 19 兼容）。
        c.setButtonDrawable(new InkCheckDrawable(c.getContext()));
        c.setCompoundDrawablePadding(dp(c, 8));
        // Android 4.4 的 CompoundButton 按 getGravity() 的垂直分量摆放
        // buttonDrawable；默认 TOP 会让方框比文字高出一截，居中后对齐。
        c.setGravity(android.view.Gravity.CENTER_VERTICAL);
        c.setTextColor(Theme.TEXT[0]);
        setSp(c, 16);
        Typeface f = font(c.getContext());
        if (f != null) c.setTypeface(f);
    }

    /** 墨水屏复选按钮：白底黑框 / 选中黑底白对勾，无渐变与系统强调色。 */
    private static final class InkCheckDrawable extends Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private boolean checked;

        InkCheckDrawable(Context c) {
            size = dp(c, 20);
        }

        @Override public boolean setState(int[] stateSet) {
            boolean next = false;
            if (stateSet != null) {
                for (int s : stateSet) if (s == android.R.attr.state_checked) next = true;
            }
            boolean changed = next != checked;
            checked = next;
            if (changed) invalidateSelf();
            return changed || super.setState(stateSet);
        }

        @Override public void draw(Canvas canvas) {
            RectF box = new RectF(getBounds());
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(checked ? Theme.TEXT[0] : Theme.BG[0]);
            canvas.drawRect(box, paint);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setColor(Theme.LINE[0]);
            paint.setStrokeWidth(1f);
            canvas.drawRect(box, paint);
            if (checked) {
                Path tick = new Path();
                tick.moveTo(box.left + box.width() * 0.22f, box.top + box.height() * 0.52f);
                tick.lineTo(box.left + box.width() * 0.44f, box.top + box.height() * 0.74f);
                tick.lineTo(box.left + box.width() * 0.80f, box.top + box.height() * 0.26f);
                paint.setColor(Theme.BG[0]);
                paint.setStrokeWidth(Math.max(2f, box.width() * 0.11f));
                paint.setStrokeCap(android.graphics.Paint.Cap.SQUARE);
                canvas.drawPath(tick, paint);
            }
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    static void text(TextView t) {
        t.setTextColor(Theme.TEXT[0]);
        Typeface f = font(t.getContext());
        if (f != null) t.setTypeface(f);
    }

    /** 把 TextView 的字号设为 sp（API 兼容），避免被后续 px 覆盖；同时套用全局字体。 */
    static void setSp(TextView t, float sp) {
        if (Float.isNaN(fontScale)) initFontScale(t.getContext());
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * fontScale);
        Typeface f = font(t.getContext());
        if (f != null) t.setTypeface(f);
    }

    static void progress(android.widget.ProgressBar bar) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.BG[0]);
        bg.setStroke(1, Theme.LINE[0]);
        ClipDrawable fg = new ClipDrawable(new ColorDrawable(Theme.TEXT[0]),
                android.view.Gravity.LEFT, ClipDrawable.HORIZONTAL);
        bar.setProgressDrawable(new LayerDrawable(new Drawable[]{bg, fg}));
    }

    static void list(AbsListView l) {
        l.setBackgroundColor(Theme.BG[0]);
        l.setCacheColorHint(Color.TRANSPARENT);
        l.setScrollingCacheEnabled(false);
        if (l instanceof android.widget.ListView) {
            android.widget.ListView lv = (android.widget.ListView) l;
            lv.setDivider(new ColorDrawable(Theme.LINE[0]));
            lv.setDividerHeight(1);
        }
    }

    /**
     * 全局统一圆角半径（dp）：对齐「我的 → 离线缓存」外框的手感。
     * 所有卡片、按钮、搜索框、列表框统一走这个半径，避免各页面圆角大小不一致。
     */
    static final float RADIUS_DP = 24f;

    private static float radiusPx() {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, RADIUS_DP,
                android.content.res.Resources.getSystem().getDisplayMetrics());
    }

    /** 细框背景（1px 黑边、白底、大圆角矩形：与离线缓存外框同一圆角）。 */
    static Drawable border() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.BG[0]);
        d.setCornerRadius(radiusPx());
        d.setStroke(1, Theme.LINE[0]);
        return d;
    }

    /** 弹窗背景：8dp 小圆角、1px 黑框、纯白底，无 Holo 阴影与内层矩形框。 */
    static Drawable dialogBackground() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.BG[0]);
        d.setCornerRadius(dialogRadiusPx());
        d.setStroke(1, Theme.LINE[0]);
        return d;
    }

    private static float dialogRadiusPx() {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 8f,
                android.content.res.Resources.getSystem().getDisplayMetrics());
    }

    /** 弹窗内按钮：与弹窗外框同为 8dp 小圆角，避免大小圆角叠成双层框。 */
    static void dialogButton(Button b) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.BG[0]);
        d.setCornerRadius(dialogRadiusPx());
        d.setStroke(1, Theme.LINE[0]);
        b.setBackgroundDrawable(d);
        b.setTextColor(Theme.TEXT[0]);
        setSp(b, 16);
        b.setMinHeight(0);
        b.setPadding(dp(b, 12), dp(b, 10), dp(b, 12), dp(b, 10));
        b.setFocusable(false);
        Typeface f = font(b.getContext());
        if (f != null) b.setTypeface(f);
    }

    /** 清掉 Holo 内容层自带的 panel 9-patch 背景（第二层矩形框与阴影来源）。
     *  从 DecorView 的子层开始，绝不清 DecorView 自身：它的背景就是唯一的弹窗外框。 */
    private static void clearPanelBackgrounds(View v) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        g.setBackgroundDrawable(null);
        for (int i = 0; i < g.getChildCount(); i++) {
            clearPanelBackgrounds(g.getChildAt(i));
        }
    }

    /** 弹窗内部样式：按钮用小圆角，其余控件沿用全局墨水屏样式。 */
    private static void applyDialog(View v) {
        if (v == null) return;
        if ("keep_inverse".equals(v.getTag())) {
            applyFont(v);
            return;
        }
        if (v instanceof CheckBox) check((CheckBox) v);
        else if (v instanceof Button) dialogButton((Button) v);
        else if (v instanceof EditText) edit((EditText) v);
        else if (v instanceof AbsListView) list((AbsListView) v);
        else if (v instanceof TextView) text((TextView) v);
        applyFont(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyDialog(g.getChildAt(i));
        }
    }

    /**
     * 全应用弹窗统一墨水屏样式：
     * 纯白底 + 纯黑 1px 框 + 8dp 小圆角 + 纯黑文字/分隔线 + 同圆角黑框按钮，
     * 居中固定、关闭窗口动画与背景变暗（墨水屏不做淡入淡出，避免残影）。
     */
    static void styleDialog(android.app.Dialog dialog) {
        if (dialog == null) return;
        try {
            android.view.Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(dialogBackground());
                w.setDimAmount(0f);
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.gravity = android.view.Gravity.CENTER;
                lp.x = 0;
                lp.y = 0;
                lp.windowAnimations = 0;
                w.setAttributes(lp);
                View decor = w.getDecorView();
                if (decor instanceof ViewGroup) {
                    ViewGroup root = (ViewGroup) decor;
                    for (int i = 0; i < root.getChildCount(); i++) {
                        clearPanelBackgrounds(root.getChildAt(i));
                    }
                }
            }
            // Holo Dialog 的标题面板即使没设标题也会占位并画分隔线，
            // 造成弹窗上方一段空白框；空标题时一并隐藏。
            View titleView = dialog.findViewById(android.R.id.title);
            boolean emptyTitle = titleView == null
                    || !(titleView instanceof TextView)
                    || ((TextView) titleView).getText().length() == 0;
            if (emptyTitle && titleView != null) titleView.setVisibility(View.GONE);
            int dividerId = dialog.getContext().getResources()
                    .getIdentifier("titleDivider", "id", "android");
            if (dividerId != 0) {
                View divider = dialog.findViewById(dividerId);
                if (divider != null) {
                    if (emptyTitle) divider.setVisibility(View.GONE);
                    else divider.setBackgroundColor(Theme.LINE[0]);
                }
            }
            View decor = dialog.getWindow() == null ? null
                    : dialog.getWindow().getDecorView();
            applyDialog(decor);
        } catch (Exception ignored) {}
    }

    /**
     * 带书籍封面缩略图的卡片外框：小圆角（10dp），避免长方形封面在大圆角框里溢出。
     * 与 toolbar/按钮的大圆角（24dp）区分，贴合主程序 coverRadius 观感。
     */
    static Drawable coverCardBorder() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.BG[0]);
        d.setCornerRadius(coverRadiusPx());
        d.setStroke(1, Theme.LINE[0]);
        return d;
    }

    private static float coverRadiusPx() {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 10f,
                android.content.res.Resources.getSystem().getDisplayMetrics());
    }

    /**
     * 大圆角胶囊背景（对齐主程序墨水屏 ClassicShellDock 的 squircle 观感）：
     * - selected=true：黑底（选中项反色块）
     * - selected=false：透明底
     * 圆角半径按高度的一半自适应（在 setBounds 时由调用方给定尺寸），
     * 这里用一个较大固定 dp 半径近似，Android 4.4 GradientDrawable 支持。
     */
    static Drawable pill(boolean selected) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(selected ? Theme.TEXT[0] : Theme.BG[0]);
        d.setCornerRadius(999f);
        // 未选中项不加描边（第3项：去掉底栏未选中时的框线）；
        // 选中项本身是黑底反白块，也不需要描边。
        d.setStroke(0, Theme.LINE[0]);
        return d;
    }

    /**
     * 描边胶囊背景（白底 + 1px 黑框 + 大圆角），用于书架工具栏的
     * 布局/排序/多选等短按钮：与底部选中态胶囊同一套圆角观感，但未选中时
     * 保留一圈细黑框，凹屏上更容易定位点击。
     */
    static Drawable outlinePill() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Theme.BG[0]);
        d.setCornerRadius(radiusPx());
        d.setStroke(1, Theme.LINE[0]);
        return d;
    }

    /**
     * 左上角返回键（无物理返回键设备必备）。返回一个可覆在页面上的按钮，
     * 点击结束当前 Activity。纯黑白、带 "‹" 箭头，尺寸适合触摸。
     */
    static TextView backButton(final Activity activity, String label) {
        TextView b = new TextView(activity);
        b.setText("‹ " + (label == null || label.length() == 0 ? "返回" : label));
        b.setTextColor(Theme.TEXT[0]);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setBackgroundColor(Theme.BG[0]);
        int px = dp(b, 8);
        b.setPadding(px, dp(b, 6), px, dp(b, 6));
        b.setBackgroundDrawable(border());
        b.setFocusable(false);
        Typeface f = font(activity);
        if (f != null) b.setTypeface(f);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { activity.finish(); }
        });
        return b;
    }

    /**
     * 统一功能页顶栏：左侧返回图标 + 居中功能名 + 右侧等宽占位。
     * 所有二级/三级功能页复用，保证返回键大小、标题字号与备份导入页完全一致。
     */
    static android.widget.LinearLayout pageHeader(final Activity activity, String title) {
        return pageHeader(activity, title, new Runnable() {
            @Override public void run() { activity.finish(); }
        });
    }

    /**
     * 全页面统一顶栏：返回键固定在左上角同一坐标（配合各页面 root 左右 padding=16dp）。
     * backAction 可供多子页复用（如阅读设置二级页返回主页而非关闭 Activity）。
     */
    static android.widget.LinearLayout pageHeader(Activity activity, String title, final Runnable backAction) {
        android.widget.LinearLayout header = new android.widget.LinearLayout(activity);
        header.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.ImageView back = new android.widget.ImageView(activity);
        back.setImageDrawable(NavIcons.get(NavIcons.BACK, false, 1.6f, 0.9f));
        back.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        back.setFocusable(false);
        back.setPadding(dp(activity, 6), dp(activity, 6), dp(activity, 6), dp(activity, 6));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { backAction.run(); }
        });
        int side = dp(activity, 46);
        header.addView(back, new android.widget.LinearLayout.LayoutParams(side, side));
        android.widget.TextView t = new android.widget.TextView(activity);
        t.setText(title);
        setSp(t, 20);
        t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setTextColor(Theme.TEXT[0]);
        t.setGravity(android.view.Gravity.CENTER);
        header.addView(t, new android.widget.LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(new View(activity), new android.widget.LinearLayout.LayoutParams(side, side));
        return header;
    }

    /**
     * 统一小圆角封面（10dp，与 coverCardBorder 一致）：圆角裁在图片实际显示区域。
     * FIT_CENTER 时贴合 contain 后的图片矩形，CENTER_CROP 时贴合外框，
     * 与主程序 HomeMediaCard + _ContainCoverImage 口径一致。
     */
    static class CoverImageView extends ImageView {
        private final float radiusPx;

        CoverImageView(Context c) {
            this(c, 10f);
        }

        CoverImageView(Context c, float radiusDp) {
            super(c);
            radiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, radiusDp,
                    c.getResources().getDisplayMetrics());
            setWillNotCacheDrawing(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Drawable d = getDrawable();
            if (d == null || radiusPx <= 0) {
                super.onDraw(canvas);
                return;
            }
            RectF box = new RectF(0, 0, getWidth(), getHeight());
            ScaleType st = getScaleType();
            if (st == ScaleType.FIT_CENTER || st == ScaleType.FIT_START
                    || st == ScaleType.FIT_END) {
                int iw = d.getIntrinsicWidth();
                int ih = d.getIntrinsicHeight();
                if (iw > 0 && ih > 0 && box.width() > 0 && box.height() > 0) {
                    float scale = Math.min(box.width() / iw, box.height() / ih);
                    float w = iw * scale;
                    float h = ih * scale;
                    float left = (box.width() - w) / 2f;
                    float top = st == ScaleType.FIT_START ? 0f
                            : (st == ScaleType.FIT_END ? box.height() - h
                                    : (box.height() - h) / 2f);
                    box.set(left, top, left + w, top + h);
                }
            }
            Path path = new Path();
            path.addRoundRect(box, radiusPx, radiusPx, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(path);
            super.onDraw(canvas);
            canvas.restore();
        }
    }

    /**
     * 首页统一封面网格口径（小说 / 出版 / 漫画 / 听书共用）：
     * 列数、间距、封面宽高比、小圆角裁切、无封面文字占位全部一致。
     */
    static final class CoverGrid {
        static int columns(android.content.Context c) {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            float widthDp = dm.widthPixels / dm.density;
            return widthDp >= 720 ? 5 : (widthDp < 420 ? 3 : 4);
        }

        static int hSpace(android.content.Context c) { return dp(c, 12); }
        static int vSpace(android.content.Context c) { return dp(c, 16); }
        static int sidePadding(android.content.Context c) { return dp(c, 16); }

        static int colWidth(android.content.Context c) {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            int cols = columns(c);
            return (dm.widthPixels - sidePadding(c) * 2 - hSpace(c) * (cols - 1)) / cols;
        }

        static int coverHeight(android.content.Context c) {
            return Math.round(colWidth(c) * 1.35f);
        }

        static int cellHeight(android.content.Context c) {
            return coverHeight(c) + dp(c, 46);
        }

        static void bind(CoverLoader loader, ImageView cover, TextView fallback,
                         String key, String url, String title) {
            Object bound = cover.getTag();
            boolean hasUrl = url != null && url.length() > 0;
            if (hasUrl && key.equals(bound) && cover.getDrawable() != null) return;
            cover.setTag(key);
            if (!hasUrl) {
                cover.setImageBitmap(null);
                showFallback(fallback, title);
                return;
            }
            showFallback(fallback, title);
            loader.load(cover, key, url, new CoverLoader.Callback() {
                @Override public void onBitmap(android.graphics.Bitmap bitmap) {
                    if (key.equals(cover.getTag())) {
                        fallback.setVisibility(bitmap != null ? View.GONE : View.VISIBLE);
                    }
                }
            });
        }

        private static void showFallback(TextView fallback, String title) {
            String s = title == null ? "" : title.trim();
            fallback.setText(s);
            float sp = s.length() > 24 ? 9f : (s.length() > 14 ? 10.5f
                    : (s.length() > 8 ? 12f : 14f));
            InkUI.setSp(fallback, sp);
            fallback.setVisibility(View.VISIBLE);
        }
    }

    private static int dp(android.content.Context c, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                c.getResources().getDisplayMetrics()));
    }

    private static int dp(View v, float value) {
        return dp(v.getContext(), value);
    }

    private InkUI() { throw new AssertionError(); }
}
