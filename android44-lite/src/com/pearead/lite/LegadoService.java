package com.pearead.lite;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Full Legado chain: explore/search → book info → TOC → chapter content. */
final class LegadoService {
    static final class Book {
        String sourceKey = "";
        String sourceName = "";
        String url = "";
        String name = "";
        String author = "";
        String intro = "";
        String coverUrl = "";
        String tocUrl = "";
        String lastChapter = "";
        String wordCount = "";
    }

    private final LegadoStore store;
    private final LegadoHttp http;
    private final LegadoRule rule;
    private final LegadoJs js;
    private static final int MAX_PAGES = 20;

    LegadoService(LegadoStore store) {
        this.store = store;
        this.http = new LegadoHttp(store);
        this.rule = new LegadoRule();
        this.js = new LegadoJs(store, http, rule);
    }

    private LegadoRule.Ctx ctx(LegadoSource src, String baseUrl, String key, int page) {
        LegadoRule.Ctx c = new LegadoRule.Ctx();
        c.source = src;
        c.store = store;
        c.http = http;
        c.js = js;
        c.baseUrl = baseUrl == null || baseUrl.isEmpty() ? src.url : baseUrl;
        c.key = key == null ? "" : key;
        c.page = page;
        c.vars = store.variables(src.key());
        return c;
    }

    private LegadoHttp.Request prepare(String template, LegadoSource src,
                                       LegadoRule.Ctx ctx, String key, int page) {
        String t = template == null ? "" : template.trim();
        if (t.isEmpty()) return null;
        if (t.startsWith("@js:")) {
            Object v = js.eval(t.substring(4), ctx);
            t = v == null ? "" : v.toString().trim();
        }
        if (t.contains("<js>")) {
            Pattern p = Pattern.compile("<js>([\\s\\S]*?)</js>", Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(t);
            StringBuilder b = new StringBuilder();
            int last = 0;
            while (m.find()) {
                b.append(t, last, m.start());
                Object v = js.eval(m.group(1).trim(), ctx);
                String tail = t.substring(m.end()).trim();
                if (v != null && !v.toString().trim().isEmpty() && tail.isEmpty()) b.append(v.toString().trim());
                last = m.end();
            }
            b.append(t.substring(last));
            t = b.toString().trim();
        }
        if (t.indexOf("@@") >= 0 && t.indexOf("@@", 2) > 0) {
            // rule-based URL: @@rule@@
            int a = t.indexOf("@@");
            int z = t.indexOf("@@", a + 2);
            if (z > a) {
                String expr = t.substring(a + 2, z);
                String val = rule.evalString(expr, ctx.content, ctx, false);
                t = t.substring(0, a) + val + t.substring(z + 2);
            }
        }
        if (t.contains("{{")) {
            Pattern p = Pattern.compile("\\{\\{([\\s\\S]*?)\\}\\}");
            Matcher m = p.matcher(t);
            StringBuilder b = new StringBuilder();
            int last = 0;
            while (m.find()) {
                b.append(t, last, m.start());
                String inner = m.group(1).trim();
                if (inner.equals("key") || inner.equals("page") || inner.equals("baseUrl")
                        || inner.startsWith("@get:")) {
                    b.append(m.group(0));
                } else {
                    Object v = js.eval(inner, ctx);
                    b.append(v == null ? "" : v.toString());
                }
                last = m.end();
            }
            b.append(t.substring(last));
            t = b.toString();
        }
        String url = LegadoHttp.interpolate(t, key, page, ctx.baseUrl, ctx.vars, true);
        LegadoHttp.Request req = new LegadoHttp.Request();
        req.url = LegadoHttp.resolve(ctx.baseUrl, url);
        return req;
    }

    private Map<String, Object> rules(String json) {
        return LegadoSource.rules(json);
    }

    private String ruleValue(Map<String, Object> r, String key) {
        return r == null ? "" : LegadoSource.s(r.get(key));
    }

    List<Book> search(LegadoSource src, String keyword, int page) throws NetSource.NetException {
        if (!src.supportsSearch()) throw new NetSource.NetException("书源未配置搜索规则");
        LegadoRule.Ctx ctx = ctx(src, src.url, keyword, page);
        LegadoHttp.Request req = prepare(src.searchUrl, src, ctx, keyword, page);
        if (req == null || req.url.isEmpty()) throw new NetSource.NetException("搜索地址为空");
        LegadoHttp.Response resp = http.send(req, src);
        ctx.baseUrl = resp.url;
        ctx.content = resp.body;
        ctx.vars = store.variables(src.key());
        return parseBooks(src, rules(src.ruleSearch), resp.body, ctx, keyword);
    }

    List<Book> explore(LegadoSource src, String url, int page) throws NetSource.NetException {
        LegadoRule.Ctx ctx = ctx(src, url, "", page);
        LegadoHttp.Request req = prepare(url, src, ctx, "", page);
        LegadoHttp.Response resp = http.send(req, src);
        ctx.baseUrl = resp.url;
        ctx.content = resp.body;
        Map<String, Object> r = rules(src.ruleExplore.isEmpty() ? src.ruleSearch : src.ruleExplore);
        return parseBooks(src, r, resp.body, ctx, "");
    }

    /** Parse discover channels from exploreUrl (Name::URL lines, JSON, @js:). */
    List<Book> channels(LegadoSource src) throws NetSource.NetException {
        List<Book> out = new ArrayList<Book>();
        String raw = src.exploreUrl.trim();
        if (raw.isEmpty()) return out;
        if (raw.startsWith("@js:") || raw.startsWith("<js>")) {
            String code = raw.startsWith("@js:") ? raw.substring(4) : raw.replaceAll("(?s)^<js>|</js>$", "");
            Object v = js.eval(code, ctx(src, src.url, "", 1));
            raw = v == null ? "" : v.toString().trim();
        }
        if (raw.startsWith("[")) {
            try {
                List<Object> arr = LiteJson.asArray(LiteJson.parse(raw));
                if (arr != null) {
                    for (Object o : arr) {
                        Map<String, Object> m = LiteJson.asObject(o);
                        if (m == null) continue;
                        Book b = new Book();
                        b.name = LegadoSource.s(m.get("title"));
                        b.url = LegadoSource.s(m.get("url"));
                        if (!b.name.isEmpty() && !b.url.isEmpty()) out.add(b);
                    }
                    return out;
                }
            } catch (Exception ignored) {}
        }
        for (String line : raw.split("[\\r\\n&]+")) {
            int i = line.indexOf("::");
            if (i <= 0) continue;
            Book b = new Book();
            b.name = line.substring(0, i).trim();
            b.url = line.substring(i + 2).trim();
            if (!b.name.isEmpty() && !b.url.isEmpty()) out.add(b);
        }
        return out;
    }

    private List<Book> parseBooks(LegadoSource src, Map<String, Object> r,
                                  String html, LegadoRule.Ctx ctx, String key) {
        List<Book> out = new ArrayList<Book>();
        if (r == null) return out;
        List<String> elements = rule.evalElements(ruleValue(r, "bookList"), html, ctx);
        for (String el : elements) {
            Book b = new Book();
            b.sourceKey = src.key();
            b.sourceName = src.name;
            b.name = rule.evalString(ruleValue(r, "name"), el, ctx, false);
            b.url = rule.evalString(ruleValue(r, "bookUrl"), el, ctx, true);
            if (b.name.isEmpty() || b.url.isEmpty()) continue;
            b.author = rule.evalString(ruleValue(r, "author"), el, ctx, false);
            b.intro = rule.evalString(ruleValue(r, "intro"), el, ctx, false);
            b.coverUrl = rule.evalString(ruleValue(r, "coverUrl"), el, ctx, true);
            b.lastChapter = rule.evalString(ruleValue(r, "lastChapter"), el, ctx, false);
            b.wordCount = rule.evalString(ruleValue(r, "wordCount"), el, ctx, false);
            b.tocUrl = rule.evalString(ruleValue(r, "bookUrl"), el, ctx, true);
            out.add(b);
        }
        return out;
    }

    void fillBookInfo(LegadoSource src, Book book) throws NetSource.NetException {
        Map<String, Object> r = rules(src.ruleBookInfo);
        if (r.isEmpty() || book.url.isEmpty()) return;
        LegadoRule.Ctx ctx = ctx(src, book.url, "", 1);
        ctx.bookFields.put("name", book.name);
        ctx.bookFields.put("author", book.author);
        ctx.bookFields.put("bookUrl", book.url);
        LegadoHttp.Request req = prepare(book.url, src, ctx, "", 1);
        LegadoHttp.Response resp = http.send(req, src);
        ctx.baseUrl = resp.url;
        ctx.content = resp.body;
        String init = ruleValue(r, "init");
        if (!init.isEmpty()) rule.evalString(init, resp.body, ctx, false);
        String name = rule.evalString(ruleValue(r, "name"), resp.body, ctx, false);
        if (!name.isEmpty()) book.name = name;
        String author = rule.evalString(ruleValue(r, "author"), resp.body, ctx, false);
        if (!author.isEmpty()) book.author = author;
        String intro = rule.evalString(ruleValue(r, "intro"), resp.body, ctx, false);
        if (!intro.isEmpty()) book.intro = intro;
        String cover = rule.evalString(ruleValue(r, "coverUrl"), resp.body, ctx, true);
        if (!cover.isEmpty()) book.coverUrl = cover;
        String toc = rule.evalString(ruleValue(r, "tocUrl"), resp.body, ctx, true);
        if (!toc.isEmpty()) book.tocUrl = toc;
        String last = rule.evalString(ruleValue(r, "lastChapter"), resp.body, ctx, false);
        if (!last.isEmpty()) book.lastChapter = last;
    }

    List<NetSource.Chapter> toc(LegadoSource src, Book book) throws NetSource.NetException {
        Map<String, Object> r = rules(src.ruleToc);
        String listRule = ruleValue(r, "chapterList");
        if (listRule.isEmpty()) throw new NetSource.NetException("书源未配置目录规则");
        String start = book.tocUrl.isEmpty() ? book.url : book.tocUrl;
        List<String> queue = new ArrayList<String>();
        queue.add(start);
        List<String> visited = new ArrayList<String>();
        List<NetSource.Chapter> out = new ArrayList<NetSource.Chapter>();
        while (!queue.isEmpty() && visited.size() < MAX_PAGES) {
            String url = queue.remove(0);
            if (url.isEmpty() || visited.contains(url)) continue;
            visited.add(url);
            LegadoRule.Ctx ctx = ctx(src, url, "", 1);
            ctx.bookFields.put("name", book.name);
            ctx.bookFields.put("author", book.author);
            ctx.bookFields.put("bookUrl", book.url);
            ctx.bookFields.put("tocUrl", start);
            LegadoHttp.Response resp = http.send(prepare(url, src, ctx, "", 1), src);
            ctx.baseUrl = resp.url;
            ctx.content = resp.body;
            Object body = resp.body;
            String pre = ruleValue(r, "preUpdateJs");
            if (!pre.isEmpty()) {
                ctx.result = body;
                Object v = js.eval(pre, ctx);
                if (v != null && !v.toString().isEmpty()) body = v.toString();
            }
            List<String> elements = rule.evalElements(listRule, raw(body), ctx);
            for (String el : elements) {
                String title = rule.evalString(ruleValue(r, "chapterName"), el, ctx, false);
                String chUrl = rule.evalString(ruleValue(r, "chapterUrl"), el, ctx, true);
                if (title.isEmpty() || chUrl.isEmpty()) continue;
                NetSource.Chapter c = new NetSource.Chapter();
                c.title = title;
                c.url = chUrl;
                c.id = hash(chUrl);
                c.order = out.size() + 1;
                String volume = rule.evalString(ruleValue(r, "isVolume"), el, ctx, false);
                c.volume = "1".equals(volume) || "true".equalsIgnoreCase(volume) ? title : "";
                out.add(c);
            }
            String next = ruleValue(r, "nextTocUrl");
            if (!next.isEmpty()) {
                for (String nu : rule.evalStringList(next, raw(body), ctx, true)) {
                    if (!nu.isEmpty() && !visited.contains(nu) && !queue.contains(nu)) queue.add(nu);
                }
            }
        }
        return out;
    }

    String content(LegadoSource src, Book book, NetSource.Chapter chapter) throws NetSource.NetException {
        Map<String, Object> r = rules(src.ruleContent);
        String contentRule = ruleValue(r, "content");
        if (contentRule.isEmpty()) throw new NetSource.NetException("书源未配置正文规则");
        List<String> visited = new ArrayList<String>();
        String next = chapter.url;
        StringBuilder parts = new StringBuilder();
        while (next != null && !next.isEmpty() && visited.size() < MAX_PAGES && !visited.contains(next)) {
            visited.add(next);
            LegadoRule.Ctx ctx = ctx(src, next, "", 1);
            ctx.bookFields.put("name", book.name);
            ctx.bookFields.put("author", book.author);
            ctx.bookFields.put("bookUrl", book.url);
            ctx.chapterFields.put("title", chapter.title);
            ctx.chapterFields.put("url", chapter.url);
            ctx.chapterFields.put("index", String.valueOf(chapter.order));
            LegadoHttp.Response resp = http.send(prepare(next, src, ctx, "", 1), src);
            ctx.baseUrl = resp.url;
            ctx.content = resp.body;
            String webJs = ruleValue(r, "webJs");
            if (!webJs.isEmpty()) {
                ctx.result = resp.body;
                Object v = js.eval(webJs, ctx);
                if (v != null && !v.toString().isEmpty()) ctx.content = v.toString();
            }
            String chunk = rule.evalString(contentRule, ctx.content, ctx, false);
            if (src.type == 2) {
                // 漫画源正文是 <img> 图片列表，走 Jsoup.text() 会把标签全剥掉，必须保留原始标记。
                if (chunk != null && !chunk.trim().isEmpty()) {
                    if (parts.length() > 0) parts.append('\n');
                    parts.append(chunk.trim());
                }
            } else {
                List<String> paragraphs = LegadoRule.htmlToParagraphs(chunk);
                for (String p : paragraphs) {
                    if (parts.length() > 0) parts.append('\n');
                    parts.append(p);
                }
            }
            String nextRule = ruleValue(r, "nextContentUrl");
            if (!nextRule.isEmpty()) {
                List<String> nexts = rule.evalStringList(nextRule, ctx.content, ctx, true);
                next = nexts.isEmpty() ? null : nexts.get(0);
            } else next = null;
        }
        String text = parts.toString();
        String replace = ruleValue(r, "replaceRegex");
        if (!replace.isEmpty()) text = LegadoRule.applyReplaceRegex(text, replace);
        return text;
    }

    private static String raw(Object o) { return o == null ? "" : o.toString(); }

    private static String hash(String s) {
        String h = Crdt.sha256Hex(Crdt.utf8(s));
        return h.length() >= 20 ? h.substring(0, 20) : h;
    }

}
