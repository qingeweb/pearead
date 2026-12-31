package com.pearead.lite;

import android.graphics.Paint;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯 CPU 文本分页：按真实行高与段距切页，支持首行缩进与两端对齐。
 * 不依赖 View 测量或 GPU，API 19 兼容。
 */
final class Paginator {

    static final class Line {
        final String text;
        final boolean paragraphStart;
        final boolean justify;
        final boolean indent;   // 首行缩进：绘制时用 x 偏移实现，不占用字符
        final int sourceOffset; // 该行首字符在归一化正文中的偏移，用于跨设备精确定位
        Line(String text, boolean paragraphStart, boolean justify, boolean indent,
             int sourceOffset) {
            this.text = text;
            this.paragraphStart = paragraphStart;
            this.justify = justify;
            this.indent = indent;
            this.sourceOffset = sourceOffset;
        }
    }

    static final class Result {
        final List<Line[]> pages = new ArrayList<Line[]>();
        final List<Integer> pageStartOffsets = new ArrayList<Integer>();
        int textLength = 0;

        /** 按正文文字偏移定位到页（0-based），用于恢复跨设备同步的精确阅读位置。 */
        int pageForSourceOffset(int offset) {
            if (pages.isEmpty()) return 0;
            if (offset <= 0) return 0;
            int found = 0;
            for (int i = 0; i < pageStartOffsets.size(); i++) {
                if (pageStartOffsets.get(i) <= offset) found = i;
                else break;
            }
            return found;
        }

        /** 取某页首字符的正文偏移，用于保存精确阅读位置。 */
        int sourceOffsetForPage(int page) {
            if (pageStartOffsets.isEmpty()) return 0;
            if (page <= 0) return 0;
            if (page >= pageStartOffsets.size())
                return pageStartOffsets.get(pageStartOffsets.size() - 1);
            return pageStartOffsets.get(page);
        }
    }

    static Result paginate(String text, Paint paint, int contentWidth, int contentHeight,
                           float lineSpacing, boolean indent, float paragraphSpacing,
                           boolean justify) {
        Result out = new Result();
        if (text == null) text = "";
        // 单次遍历归一化换行，避免两次全量 replace 在低配机上成倍占用堆内存。
        StringBuilder norm = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                norm.append('\n');
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            } else {
                norm.append(c);
            }
        }
        String normalized = norm.toString();
        out.textLength = normalized.length();
        if (contentWidth <= 0 || contentHeight <= 0) return out;

        float textSize = paint.getTextSize();
        float lineHeight = textSize * lineSpacing;
        float paraGap = textSize * paragraphSpacing;
        int indentPx = indent ? (int) (textSize * 2) : 0;
        float spaceW = paint.measureText(" ");

        List<Line> lines = breakIntoLines(normalized, paint, contentWidth, indentPx,
                justify, spaceW);

        List<Line> page = new ArrayList<Line>();
        float used = 0;
        for (Line line : lines) {
            float cost = lineHeight + (line.paragraphStart ? paraGap : 0);
            if (!page.isEmpty() && used + cost > contentHeight) {
                out.pages.add(page.toArray(new Line[page.size()]));
                out.pageStartOffsets.add(page.get(0).sourceOffset);
                page = new ArrayList<Line>();
                used = 0;
                cost = lineHeight; // 页首不再额外吃段距
            }
            page.add(line);
            used += cost;
        }
        if (!page.isEmpty() || out.pages.isEmpty()) {
            out.pages.add(page.toArray(new Line[page.size()]));
            out.pageStartOffsets.add(page.isEmpty() ? 0 : page.get(0).sourceOffset);
        }
        return out;
    }

    /** 按段落 + 可用宽度切行，并给完整行做两端对齐。首行缩进用独立标记，不占用字符。 */
    private static List<Line> breakIntoLines(String text, Paint paint, int width,
                                             int indentPx, boolean justify, float spaceW) {
        List<Line> lines = new ArrayList<Line>();
        String[] paragraphs = text.split("\n", -1);
        int paraStart = 0; // 当前段在归一化正文中的起始偏移
        for (int p = 0; p < paragraphs.length; p++) {
            String para = paragraphs[p];
            if (para.trim().length() == 0) {
                lines.add(new Line("", true, false, false, paraStart));
                paraStart += para.length() + 1; // +1 为段间的 \n
                continue;
            }
            // 第一步：按可用宽度切成本段的行文本。
            List<String> segs = new ArrayList<String>();
            int start = 0;
            while (start < para.length()) {
                int avail = width - (segs.isEmpty() ? indentPx : 0);
                if (avail <= 0) avail = width;
                int count = paint.breakText(para, start, para.length(), true, avail, null);
                if (count <= 0) count = 1;
                segs.add(para.substring(start, start + count));
                start += count;
            }
            // 第二步：避孤行——末行只剩 1~2 个字符时，从上一行借字符补过来。
            if (segs.size() >= 2) {
                String last = segs.get(segs.size() - 1);
                int lastLen = last.length();
                boolean punct = lastLen > 0 && isClosingPunct(last.charAt(lastLen - 1));
                int effective = lastLen - (punct ? 1 : 0);
                if (effective <= 2) {
                    String prev = segs.get(segs.size() - 2);
                    // 首行带缩进时可用宽度更小，最多借到该行只剩 1 个字符。
                    int minPrev = segs.size() == 2 && indentPx > 0 ? 2 : 1;
                    int borrow = Math.min(Math.max(0, 3 - effective),
                            Math.max(0, prev.length() - minPrev));
                    if (borrow > 0) {
                        segs.set(segs.size() - 2, prev.substring(0, prev.length() - borrow));
                        segs.set(segs.size() - 1, prev.substring(prev.length() - borrow) + last);
                    }
                }
            }
            // 第三步：组装 Line（最后一行不两端对齐），并记录每行首字符的源偏移。
            // 借字符会改变 seg 边界，但所有 seg 拼接仍等于原段，故用累计长度推算偏移。
            int cursor = 0;
            for (int i = 0; i < segs.size(); i++) {
                String seg = segs.get(i);
                boolean lastLine = i == segs.size() - 1;
                boolean needJustify = justify && !lastLine && seg.length() > 2;
                lines.add(new Line(seg, i == 0, needJustify, i == 0 && indentPx > 0,
                        paraStart + cursor));
                cursor += seg.length();
            }
            paraStart += para.length() + 1; // +1 为段间的 \n
        }
        return lines;
    }

    /** 中文/全角收尾标点：不能单独留在行首。 */
    private static boolean isClosingPunct(char c) {
        return c == '。' || c == '，' || c == '、' || c == '；' || c == '：'
                || c == '？' || c == '！' || c == '”' || c == '’' || c == '）'
                || c == '》' || c == '」' || c == '』' || c == '…' || c == '”';
    }

    private Paginator() { throw new AssertionError(); }
}
