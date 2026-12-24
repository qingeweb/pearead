package com.pearead.lite;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 底部导航自绘图标（参考主程序 ClassicShellDock 的 LucideIcons house /
 * library_big / circle_user_round）。纯黑白线条，适配墨水屏。
 *
 * 选中项在主程序里是「黑底反白图标」，因此这里支持 onDark：
 * - onDark=true  → 图标画纯白（叠在选中黑块上）
 * - onDark=false → 图标画纯黑（常态描边）
 * 无图片资源依赖、无高版本 API。
 */
final class NavIcons {

    static final String HOME = "home";
    static final String SHELF = "shelf";
    static final String MINE = "mine";
    static final String BACK = "back";   // 左箭头（返回）
    static final String MENU = "menu";   // 三条杠（菜单）
    static final String SEARCH = "search"; // 放大镜
    static final String GRID = "grid";   // 分类九宫格
    static final String DOTS = "dots";   // 右上三点菜单（替代三横杠）
    static final String PIN = "pin";     // 置顶
    static final String EDIT = "edit";   // 编辑信息
    static final String FOLDER = "folder"; // 移至分类
    static final String TRASH = "trash"; // 移出书架
    static final String DOWNLOAD = "download"; // 下载
    static final String HEADPHONES = "headphones"; // 听书
    static final String CLOUD = "cloud";     // 云同步（WebDAV）
    static final String CHART = "chart";     // 柱状图（阅读统计）
    static final String TYPE = "type";       // 文字排版（Aa）

    /** 生成一个随 View 尺寸自适应的图标 Drawable（默认描边 2.2，铺满 View）。 */
    static Drawable get(final String type, final boolean onDark) {
        return new IconDrawable(type, onDark, 2.2f, 1.0f);
    }

    /** 自定义描边与内容占比：设置页等处用更细的轮廓 + 更小的图形。 */
    static Drawable get(final String type, final boolean onDark,
                        final float strokeWidth, final float contentScale) {
        return new IconDrawable(type, onDark, strokeWidth, contentScale);
    }

    private static final class IconDrawable extends Drawable {
        private final String type;
        private final boolean onDark;
        private final float contentScale;
        private final Paint paint;

        IconDrawable(String type, boolean onDark, float strokeWidth, float contentScale) {
            this.type = type;
            this.onDark = onDark;
            this.contentScale = contentScale;
            paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(onDark ? Theme.BG[0] : Theme.TEXT[0]);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(strokeWidth);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            int w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            c.save();
            c.translate(b.left, b.top);
            // contentScale<1 时图形整体缩小并居中（设置页细轮廓小图标用），默认 1.0 不变
            float s = (Math.min(w, h) * contentScale) / 24f;
            c.scale(s, s);
            c.translate((w / s - 24f) / 2f, (h / s - 24f) / 2f);
            if (HOME.equals(type)) drawHome(c);
            else if (SHELF.equals(type)) drawBook(c);
            else if (MINE.equals(type)) drawPerson(c);
            else if (BACK.equals(type)) drawBack(c);
            else if (MENU.equals(type)) drawMenu(c);
            else if (SEARCH.equals(type)) drawSearch(c);
            else if (GRID.equals(type)) drawGrid(c);
            else if (DOTS.equals(type)) drawDots(c);
            else if (PIN.equals(type)) drawPin(c);
            else if (EDIT.equals(type)) drawEdit(c);
            else if (FOLDER.equals(type)) drawFolder(c);
            else if (TRASH.equals(type)) drawTrash(c);
            else if (DOWNLOAD.equals(type)) drawDownload(c);
            else if (HEADPHONES.equals(type)) drawHeadphones(c);
            else if (CLOUD.equals(type)) drawCloud(c);
            else if (CHART.equals(type)) drawChart(c);
            else if (TYPE.equals(type)) drawType(c);
            else drawPerson(c);
            c.restore();
        }

        /** 房子（house）：屋顶 + 房体 + 门。 */
        private void drawHome(Canvas c) {
            Path roof = new Path();
            roof.moveTo(2.5f, 11);
            roof.lineTo(12, 3);
            roof.lineTo(21.5f, 11);
            c.drawPath(roof, paint);
            Path body = new Path();
            body.moveTo(5, 9.5f);
            body.lineTo(5, 21);
            body.lineTo(19, 21);
            body.lineTo(19, 9.5f);
            c.drawPath(body, paint);
            c.drawRect(9.5f, 15f, 14.5f, 21f, paint);
        }

        /** 书（library_big）：翻开的书本。 */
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
            c.drawLine(12, 7, 12, 21, paint);
        }

        /** 人（circle_user_round）：头 + 肩。 */
        private void drawPerson(Canvas c) {
            c.drawCircle(12, 8, 4, paint);
            Path body = new Path();
            body.moveTo(3.5f, 21);
            body.quadTo(3.5f, 14, 12, 14);
            body.quadTo(20.5f, 14, 20.5f, 21);
            c.drawPath(body, paint);
        }

        /** 左箭头：‹ 返回。 */
        private void drawBack(Canvas c) {
            Path p = new Path();
            p.moveTo(14, 4.5f);
            p.lineTo(6.5f, 12);
            p.lineTo(14, 19.5f);
            c.drawPath(p, paint);
            c.drawLine(6.5f, 12, 21, 12, paint);
        }

        /** 三条杠：菜单。 */
        private void drawMenu(Canvas c) {
            c.drawLine(4, 6, 20, 6, paint);
            c.drawLine(4, 12, 20, 12, paint);
            c.drawLine(4, 18, 20, 18, paint);
        }

        /** 放大镜：搜索。 */
        private void drawSearch(Canvas c) {
            c.drawCircle(10.5f, 10.5f, 6.5f, paint);
            c.drawLine(15.5f, 15.5f, 20.5f, 20.5f, paint);
        }

        /** 九宫格：分类。 */
        private void drawGrid(Canvas c) {
            for (int i = 0; i < 2; i++) {
                for (int j = 0; j < 2; j++) {
                    float x = 4 + i * 9, y = 4 + j * 9;
                    c.drawRect(x, y, x + 7, y + 7, paint);
                }
            }
        }

        /** 横向三个实心圆点：更多菜单。 */
        private void drawDots(Canvas c) {
            Paint.Style old = paint.getStyle();
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 3; i++) c.drawCircle(5 + i * 7, 12, 2.4f, paint);
            paint.setStyle(old);
        }

        /** 图钉：置顶。 */
        private void drawPin(Canvas c) {
            c.drawLine(9, 3, 15, 3, paint);
            c.drawLine(10, 3, 10, 10, paint);
            c.drawLine(14, 3, 14, 10, paint);
            c.drawLine(8, 10, 16, 10, paint);
            Path p = new Path();
            p.moveTo(10, 10);
            p.quadTo(12, 13, 12, 16);
            p.lineTo(12, 21);
            c.drawPath(p, paint);
        }

        /** 铅笔：编辑信息。 */
        private void drawEdit(Canvas c) {
            c.drawLine(4, 20, 8, 20, paint);
            c.drawLine(4, 20, 5.5f, 15.5f, paint);
            Path p = new Path();
            p.moveTo(6, 14);
            p.lineTo(15, 5);
            p.lineTo(19, 9);
            p.lineTo(10, 18);
            p.lineTo(6, 19);
            p.close();
            c.drawPath(p, paint);
        }

        /** 文件夹：移至分类。 */
        private void drawFolder(Canvas c) {
            // 精致描边文件夹：顶部标签页 + 圆角主体，线条纤细（墨水屏友好）。
            Path p = new Path();
            p.moveTo(2.5f, 7.5f);
            p.lineTo(2.5f, 5.5f);
            p.lineTo(9.5f, 5.5f);
            p.lineTo(11.5f, 8f);
            p.lineTo(21.5f, 8f);
            p.lineTo(21.5f, 19f);
            p.lineTo(2.5f, 19f);
            p.close();
            c.drawPath(p, paint);
            // 主体内一条浅分隔线，增强「文件夹」辨识度且不过分加粗。
            c.drawLine(2.5f, 11.5f, 21.5f, 11.5f, paint);
        }

        /** 垃圾桶：移出书架。 */
        private void drawTrash(Canvas c) {
            c.drawLine(5, 7, 19, 7, paint);
            c.drawLine(9, 7, 9, 4, paint);
            c.drawLine(15, 7, 15, 4, paint);
            Path p = new Path();
            p.moveTo(6, 7); p.lineTo(7, 21); p.lineTo(17, 21); p.lineTo(18, 7);
            c.drawPath(p, paint);
            c.drawLine(10, 11, 10, 18, paint);
            c.drawLine(14, 11, 14, 18, paint);
        }

        /** 下载箭头（Lucide download）。 */
        private void drawDownload(Canvas c) {
            c.drawLine(12, 3, 12, 16, paint);
            Path p = new Path();
            p.moveTo(7, 11); p.lineTo(12, 16); p.lineTo(17, 11);
            c.drawPath(p, paint);
            c.drawLine(4, 20, 20, 20, paint);
        }

        /** 耳机（Lucide headphones）。 */
        private void drawHeadphones(Canvas c) {
            Path arc = new Path();
            arc.moveTo(4, 15);
            arc.quadTo(4, 4, 12, 4);
            arc.quadTo(20, 4, 20, 15);
            c.drawPath(arc, paint);
            c.drawRect(3, 13, 7, 20, paint);
            c.drawRect(17, 13, 21, 20, paint);
        }

        /** 云 + 上下箭头：WebDAV 云同步。 */
        private void drawCloud(Canvas c) {
            Path cloud = new Path();
            cloud.moveTo(7, 18);
            cloud.quadTo(2, 18, 2, 13.5f);
            cloud.quadTo(2, 9, 6.5f, 9);
            cloud.quadTo(8, 4, 13, 4);
            cloud.quadTo(19, 4, 19.5f, 10);
            cloud.quadTo(23, 10, 22, 14.5f);
            cloud.quadTo(21.5f, 18, 17.5f, 18);
            c.drawPath(cloud, paint);
            c.drawLine(9, 19.5f, 9, 11.5f, paint);
            c.drawLine(15, 11.5f, 15, 19.5f, paint);
            Path up = new Path();
            up.moveTo(7, 13.5f); up.lineTo(9, 11); up.lineTo(11, 13.5f);
            c.drawPath(up, paint);
            Path dn = new Path();
            dn.moveTo(13, 17.5f); dn.lineTo(15, 20); dn.lineTo(17, 17.5f);
            c.drawPath(dn, paint);
        }

        /** 柱状图 + 基线：阅读统计。 */
        private void drawChart(Canvas c) {
            c.drawLine(3, 21, 21, 21, paint);
            c.drawRect(4.5f, 14, 8.5f, 21, paint);
            c.drawRect(10, 9, 14, 21, paint);
            c.drawRect(15.5f, 5, 19.5f, 21, paint);
        }

        /** 大 A 小 a：文字排版 / 字体。 */
        private void drawType(Canvas c) {
            c.drawLine(2, 19, 8, 5, paint);
            c.drawLine(8, 5, 14, 19, paint);
            c.drawLine(4.5f, 14, 11.5f, 14, paint);
            c.drawCircle(18.5f, 15, 3.2f, paint);
            c.drawLine(18.5f, 15, 21.5f, 11.8f, paint);
        }

        @Override
        public void setAlpha(int alpha) { paint.setAlpha(alpha); }

        @Override
        public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }

        @Override
        public int getIntrinsicWidth() { return 24; }

        @Override
        public int getIntrinsicHeight() { return 24; }

        @Override
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private NavIcons() { throw new AssertionError(); }
}
