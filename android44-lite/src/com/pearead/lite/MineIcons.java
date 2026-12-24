package com.pearead.lite;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 「我的」页功能入口小图标（参考主程序 LucideIcons：chart_bar / rss /
 * hard_drive_download / archive_restore / settings / info / book-open）。
 * 纯黑白线条，无图片资源、无高版本 API，适配墨水屏。
 */
final class MineIcons {

    static final String CHART = "chart";
    static final String RSS = "rss";
    static final String CACHE = "cache";
    static final String BACKUP = "backup";
    static final String SETTINGS = "settings";
    static final String INFO = "info";
    static final String BOOK = "book";
    static final String FONT = "font";
    static final String SYNC = "sync";

    static Drawable get(final String type) { return new IconDrawable(type); }

    private static final class IconDrawable extends Drawable {
        private final String type;
        private final Paint paint;

        IconDrawable(String type) {
            this.type = type;
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Theme.TEXT[0]);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            c.save();
            c.translate(b.left, b.top);
            float s = Math.min(w, h) / 24f;
            c.scale(s, s);
            c.translate((w / s - 24f) / 2f, (h / s - 24f) / 2f);
            if (CHART.equals(type)) drawChart(c);
            else if (RSS.equals(type)) drawRss(c);
            else if (CACHE.equals(type)) drawCache(c);
            else if (BACKUP.equals(type)) drawBackup(c);
            else if (SETTINGS.equals(type)) drawSettings(c);
            else if (INFO.equals(type)) drawInfo(c);
            else if (FONT.equals(type)) drawFont(c);
            else if (SYNC.equals(type)) drawSync(c);
            else drawBook(c);
            c.restore();
        }

        private void drawChart(Canvas c) {
            c.drawLine(4, 20, 4, 11, paint);
            c.drawLine(10, 20, 10, 5, paint);
            c.drawLine(16, 20, 16, 14, paint);
            c.drawLine(22, 20, 22, 8, paint);
            c.drawLine(2, 21, 22, 21, paint);
        }

        private void drawRss(Canvas c) {
            c.drawCircle(5, 19, 1.6f, paint);
            Path p = new Path();
            p.moveTo(4, 11);
            p.quadTo(9, 11, 9, 19);
            c.drawPath(p, paint);
            Path q = new Path();
            q.moveTo(4, 5);
            q.quadTo(15, 5, 15, 19);
            c.drawPath(q, paint);
        }

        private void drawCache(Canvas c) {
            c.drawRect(3, 6, 21, 10, paint);
            c.drawRect(3, 14, 21, 18, paint);
            c.drawLine(6, 8, 6, 8.5f, paint);
            c.drawLine(6, 16, 6, 16.5f, paint);
        }

        private void drawBackup(Canvas c) {
            Path p = new Path();
            p.moveTo(12, 3);
            p.lineTo(20, 9);
            p.lineTo(17, 9);
            p.lineTo(17, 15);
            p.lineTo(7, 15);
            p.lineTo(7, 9);
            p.lineTo(4, 9);
            p.close();
            c.drawPath(p, paint);
            c.drawLine(5, 19, 19, 19, paint);
        }

        private void drawSettings(Canvas c) {
            // 齿轮：外圈 8 个齿（沿圆周的短粗线）+ 内圈轮廓 + 中心圆孔。
            // 之前画成圆+放射线是太阳图标，这里改为可辨识的齿轮。
            for (int i = 0; i < 8; i++) {
                double a = i * Math.PI / 4;
                float x1 = 12 + (float) (7.4 * Math.cos(a));
                float y1 = 12 + (float) (7.4 * Math.sin(a));
                float x2 = 12 + (float) (9.6 * Math.cos(a));
                float y2 = 12 + (float) (9.6 * Math.sin(a));
                c.drawLine(x1, y1, x2, y2, paint);
            }
            c.drawCircle(12, 12, 7.2f, paint);   // 齿轮内圈轮廓
            c.drawCircle(12, 12, 2.6f, paint);   // 中心孔
        }

        private void drawInfo(Canvas c) {
            c.drawCircle(12, 12, 9, paint);
            c.drawLine(12, 11, 12, 17, paint);
            c.drawLine(12, 7, 12, 7.5f, paint);
        }

        private void drawFont(Canvas c) {
            c.drawLine(3, 6, 21, 6, paint);
            c.drawLine(12, 6, 12, 19, paint);
            c.drawLine(8, 19, 16, 19, paint);
        }

        private void drawSync(Canvas c) {
            Path p = new Path();
            p.arcTo(4, 5, 20, 19, -60, 290, false);
            c.drawPath(p, paint);
            Path arrow = new Path();
            arrow.moveTo(17, 6);
            arrow.lineTo(20, 9);
            arrow.lineTo(17, 11);
            c.drawPath(arrow, paint);
        }

        private void drawBook(Canvas c) {
            Path left = new Path();
            left.moveTo(12, 7);
            left.quadTo(8, 4, 2.5f, 5);
            left.lineTo(2.5f, 19);
            left.quadTo(8, 18, 12, 21);
            c.drawPath(left, paint);
            Path right = new Path();
            right.moveTo(12, 7);
            right.quadTo(16, 4, 21.5f, 5);
            right.lineTo(21.5f, 19);
            right.quadTo(16, 18, 12, 21);
            c.drawPath(right, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private MineIcons() { throw new AssertionError(); }
}
