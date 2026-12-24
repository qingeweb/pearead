package com.pearead.lite;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 番茄 App 数据接口（走签名引擎，锁章也返回全文）。
 *
 * 数据来源：FQWeb（yanygm/FQWeb，移植自 pearead Rust core）。
 * - 正文：novel.snssdk.com/api/novel/book/reader/content/v1 （x-argus + x-ladon + DH）
 * - 搜索/目录/榜单：reading.snssdk.com/reading/bookapi/* （xGorgon）
 *
 * 全部用 HttpURLConnection + 现有 Tls 工厂，API19 兼容。
 */
final class FanqieApi {

    static final class ApiException extends Exception {
        ApiException(String m) { super(m); }
        ApiException(String m, Throwable c) { super(m, c); }
    }

    /** 书卡（搜索/榜单/书城通用）。 */
    static final class Book {
        String id = "";
        String title = "";
        String author = "";
        String cover = "";
        String intro = "";
        String category = "";
        String newChapter = "";
        String wordNumber = "";
        String score = "";
        String readCount = "";      // 在读人数（上游 read_count）
        String firstChapterItemId = ""; // 官方听书/漫画首章 item_id
        String genre = "";          // 0=小说 1=漫画 2=有声书
        int creationStatus = -1;    // 0=完结 1=连载中 4=停更 -1=未知
    }

    /** 章节（目录）。 */
    static final class Chapter {
        String id = "";
        String title = "";
        int order = -1;
        boolean locked = false;
    }

    /** 正文结果。 */
    static final class Content {
        String title = "";
        String text = "";
        String payStatus = "";
        String bookId = "";
        String bookName = "";
    }

    private static final String UA_APP = "com.dragon.read";
    private static final String UA_NOVEL =
            "com.ss.android.article.news/13400 (Linux; U; Android 10; zh_CN; "
            + "tb8788p1_64_bsp; Build/QQ3A.200805.001; Cronet/TTNetVersion:fc4cebd3 "
            + "2024-12-10 QuicVersion:d9628e3d 2024-10-11)";

    // ------------------------------------------------------------------
    // 正文（App DH 通道，锁章全文）
    // ------------------------------------------------------------------
    static Content content(String itemId) throws ApiException {
        // 番茄服务端偶发返回损坏的 DH 密文（同一章第一次乱码、重试即正常，实测复现），
        // 因此对乱码结果重试；每次重新生成 DH 密钥对 + 时间戳，避免命中坏缓存。
        ApiException last = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            if (attempt > 0) {
                // 等跨过秒边界，让 x-khronos/argus 签名随时间变化，避免命中坏响应缓存
                try { Thread.sleep(350); } catch (InterruptedException ignored) { }
            }
            try {
                Content out = contentOnce(itemId, attempt);
                if (looksGarbled(out.text)) {
                    last = new ApiException("正文解密乱码，重试 " + attempt);
                    continue;
                }
                return out;
            } catch (ApiException e) {
                last = e;
            }
        }
        throw last != null ? last : new ApiException("正文获取失败");
    }

    /** 单次正文请求。nonce 用于重试时打散签名，避免命中服务端坏响应缓存。 */
    private static Content contentOnce(String itemId, int attempt) throws ApiException {
        String query = "aid=13&app_name=novelapp&channel=0&device_platform=android"
                + "&device_type=25053RT47C&item_id=" + enc(itemId)
                + "&os_version=10&support_image=1&version_code=66.9";
        String url = "https://novel.snssdk.com/api/novel/book/reader/content/v1?" + query;
        long ts = System.currentTimeMillis() / 1000L;

        FanqieSign.DhResult dh = FanqieSign.generateY(null);
        String argus = FanqieSign.argusSign(query, ts, 13, FanqieSign.LC_ID, "", "", null);
        String ladon = FanqieSign.ladonEncrypt(ts, FanqieSign.LC_ID, 13, null);

        java.util.Map<String, String> headers = new java.util.LinkedHashMap<String, String>();
        headers.put("User-Agent", UA_NOVEL);
        headers.put("Accept-Encoding", "gzip, deflate");
        headers.put("y", dh.y);
        headers.put("x-ss-req-ticket", String.valueOf(ts * 1000L));
        headers.put("x-khronos", String.valueOf(ts));
        headers.put("x-ladon", ladon);
        headers.put("x-argus", argus);

        Resp resp = httpGet(url, headers, 20000);
        if (resp.code != 200) throw new ApiException("HTTP " + resp.code);
        String json = new String(resp.body, java.nio.charset.Charset.forName("UTF-8"));
        Map<String, Object> root = null;
        try { root = LiteJson.asObject(LiteJson.parse(json)); }
        catch (Exception e) { throw new ApiException("正文 JSON 解析失败", e); }
        if (root == null) throw new ApiException("正文响应为空");
        String code = S(root.get("code"));
        // 兼容 "0" / 数值 0（S 已定点化）以及极端情况下的 "0.0"
        if (!"0".equals(code) && !"0.0".equals(code)) throw new ApiException("接口 code=" + code);
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) throw new ApiException("正文 data 为空");

        String c = headerIgnoreCase(resp.headers, "c");
        String contentB64 = S(data.get("content"));
        if (c == null || c.length() == 0 || "1".equals(c)) c = contentB64;
        String serverY = headerIgnoreCase(resp.headers, "y");
        if (serverY == null || serverY.length() == 0 || c == null || c.length() == 0)
            throw new ApiException("响应缺少 DH 公钥或密文");

        String html = FanqieSign.decryptDh(serverY, c, dh.a);
        Content out = new Content();
        out.title = cleanTitle(html);
        out.text = cleanContent(html);
        out.payStatus = S(LiteJson.asObject(data.get("pay_status")).get("status"));
        Map<String, Object> novel = LiteJson.asObject(data.get("novel_data"));
        if (novel != null) {
            out.bookId = S(novel.get("book_id"));
            out.bookName = S(novel.get("book_name"));
        }
        if (out.text.length() == 0) throw new ApiException("解密后正文为空");
        return out;
    }

    /** 乱码检测：U+FFFD 替换符或不可见控制字符占比过高即判为坏解密，触发重试。 */
    private static boolean looksGarbled(String s) {
        if (s == null || s.length() == 0) return true;
        int bad = 0, n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || c >= 0x20) n++;
            if (c == 0xFFFD || (c < 0x20 && c != '\n' && c != '\r' && c != '\t')) bad++;
        }
        return n > 0 && bad * 10 > n; // 坏字符超过 10% 视为乱码
    }

    // ------------------------------------------------------------------
    // xGorgon 元数据（搜索 / 目录 / 榜单）
    // ------------------------------------------------------------------
    private static String deviceHeader = null;

    /** 设备注册（TT 加密 + device_register），拿 device_id/iid。失败返回空串（部分接口可免设备）。 */
    static synchronized String getDeviceHeader() {
        if (deviceHeader != null) return deviceHeader;
        deviceHeader = "";
        try {
            String androidId = hex(randomBytes(8));
            String digest = md5Hex(androidId.getBytes(java.nio.charset.Charset.forName("US-ASCII")));
            String openudid = (digest + digest.substring(0, 8)).toLowerCase(Locale.US);
            String payload = "{\"header\":{\"package\":\"com.dragon.read\",\"openudid\":\""
                    + openudid + "\",\"device_model\":\"25053RT47C\"}}";
            byte[] body = ttEncrypt(payload);
            java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
            h.put("User-Agent", UA_APP);
            h.put("Content-Type", "application/json");
            Resp resp = httpPost("https://i.snssdk.com/service/2/device_register/", body, h, 10000);
            String json = new String(resp.body, java.nio.charset.Charset.forName("UTF-8"));
            Map<String, Object> j = LiteJson.asObject(LiteJson.parse(json));
            String did = S(j.get("device_id_str"));
            if (did.length() == 0) did = S(j.get("device_id"));
            String iid = S(j.get("install_id_str"));
            if (iid.length() == 0) iid = S(j.get("install_id"));
            if (did.length() > 0 && iid.length() > 0)
                deviceHeader = "device_id=" + did + "&device_type=25053RT47C&iid=" + iid;
        } catch (Exception ignored) {}
        return deviceHeader;
    }

    /** TT 加密（设备注册 body）。 */
    private static byte[] ttEncrypt(String data) throws Exception {
        byte[] constKey = FanqieSign.b64d(
                "TdTC5rgxYgkOUrPHpnM7pByyRiuCmrWKGWs521cXdST0m69/"
                + "COjWjSanLjfBqVovHwWlGJKu8pSXMrYqOKrdWA==");
        byte[] value = randomBytes(32);
        byte[] s1 = sha512(value);
        byte[] s2 = sha512(concat(s1, constKey));
        byte[] key = java.util.Arrays.copyOfRange(s2, 0, 16);
        byte[] iv = java.util.Arrays.copyOfRange(s2, 16, 32);
        byte[] gz = gzip(data.getBytes(java.nio.charset.Charset.forName("UTF-8")));
        byte[] plain = concat(sha512(gz), gz);
        byte[] ct = aesCbcPkcs7Enc(plain, key, iv);
        return concat(new byte[]{116, 99, 5, 16, 0, 0}, value, ct);
    }

    /** 搜索（App 接口，xGorgon 签名）。 */
    static List<Book> search(String keyword) throws ApiException {
        return search(keyword, 0);
    }

    /** 搜索并分页（offset 为结果偏移，用于无限下滑）。 */
    static List<Book> search(String keyword, int offset) throws ApiException {
        List<Book> out = new ArrayList<Book>();
        String params = "q=" + enc(keyword) + "&offset=" + Math.max(0, offset) + "&search_id=";
        Map<String, Object> root = gorgonJson("search/search", params);
        if (root == null) return out;
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        List<Object> rows = LiteJson.asArray(data.get("search_result"));
        if (rows == null) rows = LiteJson.asArray(data.get("result"));
        if (rows == null) return out;
        for (Object o : rows) {
            Map<String, Object> m = LiteJson.asObject(o);
            if (m == null) continue;
            Map<String, Object> bd = LiteJson.asObject(m.get("book_data"));
            Book b = parseBook(bd != null ? bd : m);
            // 番茄搜索接口会把「用户XXXXXX」发布的短剧/影视解说/杂谈混进结果，
            // 这类内容没有正式分类（category 为空）；正式小说必有分类。
            if (isFormalBook(b)) out.add(b);
        }
        return out;
    }

    /** 正式书籍判定：必须有官方分类，且作者不是 UGC 数字用户。 */
    static boolean isFormalBook(Book b) {
        if (b == null || b.id == null || b.id.length() == 0
                || b.title == null || b.title.length() == 0) return false;
        if (b.category == null || b.category.length() == 0) return false;
        String a = b.author == null ? "" : b.author.trim();
        if (a.startsWith("用户") && a.length() > 2) {
            boolean digits = true;
            for (int i = 2; i < a.length(); i++) {
                char c = a.charAt(i);
                if (c < '0' || c > '9') { digits = false; break; }
            }
            if (digits) return false;
        }
        return true;
    }

    /** 书籍详情（App 接口）。 */
    static Book detail(String bookId) throws ApiException {
        Map<String, Object> root = gorgonJson("book/detail",
                "book_id=" + enc(bookId));
        if (root == null) return null;
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return null;
        Map<String, Object> bd = LiteJson.asObject(data.get("book_data"));
        return parseBook(bd != null ? bd : data);
    }

    /**
     * 榜单/推荐（App 首页信息流）。
     * channel: male -> bookstore/homepage（男生），female -> bookmall/homepage（女生）。
     * 返回 [{name, books:[Book]}, ...]，每个 cell 是一个榜单/推荐分组。
     */
    static final class Group {
        public String name = "";
        public List<Book> books = new ArrayList<Book>();
    }

    static List<Group> discovery(String channel) throws ApiException {
        String path = "bookmall/homepage".equals(channel) ? "bookmall/homepage" : "bookstore/homepage";
        Map<String, Object> root = gorgonJson(path, "");
        List<Group> groups = new ArrayList<Group>();
        if (root == null) return groups;
        List<Object> cells = LiteJson.asArray(root.get("data"));
        if (cells == null) return groups;
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (Object co : cells) {
            Map<String, Object> cell = LiteJson.asObject(co);
            if (cell == null) continue;
            String name = decSearch(S(cell.get("cell_name")));
            if (name.length() == 0) name = decSearch(S(cell.get("cell_title")));
            if (name.length() == 0) name = decSearch(S(cell.get("title")));
            Object bdObj = cell.get("book_data");
            if (bdObj == null) bdObj = cell.get("data");
            Map<String, Object> bdMap = LiteJson.asObject(bdObj);
            List<Object> list = bdMap != null ? LiteJson.asArray(bdMap.get("data")) : LiteJson.asArray(bdObj);
            if (list == null) continue;
            Group g = new Group();
            g.name = name.length() > 0 ? name : "推荐";
            for (Object x : list) {
                Map<String, Object> xm = LiteJson.asObject(x);
                if (xm == null) continue;
                Map<String, Object> bi = LiteJson.asObject(xm.get("book_info"));
                Book b = parseBook(bi != null ? bi : xm);
                if (b.id.length() > 0 && b.title.length() > 0) g.books.add(b);
            }
            if (!g.books.isEmpty() && seen.add(g.name)) groups.add(g);
        }
        return groups;
    }

    /** 目录（App 接口，xGorgon）。 */
    static List<Chapter> directory(String bookId) throws ApiException {
        List<Chapter> out = new ArrayList<Chapter>();
        Map<String, Object> root = gorgonJson("directory/list",
                "book_id=" + enc(bookId));
        if (root == null) return out;
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        List<Object> items = LiteJson.asArray(data.get("chapter_list"));
        if (items == null) items = LiteJson.asArray(data.get("item_list"));
        if (items == null) return out;
        for (Object o : items) {
            Map<String, Object> m = LiteJson.asObject(o);
            if (m == null) continue;
            Chapter c = new Chapter();
            c.id = S(m.get("item_id"));
            if (c.id.length() == 0) c.id = S(m.get("itemId"));
            c.title = decSearch(S(m.get("title")));
            c.order = (int) LiteJson.dbl(m.get("real_chapter_order"), -1);
            c.locked = Boolean.TRUE.equals(m.get("is_chapter_lock"));
            if (c.id.length() > 0) out.add(c);
        }
        return out;
    }

    private static Map<String, Object> gorgonJson(String path, String params) throws ApiException {
        long ts = System.currentTimeMillis() / 1000L;
        FanqieSign.GorgonResult g = FanqieSign.xGorgon(path, params, getDeviceHeader(), ts);
        java.util.Map<String, String> h = new java.util.LinkedHashMap<String, String>();
        h.put("User-Agent", UA_APP);
        h.put("X-Khronos", g.khronos);
        h.put("X-Gorgon", g.gorgon);
        // JDRead 单核 + 慢网络下签名接口偶发超过 10s，放宽到 15s 减少首屏空页。
        Resp resp = httpGet(g.url, h, 15000);
        if (resp.code != 200) throw new ApiException("HTTP " + resp.code + " @ " + path);
        String json = new String(resp.body, java.nio.charset.Charset.forName("UTF-8"));
        if (json.trim().length() == 0) throw new ApiException("接口返回空: " + path);
        try { return LiteJson.asObject(LiteJson.parse(json)); }
        catch (Exception e) { throw new ApiException("JSON 解析失败: " + path, e); }
    }

    // ------------------------------------------------------------------
    // 书卡解析 / 字体 / 封面
    // ------------------------------------------------------------------
    static Book parseBook(Map<String, Object> m) {
        Book b = new Book();
        if (m == null) return b;
        b.id = S(m.get("book_id"));
        if (b.id.length() == 0) b.id = S(m.get("bookId"));
        b.title = decSearch(S(m.get("book_name")));
        if (b.title.length() == 0) b.title = decSearch(S(m.get("title")));
        b.author = decSearch(S(m.get("author_name")));
        if (b.author.length() == 0) b.author = decSearch(S(m.get("author")));
        b.cover = firstNonEmpty(S(m.get("thumb_url")),
                S(m.get("detail_page_thumb_url")), S(m.get("thumb_uri")),
                S(m.get("cover_url")), S(m.get("cover_uri")),
                S(m.get("expand_thumb_url")), S(m.get("cover")), S(m.get("poster")));
        b.cover = normalizeCover(b.cover);
        b.intro = unescape(decSearch(S(m.get("abstract"))));
        if (b.intro.length() == 0) b.intro = unescape(decSearch(S(m.get("book_abstract_v2"))));
        b.category = decSearch(S(m.get("category")));
        b.newChapter = decSearch(S(m.get("last_chapter_title")));
        b.wordNumber = S(m.get("word_number"));
        b.score = S(m.get("score"));
        b.readCount = firstNonEmpty(S(m.get("read_count")), S(m.get("read_count_all")));
        b.firstChapterItemId = S(m.get("first_chapter_item_id"));
        b.genre = S(m.get("genre"));
        // 上游既可能给数字也可能给字符串（实测搜索接口返回字符串 "0"），两种都要认。
        try {
            Object csv = m.get("creation_status");
            if (csv instanceof Number) b.creationStatus = ((Number) csv).intValue();
            else if (csv != null) b.creationStatus = Integer.parseInt(String.valueOf(csv).trim());
        } catch (Exception ignored) { b.creationStatus = -1; }
        try { b.title = b.title.replaceAll("</?em>", ""); } catch (Exception ignored) {}
        return b;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) if (v != null && v.length() > 0) return v;
        return "";
    }

    /**
     * 封面 URL 规范化：统一转成 byteimg 免签小图。
     * 签名 host（fqnovelpic / reading-sign）会返回 1200px 高清大图，
     * 既有 x-expires 过期失效问题，又常超过低配机封面下载上限而静默失败；
     * byteimg 免签 ~tplv-resize:225:0.image 约 15~30KB，永不过期。
     */
    private static String normalizeCover(String url) {
        if (url == null || url.length() == 0) return "";
        String u = url.trim();
        if (u.startsWith("//")) u = "https:" + u;
        Matcher m = Pattern.compile("(novel-(?:pic|static)/[^?~]+)").matcher(u);
        if (m.find()) {
            String path = m.group(1);
            // 去掉可能附带的 tplv 模板后缀，统一 225px 免签模板
            int t = path.indexOf('~');
            if (t > 0) path = path.substring(0, t);
            return "https://p6-novel.byteimg.com/img/" + path + "~tplv-resize:225:0.image";
        }
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        u = u.replaceFirst("^/+", "");
        if (u.contains("byteimg.com") || u.contains("fqnovelpic")) return "https://" + u;
        return u;
    }

    /** 把云端 CRDT 同步来的带签名封面也统一成 byteimg 免签小图。 */
    static String portableCover(String url) {
        return normalizeCover(url);
    }

    /** 搜索/榜单字体解码（SEARCH_MAP）。 */
    private static String decSearch(String s) {
        if (s == null || s.length() == 0) return s == null ? "" : s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 0xE000 && c <= 0xF8FF ? FanqieSearchMap.decode(c) : c);
        }
        return sb.toString();
    }

    /** 正文 HTML 清洗：<header> 标题 + <article> 正文，纯文本。 */
    private static String cleanTitle(String html) {
        Matcher m = Pattern.compile("(?is)<header>(.*?)</header>").matcher(html);
        if (!m.find()) return "";
        return unescape(stripTags(m.group(1))).trim();
    }

    private static String cleanContent(String html) {
        String body = html;
        Matcher art = Pattern.compile("(?is)<article>(.*?)</article>").matcher(html);
        if (art.find()) body = art.group(1);
        body = Pattern.compile("(?is)<img\\b[^>]*>").matcher(body).replaceAll("");
        body = Pattern.compile("(?i)<br\\s*/?>").matcher(body).replaceAll("\n");
        body = Pattern.compile("(?i)</p>").matcher(body).replaceAll("\n");
        body = Pattern.compile("(?s)<[^>]+>").matcher(body).replaceAll("");
        body = unescape(body);
        body = body.replaceAll("[ \\t\\u00a0\\u200b\\ufeff\\u3000]+", " ");
        String[] lines = body.split("\n");
        StringBuilder sb = new StringBuilder();
        for (String ln : lines) {
            ln = ln.trim();
            if (ln.length() > 0) { if (sb.length() > 0) sb.append('\n'); sb.append(ln); }
        }
        return sb.toString();
    }

    private static String stripTags(String s) { return Pattern.compile("<[^>]+>").matcher(s).replaceAll(""); }
    private static String unescape(String s) {
        if (s == null) return "";
        String r = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&#10;", "\n").replace("&#13;", "\r").replace("&#9;", "\t");
        // 通用十进制 HTML 实体，如 &#x4e2d; / &#20013;
        Matcher num = Pattern.compile("&#(x[0-9a-fA-F]+|[0-9]+);").matcher(r);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (num.find()) {
            sb.append(r, last, num.start());
            try {
                String g = num.group(1);
                int cp = g.charAt(0) == 'x' || g.charAt(0) == 'X'
                        ? Integer.parseInt(g.substring(1), 16)
                        : Integer.parseInt(g);
                if (cp > 0 && cp <= 0x10FFFF) sb.appendCodePoint(cp);
                else sb.append(num.group());
            } catch (Exception ignored) {
                sb.append(num.group());
            }
            last = num.end();
        }
        if (last == 0) return r;
        sb.append(r, last, r.length());
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------
    private static final class Resp {
        int code;
        byte[] body;
        Map<String, String> headers;
        Resp(int code, byte[] body, Map<String, String> headers) {
            this.code = code; this.body = body; this.headers = headers;
        }
    }

    private static Resp httpGet(String url, Map<String, String> headers, int timeout) throws ApiException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            setupTls(c);
            c.setRequestMethod("GET");
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setInstanceFollowRedirects(true);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet())
                c.setRequestProperty(e.getKey(), e.getValue());
            int code = c.getResponseCode();
            byte[] body = readAll(c.getInputStream());
            String enc = c.getHeaderField("content-encoding");
            if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) body = gunzip(body);
            Map<String, String> hs = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; ; i++) {
                String k = c.getHeaderFieldKey(i);
                String v = c.getHeaderField(i);
                if (k == null && v == null) break;
                if (k != null) hs.put(k.toLowerCase(Locale.US), v);
            }
            return new Resp(code, body, hs);
        } catch (Exception e) {
            throw new ApiException("请求失败: " + e.getMessage(), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Resp httpPost(String url, byte[] body, Map<String, String> headers, int timeout) throws ApiException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            setupTls(c);
            c.setRequestMethod("POST");
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setDoOutput(true);
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet())
                c.setRequestProperty(e.getKey(), e.getValue());
            c.getOutputStream().write(body);
            int code = c.getResponseCode();
            byte[] resp = readAll(c.getInputStream());
            String enc = c.getHeaderField("content-encoding");
            if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) resp = gunzip(resp);
            Map<String, String> hs = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; ; i++) {
                String k = c.getHeaderFieldKey(i);
                String v = c.getHeaderField(i);
                if (k == null && v == null) break;
                if (k != null) hs.put(k.toLowerCase(Locale.US), v);
            }
            return new Resp(code, resp, hs);
        } catch (Exception e) {
            throw new ApiException("POST 失败: " + e.getMessage(), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void setupTls(HttpURLConnection c) {
        if (c instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
            javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
            if (f != null) hs.setSSLSocketFactory(f);
            hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
            });
        }
    }

    private static String headerIgnoreCase(Map<String, String> headers, String key) {
        if (headers == null) return null;
        String v = headers.get(key.toLowerCase(Locale.US));
        return v;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    private static byte[] gunzip(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        java.util.zip.GZIPInputStream gis = new java.util.zip.GZIPInputStream(
                new java.io.ByteArrayInputStream(data));
        byte[] buf = new byte[4096];
        int n;
        while ((n = gis.read(buf)) > 0) out.write(buf, 0, n);
        gis.close();
        return out.toByteArray();
    }

    /** 安全字符串：兼容 String / Number / null（番茄 book_id 常是数字）。
     *  整数值一律输出不带小数点、不带科学记数法：code:0→"0"、bookId→定点整数，
     *  否则 "0".equals("0.0") 失败会让签名通道误判为错误而回落试读。 */
    private static String S(Object o) {
        if (o == null) return "";
        if (o instanceof String) return (String) o;
        if (o instanceof Double) {
            double d = ((Double) o).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 9.007199254740992E15) {
                return Long.toString((long) d);
            }
            try { return java.math.BigDecimal.valueOf(d).toPlainString(); }
            catch (Exception ignored) { return String.valueOf(o); }
        }
        if (o instanceof Number) return o.toString();
        return String.valueOf(o);
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new java.security.SecureRandom().nextBytes(b);
        return b;
    }
    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }
    private static byte[] md5(byte[] d) {
        try { return java.security.MessageDigest.getInstance("MD5").digest(d); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    private static String md5Hex(byte[] d) { return hex(md5(d)); }
    private static byte[] sha512(byte[] d) {
        try { return java.security.MessageDigest.getInstance("SHA-512").digest(d); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    private static byte[] concat(byte[]... arrs) {
        int n = 0;
        for (byte[] a : arrs) n += a.length;
        byte[] r = new byte[n];
        int p = 0;
        for (byte[] a : arrs) { System.arraycopy(a, 0, r, p, a.length); p += a.length; }
        return r;
    }
    private static byte[] aesCbcPkcs7Enc(byte[] data, byte[] key, byte[] iv) {
        try {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(javax.crypto.Cipher.ENCRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(key, "AES"),
                    new javax.crypto.spec.IvParameterSpec(iv));
            return c.doFinal(data);
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    private static byte[] gzip(byte[] data) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            java.util.zip.GZIPOutputStream gos = new java.util.zip.GZIPOutputStream(out);
            gos.write(data); gos.finish(); gos.close();
            return out.toByteArray();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private FanqieApi() { throw new AssertionError(); }
}
