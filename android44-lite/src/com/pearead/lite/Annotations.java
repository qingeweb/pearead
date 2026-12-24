package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 书签 / 摘录 / 笔记，按书籍隔离，兼容本机 TXT 与在线书。 */
final class Annotations {
    static final class Mark {
        String id = "";
        int chapter = 0;
        int page = 0;
        String chapterTitle = "";
        String excerpt = "";
        String note = "";
        boolean highlight = false;
        long created = 0;
    }

    private final SharedPreferences sp;

    Annotations(Context c) {
        sp = c.getSharedPreferences("pearead_lite_annotations", Context.MODE_PRIVATE);
    }

    static String key(String chapterTitle, int chapter, int page) {
        return (chapterTitle == null ? "" : chapterTitle) + "|" + chapter + "|" + page;
    }

    Mark find(String book, String key) {
        for (Mark m : list(book)) if (key(m.chapterTitle, m.chapter, m.page).equals(key)) return m;
        return null;
    }

    boolean has(String book, String key) { return find(book, key) != null; }

    void add(String book, String chapterTitle, int chapter, int page, String excerpt, boolean highlight) {
        String key = key(chapterTitle, chapter, page);
        List<Mark> marks = list(book);
        Mark m = find(book, key);
        if (m == null) {
            m = new Mark();
            m.id = key;
            m.chapter = chapter;
            m.page = page;
            m.chapterTitle = chapterTitle == null ? "" : chapterTitle;
            m.created = System.currentTimeMillis();
            marks.add(m);
        }
        m.excerpt = excerpt == null ? "" : excerpt;
        m.highlight = highlight;
        save(book, marks);
    }

    void setNote(String book, String key, String note) {
        Mark m = find(book, key);
        if (m == null) return;
        m.note = note == null ? "" : note;
        List<Mark> marks = list(book);
        save(book, marks);
    }

    void remove(String book, String key) {
        List<Mark> marks = list(book);
        Mark target = null;
        for (Mark m : marks) if (key(m.chapterTitle, m.chapter, m.page).equals(key)) { target = m; break; }
        if (target != null) { marks.remove(target); save(book, marks); }
    }

    List<Mark> list(String book) {
        List<Mark> out = new ArrayList<Mark>();
        String json = sp.getString(safe(book), "");
        if (json == null || json.isEmpty()) return out;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(json));
            if (arr == null) return out;
            for (Object o : arr) {
                Map<String, Object> m = LiteJson.asObject(o);
                if (m == null) continue;
                Mark mark = new Mark();
                mark.id = str(m.get("id"));
                mark.chapter = LiteJson.num(m.get("chapter"), 0);
                mark.page = LiteJson.num(m.get("page"), 0);
                mark.chapterTitle = str(m.get("chapterTitle"));
                mark.excerpt = str(m.get("excerpt"));
                mark.note = str(m.get("note"));
                mark.highlight = Boolean.TRUE.equals(m.get("highlight"));
                mark.created = (long) LiteJson.dbl(m.get("created"), 0);
                out.add(mark);
            }
            Collections.sort(out, new Comparator<Mark>() {
                @Override public int compare(Mark a, Mark b) {
                    if (a.chapter != b.chapter) return a.chapter < b.chapter ? -1 : 1;
                    if (a.page != b.page) return a.page < b.page ? -1 : 1;
                    return 0;
                }
            });
        } catch (Exception ignored) {}
        return out;
    }

    private void save(String book, List<Mark> marks) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < marks.size(); i++) {
            if (i > 0) b.append(',');
            Mark m = marks.get(i);
            b.append('{')
             .append("\"id\":").append(q(m.id)).append(',')
             .append("\"chapter\":").append(m.chapter).append(',')
             .append("\"page\":").append(m.page).append(',')
             .append("\"chapterTitle\":").append(q(m.chapterTitle)).append(',')
             .append("\"excerpt\":").append(q(m.excerpt)).append(',')
             .append("\"note\":").append(q(m.note)).append(',')
             .append("\"highlight\":").append(m.highlight ? "true" : "false").append(',')
             .append("\"created\":").append(m.created)
             .append('}');
        }
        sp.edit().putString(safe(book), b.append(']').toString()).commit();
    }

    private static String str(Object o) { return o instanceof String ? (String) o : ""; }

    private static String safe(String name) {
        if (name == null) return "0";
        return "ann_" + Integer.toHexString(name.hashCode());
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
