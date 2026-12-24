package com.pearead.lite;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 番茄试读章节的「多免费源补全」引擎。
 *
 * 番茄服务端对锁定章节只给试读片段（网页端版权限制，主程序靠内置 Rust core
 * 的 APP 签名接口才能拿全文，4.4 纯 Java 无法复刻那套签名）。这里的策略是：
 * 用书名+作者去已导入的开源阅读（Legado）书源搜索同一本书，按章节标题/序号
 * 匹配，把试读章节替换成补全源的全文。
 *
 * 多源兜底：搜索阶段收集所有高匹配候选源（而非只选一个），按「同名同作者 >
 * 同名 > 包含」打分排序；补全时逐个尝试，某源补不到（目录缺失/正文过短/
 * 网络失败）自动切换到下一个，直到成功。任一成功即止，避免无谓联网。
 *
 * 映射（番茄书 → 候选源 → 章节 url）落盘缓存，避免每章重复搜索；目录映射按
 * 源分别缓存，换源兜底不串台。
 */
final class FallbackSource {
    private static final String TAG = "FallbackSource";
    private static final int MAX_CANDIDATES = 6;   // 最多保留候选源数，控制耗电
    private static final int MIN_CONTENT = 60;      // 正文少于此字数视为失败
    private final Context ctx;
    private final LegadoStore store;
    private final LegadoService service;
    private final File mapDir;

    FallbackSource(Context ctx) {
        this.ctx = ctx;
        this.store = new LegadoStore(ctx);
        this.service = new LegadoService(store);
        File sd = android.os.Environment.getExternalStorageDirectory();
        this.mapDir = new File(new File(sd, "Books/.pearead_lite"), "fallback");
        if (!mapDir.exists()) mapDir.mkdirs();
    }

    /** 一个候选补全源书籍。 */
    static final class Candidate {
        String sourceKey = "";
        String bookUrl = "";
        String name = "";
        String author = "";
        int score = 0;
        // 该源的「规范化章节标题 -> 章节 url」目录映射，懒加载
        final LinkedHashMap<String, String> toc = new LinkedHashMap<String, String>();
        boolean tocTried = false;
    }

    /** 补全源书籍映射（可多候选）。 */
    static final class BookMap {
        final List<Candidate> candidates = new ArrayList<Candidate>();
        // 番茄章节 id -> 最终采用的 (sourceKey|url)，命中即取，避免重复匹配
        final LinkedHashMap<String, String> resolved = new LinkedHashMap<String, String>();
    }

    /** 最近一次补全的来源描述（供 UI 显示）。 */
    private String lastSourceName = "";
    String getLastSourceName() { return lastSourceName; }

    /**
     * 尝试补全一章正文。返回补全后的全文；全部候选失败返回 null。
     * @param book 番茄在线书（title/author/id）
     * @param ch   番茄章节（id/title/order）
     */
    String tryFill(OnlineLibrary.OnlineBook book, NetSource.Chapter ch) {
        if (book == null || ch == null) return null;
        List<LegadoSource> sources = store.enabled();
        if (sources.isEmpty()) return null;

        BookMap map = loadMap(book);
        if (map == null || map.candidates.isEmpty()) {
            map = buildMap(book, sources);
            if (map == null || map.candidates.isEmpty()) return null;
            saveMap(book, map);
        }

        // 命中已解析结果：直接取该源正文（仍失败则清掉缓存项再走一遍候选）
        String hit = map.resolved.get(ch.id);
        if (hit != null && hit.length() > 0) {
            String text = fetchResolved(hit, ch, map);
            if (text != null) { lastSourceName = sourceNameOf(hit); return text; }
            map.resolved.remove(ch.id);
        }

        // 逐个候选源兜底
        String nt = norm(ch.title);
        for (Candidate c : map.candidates) {
            ensureToc(c);
            if (c.toc.isEmpty()) continue;
            String url = matchChapterUrl(c.toc, nt, ch.title);
            if (url == null || url.length() == 0) continue;
            String text = fetch(c, url, ch);
            if (text != null && text.length() >= MIN_CONTENT) {
                map.resolved.put(ch.id, c.sourceKey + "|" + url);
                lastSourceName = srcName(c.sourceKey);
                saveMap(book, map);
                return text;
            }
        }
        return null;
    }

    /** 用「sourceKey|url」取正文，从 map 找完整候选信息。 */
    private String fetchResolved(String hit, NetSource.Chapter ch, BookMap map) {
        int bar = hit.indexOf('|');
        if (bar < 0) return null;
        String key = hit.substring(0, bar);
        String url = hit.substring(bar + 1);
        Candidate c = null;
        for (Candidate x : map.candidates) if (x.sourceKey.equals(key)) { c = x; break; }
        if (c == null) {
            c = new Candidate();
            c.sourceKey = key;
        }
        return fetch(c, url, ch);
    }

    /** 用某个候选源 + 章节 url 取正文。 */
    private String fetch(Candidate c, String url, NetSource.Chapter ch) {
        LegadoSource src = store.find(c.sourceKey);
        if (src == null) return null;
        LegadoService.Book sb = new LegadoService.Book();
        sb.sourceKey = c.sourceKey;
        sb.sourceName = src.name;
        sb.url = c.bookUrl;
        sb.tocUrl = c.bookUrl;
        sb.name = c.name;
        sb.author = c.author;
        NetSource.Chapter target = new NetSource.Chapter();
        target.id = url;
        target.url = url;
        target.title = ch.title;
        target.order = ch.order;
        try {
            String text = service.content(src, sb, target);
            return (text == null || text.trim().length() < MIN_CONTENT) ? null : text;
        } catch (Exception e) {
            Log.w(TAG, "fill content failed [" + src.name + "]: " + e.getMessage());
            return null;
        }
    }

    /** 懒加载候选源的目录映射。 */
    private void ensureToc(Candidate c) {
        if (c.tocTried) return;
        c.tocTried = true;
        LegadoSource src = store.find(c.sourceKey);
        if (src == null || !src.supportsToc()) return;
        LegadoService.Book sb = new LegadoService.Book();
        sb.sourceKey = c.sourceKey;
        sb.sourceName = src.name;
        sb.url = c.bookUrl;
        sb.tocUrl = c.bookUrl;
        sb.name = c.name;
        sb.author = c.author;
        try {
            List<NetSource.Chapter> toc = service.toc(src, sb);
            if (toc == null) return;
            for (NetSource.Chapter tc : toc) {
                String k = norm(tc.title);
                if (k.length() > 0 && !c.toc.containsKey(k)) c.toc.put(k, tc.url);
            }
        } catch (Exception e) {
            Log.w(TAG, "toc failed [" + src.name + "]: " + e.getMessage());
        }
    }

    /** 按规范化标题（精确 -> 包含 -> 序号）匹配章节 url。 */
    private String matchChapterUrl(LinkedHashMap<String, String> toc, String nt, String rawTitle) {
        if (nt.length() == 0) return null;
        String url = toc.get(nt);
        if (url != null) return url;
        // 包含关系（取最短的候选，降低误配）
        String best = null;
        for (Map.Entry<String, String> e : toc.entrySet()) {
            String k = e.getKey();
            if (k.length() > 0 && (k.contains(nt) || nt.contains(k))) {
                if (best == null || k.length() < best.length()) best = k;
            }
        }
        if (best != null) return toc.get(best);
        // 序号兜底：从「第N章」提取数字，按目录顺序取第 N 项
        int idx = chapterNumber(rawTitle);
        if (idx > 0 && idx <= toc.size()) {
            int i = 1;
            for (String v : toc.values()) { if (i++ == idx) return v; }
        }
        return null;
    }

    /** 在所有启用书源里搜索，收集高匹配候选，按分数排序。 */
    private BookMap buildMap(OnlineLibrary.OnlineBook book, List<LegadoSource> sources) {
        String title = norm(book.title);
        String author = norm(book.author);
        List<Candidate> cands = new ArrayList<Candidate>();
        for (LegadoSource src : sources) {
            if (!src.supportsSearch()) continue;
            List<LegadoService.Book> found;
            try {
                found = service.search(src, book.title, 1);
            } catch (Exception e) {
                continue;
            }
            if (found == null) continue;
            for (LegadoService.Book b : found) {
                int score = matchScore(title, author, norm(b.name), norm(b.author));
                if (score >= 60 && b.url != null && b.url.length() > 0) {
                    Candidate c = new Candidate();
                    c.sourceKey = src.key();
                    c.bookUrl = b.url;
                    c.name = b.name;
                    c.author = b.author;
                    c.score = score;
                    cands.add(c);
                }
            }
        }
        if (cands.isEmpty()) return null;
        Collections.sort(cands, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                return b.score - a.score;
            }
        });
        if (cands.size() > MAX_CANDIDATES) cands = new ArrayList<Candidate>(cands.subList(0, MAX_CANDIDATES));
        BookMap map = new BookMap();
        map.candidates.addAll(cands);
        return map;
    }

    /** 书名+作者匹配打分：书名相等 60，作者相等 40，包含关系酌情给分。 */
    private static int matchScore(String t1, String a1, String t2, String a2) {
        int s = 0;
        if (t1.equals(t2)) s += 60;
        else if (t1.length() > 0 && t2.length() > 0 && (t1.contains(t2) || t2.contains(t1))) s += 35;
        if (a1.length() > 0 && a1.equals(a2)) s += 40;
        else if (a1.length() > 0 && a2.length() > 0 && (a1.contains(a2) || a2.contains(a1))) s += 20;
        return s;
    }

    /** 规范化章节标题：去空白、标点、「第N章」前缀，用于匹配。 */
    private static String norm(String s) {
        if (s == null) return "";
        s = s.toLowerCase(Locale.CHINA).trim();
        s = s.replaceAll("[\\s，。！？、：:；;·\\-—_（）()\\[\\]【】《》\"'`]", "");
        s = s.replaceAll("^第[0-9零一二三四五六七八九十百千]+[章节回部卷篇]", "");
        s = s.replaceAll("^[0-9]+[章节回\\.、]", "");
        return s;
    }

    /** 提取「第N章」里的阿拉伯数字；中文数字粗略支持。 */
    private static int chapterNumber(String title) {
        if (title == null) return -1;
        Matcher m = Pattern.compile("第\\s*(\\d+)\\s*[章节回部卷篇]").matcher(title);
        if (m.find()) { try { return Integer.parseInt(m.group(1)); } catch (Exception ignored) {} }
        return -1;
    }

    private String srcName(String key) {
        LegadoSource s = store.find(key);
        return s == null ? "书源" : s.name;
    }

    private String sourceNameOf(String hit) {
        int bar = hit.indexOf('|');
        return bar < 0 ? "书源" : srcName(hit.substring(0, bar));
    }

    private File mapFile(OnlineLibrary.OnlineBook book) {
        String key = book.id + "|" + book.title + "|" + book.author;
        return new File(mapDir, Crdt.sha256Hex(Crdt.utf8(key)).substring(0, 24) + ".json");
    }

    private BookMap loadMap(OnlineLibrary.OnlineBook book) {
        File f = mapFile(book);
        if (!f.exists()) return null;
        try {
            String json = readUtf8(new FileInputStream(f));
            Map<String, Object> root = LiteJson.asObject(LiteJson.parse(json));
            if (root == null) return null;
            BookMap m = new BookMap();
            // 新格式：candidates 数组
            List<Object> cs = LiteJson.asArray(root.get("candidates"));
            if (cs != null) {
                for (Object o : cs) {
                    Map<String, Object> cm = LiteJson.asObject(o);
                    if (cm == null) continue;
                    Candidate c = new Candidate();
                    c.sourceKey = s(cm.get("sourceKey"));
                    c.bookUrl = s(cm.get("bookUrl"));
                    c.name = s(cm.get("name"));
                    c.author = s(cm.get("author"));
                    c.score = (int) num(cm.get("score"), 0);
                    if (c.sourceKey.length() > 0 && c.bookUrl.length() > 0) m.candidates.add(c);
                }
            } else {
                // 兼容旧格式：单源 + chapters(#toc#标题 -> url)
                Candidate c = new Candidate();
                c.sourceKey = s(root.get("sourceKey"));
                c.bookUrl = s(root.get("bookUrl"));
                c.name = s(root.get("name"));
                c.author = s(root.get("author"));
                c.score = 100;
                Map<String, Object> chs = LiteJson.asObject(root.get("chapters"));
                if (chs != null) {
                    for (Map.Entry<String, Object> e : chs.entrySet()) {
                        String k = e.getKey();
                        if (k.startsWith("#toc#")) c.toc.put(k.substring(5), s(e.getValue()));
                        else if (!k.contains("|") && s(e.getValue()).length() > 0) c.toc.put(k, s(e.getValue()));
                    }
                }
                c.tocTried = !c.toc.isEmpty();
                if (c.sourceKey.length() > 0 && c.bookUrl.length() > 0) m.candidates.add(c);
            }
            Map<String, Object> res = LiteJson.asObject(root.get("resolved"));
            if (res != null) {
                for (Map.Entry<String, Object> e : res.entrySet()) m.resolved.put(e.getKey(), s(e.getValue()));
            }
            if (m.candidates.isEmpty()) return null;
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveMap(OnlineLibrary.OnlineBook book, BookMap map) {
        StringBuilder b = new StringBuilder("{\"candidates\":[");
        for (int i = 0; i < map.candidates.size(); i++) {
            if (i > 0) b.append(',');
            Candidate c = map.candidates.get(i);
            b.append('{');
            b.append("\"sourceKey\":"); quote(b, c.sourceKey);
            b.append(",\"bookUrl\":"); quote(b, c.bookUrl);
            b.append(",\"name\":"); quote(b, c.name);
            b.append(",\"author\":"); quote(b, c.author);
            b.append(",\"score\":").append(c.score);
            b.append('}');
        }
        b.append("],\"resolved\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : map.resolved.entrySet()) {
            if (!first) b.append(',');
            first = false;
            quote(b, e.getKey()); b.append(':'); quote(b, e.getValue());
        }
        b.append("}}");
        try {
            FileOutputStream out = new FileOutputStream(mapFile(book));
            out.write(b.toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception e) {
            Log.w(TAG, "save map failed: " + e.getMessage());
        }
    }

    private static String readUtf8(FileInputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static String s(Object o) { return o == null ? "" : o.toString(); }
    private static double num(Object o, double def) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o instanceof String) { try { return Double.parseDouble(((String) o).trim()); } catch (Exception ignored) {} }
        return def;
    }

    private static void quote(StringBuilder b, String v) {
        b.append('"');
        if (v != null) {
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                if (c == '"' || c == '\\') b.append('\\');
                b.append(c);
            }
        }
        b.append('"');
    }
}
