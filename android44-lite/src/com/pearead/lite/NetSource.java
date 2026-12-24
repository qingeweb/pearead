package com.pearead.lite;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4 lite版网络书源引擎：HttpURLConnection + 轻量 JSON/HTML 解析，无 JS/GLES 依赖。
 *
 * 番茄小说走三条官方 Web 路由：
 *  - /api/book/info                 书名/作者/简介/封面
 *  - /api/reader/directory/detail   全书章节（按 realChapterOrder 正序）
 *  - /reader/{itemId}               正文 SSR（PUA 字体由 FanqieFontMap 还原）
 *
 * 之前从书目页 SSR 抓的 chapterList 本身标着“倒序”，只取前 50 章，
 * 所以既倒序又不完整；现在目录接口一次可取全书章节。
 */
final class NetSource {
    static final class NetException extends Exception {
        NetException(String m) { super(m); }
        NetException(String m, Throwable c) { super(m, c); }
    }

    static final class SearchHit {
        String title = "";
        String author = "";
        String url = "";
        String sourceName = "";
        boolean legado = false;
        String sourceKey = "";
        String intro = "";
        String coverUrl = "";
    }

    static final class BookInfo {
        String id = "";
        String title = "";
        String author = "";
        String description = "";
        String cover = "";
        int chapterTotal = -1;
    }

    static final class Rule {
        String name = "";
        String sourceId = "";
        String searchUrl = "";     // {q} 占位符
        String bookListRegex = ""; // 分组1=url, 2=title, 3=author(可选)
        String tocUrlTemplate = "";// {url} 占位符
        String contentRegex = "";  // 分组1=正文
        String charset = "UTF-8";
        boolean enabled = true;
        boolean decryptFont = false;
    }

    static final class Chapter {
        String id = "";
        String title = "";
        String url = "";
        String volume = "";
        int order = -1;
        boolean locked = false;
        boolean paid = false;
    }

    static final String FQ_ORIGIN_PUBLIC = "https://fanqienovel.com";
    private static final String FQ_ORIGIN = FQ_ORIGIN_PUBLIC;
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 4.4.2; JDRead) AppleWebKit/537.36 "
      + "(KHTML, like Gecko) Version/4.0 Mobile Safari/537.36";

    static List<Rule> builtInRules() {
        List<Rule> rules = new ArrayList<Rule>();
        Rule general = new Rule();
        general.name = "通用 HTML 小说站";
        general.sourceId = "general_html";
        general.searchUrl = "";
        general.bookListRegex = "<a[^>]+href=\"([^\"]+)\"[^>]*>([^<]{1,60})</a>";
        general.tocUrlTemplate = "{url}";
        general.contentRegex = "<div[^>]*id=\"content\"[^>]*>([\\s\\S]*?)</div>";
        general.charset = "UTF-8";
        rules.add(general);

        Rule fanqie = new Rule();
        fanqie.name = "番茄小说(字体还原)";
        fanqie.sourceId = "fanqie";
        fanqie.searchUrl = "";
        fanqie.bookListRegex = "";
        fanqie.tocUrlTemplate = "{url}";
        fanqie.contentRegex = "";
        fanqie.charset = "UTF-8";
        fanqie.decryptFont = true;
        rules.add(fanqie);
        return rules;
    }

    /** GET 文本，UTF-8 优先，替换字符过多则回退 GBK。 */
    static String fetch(String url, String charset) throws NetException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
                javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
                if (f != null) hs.setSSLSocketFactory(f);
                hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                    @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
                });
            }
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", FQ_ORIGIN + "/");
            int s = c.getResponseCode();
            if (s < 200 || s >= 300) throw new NetException("HTTP " + s);
            byte[] bytes = readAll(c.getInputStream());
            String text = decode(bytes, charset);
            int bad = 0;
            for (int i = 0; i < Math.min(text.length(), 2048); i++) {
                if (text.charAt(i) == '\uFFFD') bad++;
            }
            if (bad > 4 && !"GBK".equalsIgnoreCase(charset)) text = decode(bytes, "GBK");
            return text;
        } catch (NetException e) {
            throw e;
        } catch (Exception e) {
            throw new NetException("网络请求失败：" + e.getMessage(), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static String decode(byte[] bytes, String charset) {
        try {
            String s = new String(bytes, charset);
            if (s.length() > 0 && s.charAt(0) == '\uFEFF') return s.substring(1);
            return s;
        } catch (Exception e) {
            return new String(bytes);
        }
    }

    static String enc(String q, String charset) {
        try {
            return URLEncoder.encode(q, charset);
        } catch (Exception e) {
            return q;
        }
    }

    static List<SearchHit> search(Rule rule, String query) throws NetException {
        List<SearchHit> out = new ArrayList<SearchHit>();
        if (rule.searchUrl == null || rule.searchUrl.length() == 0) {
            throw new NetException("该源未配置搜索地址");
        }
        String url = rule.searchUrl.replace("{q}", enc(query, rule.charset));
        String html = fetch(url, rule.charset);
        if (rule.bookListRegex == null || rule.bookListRegex.length() == 0) return out;
        Matcher m = Pattern.compile(rule.bookListRegex).matcher(html);
        while (m.find() && out.size() < 40) {
            SearchHit hit = new SearchHit();
            try {
                hit.url = resolve(url, m.group(1));
                hit.title = stripTags(m.group(2) == null ? "" : m.group(2));
                hit.author = m.groupCount() >= 3 && m.group(3) != null
                        ? stripTags(m.group(3)) : "";
            } catch (Exception ignored) {
                continue;
            }
            hit.sourceName = rule.name;
            if (hit.title.length() > 0) out.add(hit);
        }
        return out;
    }

    /** 番茄榜单：从首页 SSR 提取编辑推荐书。 */
    static List<SearchHit> fanqieRank() throws NetException {
        List<SearchHit> out = new ArrayList<SearchHit>();
        String html = fetch(FQ_ORIGIN + "/", "UTF-8");
        Matcher m = Pattern.compile("\\\"bookId\\\":\\\"(\\d+)\\\",\\\"bookName\\\":\\\"([^\\\"]+)\\\"")
                .matcher(html);
        java.util.Set<String> seen = new java.util.HashSet<String>();
        while (m.find() && out.size() < 40) {
            String id = m.group(1), title = m.group(2);
            if (!seen.add(id)) continue;
            SearchHit h = new SearchHit();
            h.title = decodeEntities(title);
            h.url = FQ_ORIGIN + "/page/" + id;
            h.sourceName = "番茄小说";
            h.author = "番茄";
            out.add(h);
        }
        return out;
    }

    static String bookIdFromUrl(String url) {
        if (url == null) return "";
        Matcher m = Pattern.compile("(\\d{15,})").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    /** 番茄书籍信息（书名/作者/简介/封面/总章数）。 */
    static BookInfo fanqieBookInfo(String bookId) throws NetException {
        String json = fetch(FQ_ORIGIN + "/api/book/info?bookId=" + enc(bookId, "UTF-8"), "UTF-8");
        BookInfo info = new BookInfo();
        info.id = bookId;
        try {
            Map<String, Object> root = LiteJson.asObject(LiteJson.parse(json));
            Map<String, Object> data = root == null ? null : LiteJson.asObject(root.get("data"));
            if (data != null) {
                info.title = orEmpty(LiteJson.str(data.get("bookName")));
                info.author = orEmpty(LiteJson.str(data.get("authorName")));
                info.description = orEmpty(LiteJson.str(data.get("description")));
                if (info.description.length() == 0) info.description = orEmpty(LiteJson.str(data.get("abstract")));
                info.cover = orEmpty(LiteJson.str(data.get("thumbUrl")));
                if (info.cover.length() == 0) info.cover = orEmpty(LiteJson.str(data.get("sourceUri")));
            }
        } catch (Exception e) {
            throw new NetException("书籍信息解析失败：" + e.getMessage(), e);
        }
        return info;
    }

    /**
     * 番茄全书目录。按 realChapterOrder 升序，修复 SSR 页面自带的“倒序”。
     * 目录接口失败时回落到书目页 SSR，并把 SSR 的倒序列表反转。
     */
    static List<Chapter> fanqieDirectory(String bookId, String bookUrl) throws NetException {
        List<Chapter> out = new ArrayList<Chapter>();
        String json = null;
        try {
            json = fetch(FQ_ORIGIN + "/api/reader/directory/detail?bookId="
                    + enc(bookId, "UTF-8"), "UTF-8");
        } catch (NetException ignored) {
            // 回落 SSR
        }
        if (json != null && json.length() > 0) {
            try {
                Map<String, Object> root = LiteJson.asObject(LiteJson.parse(json));
                Map<String, Object> data = root == null ? null : LiteJson.asObject(root.get("data"));
                List<Object> volumes = data == null ? null : LiteJson.asArray(data.get("chapterListWithVolume"));
                if (volumes != null) {
                    for (Object vo : volumes) {
                        List<Object> chapters = LiteJson.asArray(vo);
                        if (chapters == null) continue;
                        for (Object co : chapters) {
                            Map<String, Object> m = LiteJson.asObject(co);
                            if (m == null) continue;
                            Chapter ch = new Chapter();
                            ch.id = orEmpty(LiteJson.str(m.get("itemId")));
                            ch.title = decodeEntities(orEmpty(LiteJson.str(m.get("title"))));
                            ch.volume = orEmpty(LiteJson.str(m.get("volume_name")));
                            String orderText = LiteJson.str(m.get("realChapterOrder"));
                            if (orderText != null && orderText.length() > 0) {
                                try { ch.order = Integer.parseInt(orderText.trim()); }
                                catch (NumberFormatException ignored) { ch.order = -1; }
                            } else {
                                ch.order = (int) LiteJson.dbl(m.get("realChapterOrder"), -1);
                            }
                            ch.locked = Boolean.TRUE.equals(m.get("isChapterLock"));
                            ch.paid = LiteJson.num(m.get("needPay"), 0) > 0;
                            ch.url = FQ_ORIGIN + "/reader/" + ch.id;
                            if (ch.id.length() > 0 && ch.title.length() > 0) out.add(ch);
                        }
                    }
                }
            } catch (Exception e) {
                out.clear();
            }
        }
        if (!out.isEmpty()) {
            boolean hasOrder = false;
            for (Chapter c : out) if (c.order > 0) { hasOrder = true; break; }
            if (!hasOrder) {
                for (int i = 0; i < out.size(); i++) out.get(i).order = i + 1;
            }
            Collections.sort(out, new Comparator<Chapter>() {
                @Override public int compare(Chapter a, Chapter b) {
                    if (a.order >= 0 && b.order >= 0 && a.order != b.order) {
                        return a.order < b.order ? -1 : 1;
                    }
                    return a.id.compareTo(b.id);
                }
            });
            return out;
        }
        List<Chapter> ssr = fanqieToc(bookUrl != null && bookUrl.length() > 0
                ? bookUrl : FQ_ORIGIN + "/page/" + bookId);
        Collections.reverse(ssr);
        for (int i = 0; i < ssr.size(); i++) ssr.get(i).order = i + 1;
        return ssr;
    }

    /** 番茄目录 SSR 兜底：只含前 50 章且为倒序，调用方需自行反转。 */
    static List<Chapter> fanqieToc(String bookUrl) throws NetException {
        List<Chapter> out = new ArrayList<Chapter>();
        String html = fetch(bookUrl, "UTF-8");
        Matcher m = Pattern.compile("\\\"itemId\\\":\\\"(\\d+)\\\",\\\"title\\\":\\\"([^\\\"]+)\\\"")
                .matcher(html);
        while (m.find()) {
            Chapter ch = new Chapter();
            ch.id = m.group(1);
            ch.title = decodeEntities(m.group(2));
            ch.url = FQ_ORIGIN + "/reader/" + ch.id;
            if (ch.title.length() > 0) out.add(ch);
        }
        return out;
    }

    /** 番茄正文：SSR chapterData.content，PUA 字符用映射表还原（兜底用）。 */
    static String fanqieContent(String chapterUrl) throws NetException {
        String html = fetch(chapterUrl, "UTF-8");
        String marker = "\"content\":\"";
        int s = html.indexOf(marker);
        if (s < 0) return "";
        s += marker.length();
        int end = html.indexOf("\",\"uid\":", s);
        if (end < 0) end = html.indexOf("\",\"chapter", s);
        if (end < 0) end = s + 200000;
        String content = html.substring(s, Math.min(end, html.length()));
        return decodeFanqieContent(content);
    }

    /** 正文结果：content=已还原文本，preview=true 表示锁定章节的试读片段。 */
    static final class ContentResult {
        String content = "";
        boolean preview = false;
        int wordCount = 0;
    }

    /**
     * 番茄正文（首选）：官方 JSON API /api/reader/full，纯 JSON 无 SSR 截取开销，
     * 用 ismobile 头 + UA 获取。免费章节返回全文；锁定章节服务端只给试读片段，
     * 通过 chapterWordNumber 与实际字数对比标记 preview。失败时回落 SSR。
     */
    static ContentResult fanqieContentFull(String itemId) throws NetException {
        // 首选：App DH 签名通道（x-argus/x-ladon + DH），付费锁章也返回全文。
        try {
            FanqieApi.Content c = FanqieApi.content(itemId);
            ContentResult out = new ContentResult();
            out.content = c.text;
            out.wordCount = c.text.length();
            out.preview = false; // 锁章已拿全文
            return out;
        } catch (Exception ignored) {
            // 回落 Web 通道
        }
        String json = null;
        try {
            json = fetchWithHeaders(FQ_ORIGIN + "/api/reader/full?itemId=" + enc(itemId, "UTF-8"),
                    "UTF-8", SPIDER_UA, "1");
        } catch (NetException ignored) {}
        ContentResult out = new ContentResult();
        if (json != null && json.length() > 0) {
            try {
                Map<String, Object> root = LiteJson.asObject(LiteJson.parse(json));
                Map<String, Object> data = root == null ? null : LiteJson.asObject(root.get("data"));
                Map<String, Object> cd = data == null ? null : LiteJson.asObject(data.get("chapterData"));
                if (cd != null) {
                    String raw = orEmpty(LiteJson.str(cd.get("content")));
                    out.content = decodeFanqieContent(raw);
                    out.wordCount = (int) LiteJson.dbl(cd.get("chapterWordNumber"), 0);
                    boolean locked = Boolean.TRUE.equals(cd.get("isChapterLock"))
                            || LiteJson.num(cd.get("needPay"), 0) > 0;
                    // 服务端只给试读：实际字数明显小于标称字数。
                    out.preview = locked || (out.wordCount > 0 && out.content.length() < out.wordCount * 0.7);
                    if (out.content.length() > 0) return out;
                }
            } catch (Exception ignored) {}
        }
        // 回落 SSR
        out.content = fanqieContent(FQ_ORIGIN + "/reader/" + itemId);
        return out;
    }

    private static String decodeFanqieContent(String content) {
        content = content.replace("\\u003C", "<").replace("\\u003E", ">")
                         .replace("\\u002F", "/").replace("\\u0026", "&")
                         .replace("\\\"", "\"").replace("\\n", "\n")
                         .replace("\\\\", "\\");
        content = content.replaceAll("<br\\s*/?>", "\n")
                         .replaceAll("</p>", "\n")
                         .replaceAll("<[^>]+>", "");
        content = decodeEntities(content);
        StringBuilder sb = new StringBuilder(content.length());
        for (int i = 0; i < content.length(); i++) {
            sb.append(FanqieFontMap.decode(content.charAt(i)));
        }
        return sb.toString().trim();
    }

    private static final String SPIDER_UA =
        "Mozilla/5.0 (compatible; Baiduspider/2.0; +http://www.baidu.com/search/spider.html)";

    /** 带自定义 UA 与 ismobile 头的 GET，用于番茄风控接口。 */
    private static String fetchWithHeaders(String url, String charset, String ua, String ismobile)
            throws NetException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
                javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
                if (f != null) hs.setSSLSocketFactory(f);
                hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                    @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
                });
            }
            c.setRequestMethod("GET");
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("ismobile", ismobile);
            c.setRequestProperty("Referer", FQ_ORIGIN + "/");
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            int s = c.getResponseCode();
            if (s < 200 || s >= 300) throw new NetException("HTTP " + s);
            return decode(readAll(c.getInputStream()), charset);
        } catch (NetException e) {
            throw e;
        } catch (Exception e) {
            throw new NetException("网络请求失败：" + e.getMessage(), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static List<Chapter> toc(Rule rule, String bookUrl) throws NetException {
        if (rule.decryptFont) return fanqieToc(bookUrl);
        List<Chapter> out = new ArrayList<Chapter>();
        String url = rule.tocUrlTemplate == null || rule.tocUrlTemplate.length() == 0
                ? bookUrl : rule.tocUrlTemplate.replace("{url}", bookUrl);
        String html = fetch(url, rule.charset);
        Matcher m = Pattern.compile("<a[^>]+href=\"([^\"]+)\"[^>]*>([^<]{1,80})</a>").matcher(html);
        while (m.find()) {
            Chapter ch = new Chapter();
            ch.url = resolve(url, m.group(1));
            ch.title = stripTags(m.group(2));
            if (ch.title.length() > 0) out.add(ch);
        }
        return out;
    }

    static String content(Rule rule, String chapterUrl) throws NetException {
        if (rule.decryptFont) return fanqieContent(chapterUrl);
        String html = fetch(chapterUrl, rule.charset);
        String body = html;
        if (rule.contentRegex != null && rule.contentRegex.length() > 0) {
            Matcher m = Pattern.compile(rule.contentRegex).matcher(html);
            if (m.find()) body = m.group(1);
        }
        body = body.replaceAll("<br\\s*/?>", "\n")
                   .replaceAll("</p>", "\n")
                   .replaceAll("<[^>]+>", "");
        return decodeEntities(body).trim();
    }

    private static String stripTags(String s) {
        return decodeEntities(s.replaceAll("<[^>]+>", "").trim());
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        return s.replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'");
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    static String resolve(String base, String href) {
        if (href == null) return base;
        if (href.startsWith("http://") || href.startsWith("https://")) return href;
        try {
            return new URL(new URL(base), href).toString();
        } catch (Exception e) {
            if (href.startsWith("/")) {
                int p = base.indexOf("//");
                p = base.indexOf('/', p + 2);
                return p >= 0 ? base.substring(0, p) + href : base + href;
            }
            int slash = base.lastIndexOf('/');
            return slash >= 0 ? base.substring(0, slash + 1) + href : base + href;
        }
    }

    private NetSource() { throw new AssertionError(); }
}
