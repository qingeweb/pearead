package com.pearead.lite;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

/**
 * 自绘正文页：Canvas 逐行绘制，零 GPU 依赖。
 * 墨水屏友好：翻页不做逐帧动画（那是闪烁根源），只做一次整页绘制；
 * 全刷由 ReaderActivity 按间隔计数触发。字号以 sp 传入，按系统缩放换算成 px。
 */
final class PageView extends View {

    interface TapListener {
        void onZone(int action);
    }

    private final Paint textPaint = new Paint();
    private final Paint hintPaint = new Paint();
    private int themeIndex = 0;
    private float lineSpacing = 1.55f;
    private float paragraphSpacing = 0.55f;
    private boolean showHeader = true;
    private boolean showFooter = true;
    private int[] zones = Prefs.DEFAULT_ZONES;
    private TapListener tapListener;

    private String title = "";
    private String subtitle = "";
    private String fillSource = "";
    private Paginator.Line[] lines = new Paginator.Line[0];
    private int pageIndex = 0;
    private int pageCount = 1;
    private boolean flash;

    /** 页眉/页脚占位（px），供 contentHeight 使用。 */
    private float headerPx = 46f;
    private float footerPx = 34f;

    PageView(Context c) {
        super(c);
        setWillNotDraw(false);
        applyStyle(0, 18, lineSpacing, paragraphSpacing, "", showHeader, showFooter, zones);
    }

    void setTapListener(TapListener l) { tapListener = l; }

    /** textSize 单位 sp，按系统缩放换算成 px，避免高密度墨水屏上正文过小。 */
    void applyStyle(int theme, int textSizeSp, float spacing, float paraSpacing,
                    String fontPath, boolean header, boolean footer, int[] tapZones) {
        themeIndex = theme;
        lineSpacing = spacing;
        paragraphSpacing = paraSpacing;
        showHeader = header;
        showFooter = footer;
        if (tapZones != null) zones = tapZones;

        float textPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp,
                getResources().getDisplayMetrics());
        textPaint.setTextSize(textPx);
        textPaint.setColor(Theme.TEXT[theme]);
        // 关闭抗锯齿/抖动：墨水屏上灰边会被看成“闪”，纯黑白点阵更干净。
        textPaint.setAntiAlias(false);
        textPaint.setDither(false);

        float hintSp = Math.max(14, textSizeSp * 0.75f);
        hintPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, hintSp,
                getResources().getDisplayMetrics()));
        hintPaint.setColor(Theme.HINT[theme]);
        hintPaint.setAntiAlias(false);
        hintPaint.setDither(false);

        headerPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 52,
                getResources().getDisplayMetrics());
        footerPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 40,
                getResources().getDisplayMetrics());

        Typeface face = Typeface.DEFAULT;
        if (fontPath != null && fontPath.length() > 0) {
            try {
                face = Typeface.createFromFile(fontPath);
            } catch (Exception e) {
                face = Typeface.DEFAULT;
            }
        }
        // 正文与页眉页脚必须用同一个字体，否则同一页里会出现两套字形，
        // 看起来就是「有的字大有的字小、有的行偏粗」。
        textPaint.setTypeface(face);
        hintPaint.setTypeface(face);
        invalidate();
    }

    /** 当前页首行摘录，用于书签/划线。 */
    String pageExcerpt() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lines.length && b.length() < 60; i++) {
            String t = lines[i].text == null ? "" : lines[i].text.trim();
            if (t.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(t);
        }
        if (b.length() > 60) b.setLength(60);
        return b.toString();
    }

    Paint textPaint() { return textPaint; }
    float lineSpacing() { return lineSpacing; }
    float paragraphSpacing() { return paragraphSpacing; }

    int contentWidth() {
        return Math.max(1, getWidth() - getPaddingLeft() - getPaddingRight());
    }

    int contentHeight() {
        // 页眉已由 ReaderActivity 顶栏承担，正文不再预留 headerPx，
        // 否则顶栏与正文首行之间出现一大块空白。仅页脚（页码）保留占位。
        int reserved = (showFooter ? (int) footerPx : 0);
        return Math.max(1, getHeight() - getPaddingTop() - getPaddingBottom() - reserved);
    }

    /** animation 参数被忽略：墨水屏翻页只做一次整页绘制，绝不逐帧重绘。 */
    void setContent(String bookTitle, String chapterTitle,
                    Paginator.Line[] pageLines, int index, int count, int animation) {
        setContent(bookTitle, chapterTitle, pageLines, index, count, animation, "");
    }

    /** 带补全来源的重载：来源显示在页脚左侧（与页码对称）。 */
    void setContent(String bookTitle, String chapterTitle,
                    Paginator.Line[] pageLines, int index, int count, int animation,
                    String fillSource) {
        title = bookTitle == null ? "" : bookTitle;
        subtitle = chapterTitle == null ? "" : chapterTitle;
        this.fillSource = fillSource == null ? "" : fillSource;
        lines = pageLines == null ? new Paginator.Line[0] : pageLines;
        pageIndex = index;
        pageCount = count;
        invalidate();
    }

    /** 整页刷新：仅在自定义规则触发时使用。 */
    void fullRefresh() {
        flash = true;
        invalidate();
        postDelayed(new Runnable() {
            @Override public void run() {
                flash = false;
                invalidate();
            }
        }, 30);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(flash ? Theme.REFRESH_FRAME : Theme.BG[themeIndex]);
        if (flash) return;
        drawPage(canvas);
    }

    private void drawPage(Canvas canvas) {
        float size = textPaint.getTextSize();
        float lineHeight = size * lineSpacing;
        float x = getPaddingLeft();
        // 页眉（章节名/书名）已由 ReaderActivity 顶部栏承担，这里不再预留 headerPx；
        // paddingTop 已设为顶栏底部位置，正文紧接其后，消除顶栏到正文的大空白。
        float baseline = getPaddingTop() + size * 0.9f;

        float indentPx = size * 2f; // 首行缩进 2 字符
        float bottomLimit = getHeight() - getPaddingBottom() - (showFooter ? footerPx : 0);
        for (Paginator.Line line : lines) {
            if (line.paragraphStart) baseline += size * paragraphSpacing;
            if (baseline > bottomLimit) break;
            float lineX = x + (line.indent ? indentPx : 0);
            float lineWidth = contentWidth() - (line.indent ? indentPx : 0);
            if (line.justify) {
                // 两端对齐：绝不用 setTextScaleX 拉伸字形（那会把字压扁、且每行
                // 拉伸倍数不同导致粗细不一）。改为按字符均匀分配「额外字距」，
                // 逐字绘制，字形本身不变形，墨水屏上每行宽度一致且笔画均匀。
                drawJustified(canvas, line.text, lineX, baseline, lineWidth);
            } else {
                textPaint.setTextScaleX(1f);
                canvas.drawText(line.text, lineX, baseline, textPaint);
            }
            baseline += lineHeight;
        }

        if (showFooter) {
            float footY = getHeight() - getPaddingBottom() - 4;
            if (fillSource.length() > 0) {
                hintPaint.setTextAlign(Paint.Align.LEFT);
                String label = "补全:" + fillSource;
                // 来源过长时截断，避免与右侧页码重叠
                float maxW = getWidth() * 0.55f;
                while (label.length() > 2 && hintPaint.measureText(label) > maxW) {
                    label = label.substring(0, label.length() - 2) + "…";
                }
                canvas.drawText(label, getPaddingLeft(), footY, hintPaint);
            }
            hintPaint.setTextAlign(Paint.Align.RIGHT);
            String foot = (pageIndex + 1) + " / " + pageCount;
            canvas.drawText(foot, getWidth() - getPaddingRight(), footY, hintPaint);
        }
    }

    /**
     * 两端对齐绘制：保持字形原样，仅在每个字符后追加均匀字距填满整行。
     * 使用 codePoint 遍历以正确处理 emoji/增补字符；ASCII 与中文混排同样适用。
     */
    private void drawJustified(Canvas canvas, String text, float x, float baseline, float lineWidth) {
        textPaint.setTextScaleX(1f);
        int len = text.length();
        if (len == 0) return;
        // 计算字形自然总宽（逐 codePoint，避免 measureText 在高密度屏的取整差异）
        float natural = 0f;
        int cps = 0;
        for (int i = 0; i < len; ) {
            int cp = text.codePointAt(i);
            natural += textPaint.measureText(new String(Character.toChars(cp)));
            i += Character.charCount(cp);
            cps++;
        }
        float extra = cps > 1 ? (lineWidth - natural) / (cps - 1) : 0f;
        // 只有当需要拉伸的幅度合理时才对齐；差距过大（例如分页异常）则左对齐，
        // 避免字距被拉大到明显失真。
        if (extra < 0 || extra > textPaint.getTextSize() * 0.6f) {
            canvas.drawText(text, x, baseline, textPaint);
            return;
        }
        float cx = x;
        for (int i = 0; i < len; ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            canvas.drawText(ch, cx, baseline, textPaint);
            cx += textPaint.measureText(ch) + extra;
            i += Character.charCount(cp);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP && tapListener != null) {
            int col = event.getX() < getWidth() / 3f ? 0
                    : (event.getX() < getWidth() * 2f / 3f ? 1 : 2);
            int row = event.getY() < getHeight() / 3f ? 0
                    : (event.getY() < getHeight() * 2f / 3f ? 1 : 2);
            tapListener.onZone(zones[row * 3 + col]);
            return true;
        }
        return true;
    }
}
