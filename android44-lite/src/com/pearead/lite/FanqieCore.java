package com.pearead.lite;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * 番茄「新核心」官方数据流（api5-normal-sinfonlineb.fqnovel.com）。
 *
 * 与 FanqieApi 的旧 xGorgon 元数据通道互补：旧通道已对 bookmall/tab、
 * directory/all_items、audio/playinfo 等接口失效；本类采用与主程序 Rust
 * core 同源的排序查询 + x-ladon / x-argus(551) / x-khronos 签名，
 * 复用 FanqieApi 已注册的真实 device_id / iid。
 *
 * 仅用 JDK 标准类，Android 4.4 (API19) 兼容。
 */
final class FanqieCore {

    static final class ApiException extends Exception {
        ApiException(String m) { super(m); }
        ApiException(String m, Throwable c) { super(m, c); }
    }

    /** 官方频道流结果。 */
    static final class Feed {
        final List<FanqieApi.Book> books = new ArrayList<FanqieApi.Book>();
        String sessionId = "";
        String nextOffset = "";
        boolean hasMore = false;
        int tabIndex = 0;
    }

    /** 真人有声书播放源。 */
    static final class AudioStream {
        String url = "";
        String keyHex = "";
        boolean encrypted = false;
    }

    private static final String HOST = "https://api5-normal-sinfonlineb.fqnovel.com";
    private static final String UA = "com.dragon.read";

    /** 官方设备参数基线（对齐 core/src/endpoints/home.rs reading724_params）。 */
    private static TreeMap<String, String> baseParams() {
        TreeMap<String, String> p = new TreeMap<String, String>();
        String[][] kv = {
                {"ac", "wifi"}, {"channel", "xiaomi_1967_64"}, {"aid", "1967"},
                {"app_name", "novelapp"}, {"version_code", "72432"}, {"version_name", "7.2.4.32"},
                {"device_platform", "android"}, {"os", "android"}, {"ssmix", "a"},
                {"device_type", "25053RT47C"}, {"device_brand", "Redmi"}, {"language", "zh"},
                {"os_api", "36"}, {"os_version", "16"}, {"manifest_version_code", "72432"},
                {"resolution", "1280*2620"}, {"dpi", "520"}, {"update_version_code", "72432"},
                {"host_abi", "arm64-v8a"}, {"dragon_device_type", "phone"}, {"pv_player", "72432"},
                {"compliance_status", "0"}, {"need_personal_recommend", "1"},
                {"player_so_load", "1"}, {"is_android_pad_screen", "0"},
                {"rom_version", "miui_V816_OS3.0.9.0.WOLCNXM"},
                {"client_template", "0"}, {"last_tab_index", "0"}, {"client_req_type", "1"},
                {"tab_index", "0"}, {"offset", "0"}, {"cold_start_session", "1"},
                {"req_rank_algo", "101"}, {"network_type", "4"}, {"device_level", "3"},
        };
        for (String[] e : kv) p.put(e[0], e[1]);
        String dev = FanqieApi.getDeviceHeader();
        String did = FanqieSign.queryParam(dev, "device_id");
        String iid = FanqieSign.queryParam(dev, "iid");
        // 未注册到服务端时仍可拿到公共频道流，但 playinfo/正文会要求真实设备。
        p.put("device_id", did != null && did.length() > 0 ? did : "1234567890123456789");
        p.put("iid", iid != null && iid.length() > 0 ? iid : "1234567890");
        return p;
    }

    /** 新核心签名 GET，返回解析后的 JSON 对象。 */
    static Map<String, Object> getJson(String path, Map<String, String> extra, int timeout) throws ApiException {
        TreeMap<String, String> p = baseParams();
        if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) {
            if (e.getValue() != null) p.put(e.getKey(), e.getValue());
        }
        StringBuilder qb = new StringBuilder();
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (qb.length() > 0) qb.append('&');
            qb.append(e.getKey()).append('=').append(enc(e.getValue()));
        }
        String query = qb.toString();
        String url = HOST + "/" + path.replaceFirst("^/+", "") + "?" + query;
        long ts = System.currentTimeMillis() / 1000L;
        String argus = FanqieSign.argusSign(query, ts, 1967, FanqieSign.LC_ID,
                p.get("device_id"), p.get("iid"), null);
        String ladon = FanqieSign.ladonEncrypt(ts, FanqieSign.LC_ID, 1967, null);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("User-Agent", UA);
        h.put("Accept-Encoding", "gzip, deflate");
        h.put("x-khronos", String.valueOf(ts));
        h.put("x-ss-req-ticket", String.valueOf(ts * 1000L));
        h.put("x-ladon", ladon);
        h.put("x-argus", argus);

        byte[] body = httpGet(url, h, timeout);
        String json = new String(body, java.nio.charset.Charset.forName("UTF-8"));
        if (json.trim().length() == 0) throw new ApiException("接口空响应: " + path);
        try { return LiteJson.asObject(LiteJson.parse(json)); }
        catch (Exception e) { throw new ApiException("JSON 解析失败: " + path, e); }
    }

    /**
     * 官方频道流（bookmall/tab/v）。
     * tabType: 2=推荐/小说 9=漫画 5=听书 16=短剧 24=漫剧；
     * offset 用上一页返回的 nextOffset，sessionId 用同一会话的 session_id。
     */
    static Feed homeTab(int tabType, int offset, String sessionId, int tabIndex) throws ApiException {
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("tab_type", String.valueOf(tabType));
        extra.put("offset", String.valueOf(Math.max(0, offset)));
        extra.put("tab_index", String.valueOf(Math.max(0, tabIndex)));
        extra.put("last_tab_type", "0");
        extra.put("last_search_query_from_rec", "false");
        if (sessionId != null && sessionId.length() > 0) extra.put("session_id", sessionId);
        Map<String, Object> root = getJson("reading/bookapi/bookmall/tab/v", extra, 18000);
        Feed out = new Feed();
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        out.sessionId = S(data.get("session_id"));
        out.nextOffset = S(data.get("next_offset"));
        out.hasMore = Boolean.TRUE.equals(data.get("has_more"));
        out.tabIndex = (int) LiteJson.dbl(data.get("tab_index"), tabIndex);
        List<Object> items = LiteJson.asArray(data.get("tab_item"));
        if (items == null) return out;
        for (Object io : items) {
            Map<String, Object> tab = LiteJson.asObject(io);
            if (tab == null) continue;
            int tt = (int) LiteJson.dbl(tab.get("tab_type"), -1);
            if (tt != tabType) continue;
            if (out.sessionId.length() == 0) out.sessionId = S(tab.get("session_id"));
            if (out.nextOffset.length() == 0) out.nextOffset = S(tab.get("next_offset"));
            if (!out.hasMore) out.hasMore = Boolean.TRUE.equals(tab.get("has_more"));
            collectBooks(tab, out.books);
            break;
        }
        return out;
    }

    /** 漫画/有声书目录（directory/all_items/v）。 */
    static List<FanqieApi.Chapter> directory(String bookId) throws ApiException {
        List<FanqieApi.Chapter> out = new ArrayList<FanqieApi.Chapter>();
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("book_id", bookId);
        Map<String, Object> root = getJson("reading/bookapi/directory/all_items/v/", extra, 18000);
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        List<Object> rows = LiteJson.asArray(data.get("item_data_list"));
        if (rows == null) rows = LiteJson.asArray(data.get("item_list"));
        if (rows == null) return out;
        for (Object ro : rows) {
            Map<String, Object> m = LiteJson.asObject(ro);
            if (m == null) continue;
            FanqieApi.Chapter c = new FanqieApi.Chapter();
            c.id = S(m.get("item_id"));
            c.title = S(m.get("title"));
            c.order = (int) LiteJson.dbl(m.get("order"), out.size());
            if (c.id.length() == 0 || c.title.length() == 0) continue;
            out.add(c);
        }
        return out;
    }

    /**
     * 官方漫画书籍详情中的明文素材图片。
     * 番茄漫画详情 data.content 是 HTML 包裹的 JSON，含 materials[].data.web_uri
     * 明文 byteimg 直链（无需 secret_key），低配 4.4 可直接解码显示。
     */
    static List<String> comicMaterials(String bookId) throws ApiException {
        List<String> out = new ArrayList<String>();
        // 必须与 homeTab/directory 共用同一套 72432 设备参数基线；
        // 旧 65132 参数在真机已注册设备下会被上游判为非法签名而返回非 JSON。
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("book_id", bookId);
        Map<String, Object> root = getJson("reading/bookapi/detail/v", extra, 18000);
        if (root == null) return out;
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        String content = S(data.get("content"));
        int st = content.indexOf('{'), en = content.lastIndexOf('}');
        if (st < 0 || en <= st) return out;
        String payload = unescape(content.substring(st, en + 1));
        Map<String, Object> j;
        try { j = LiteJson.asObject(LiteJson.parse(payload)); }
        catch (Exception e) { return out; }
        Map<String, Object> materials = LiteJson.asObject(j.get("materials"));
        if (materials == null) return out;
        List<String> keys = new ArrayList<String>(materials.keySet());
        java.util.Collections.sort(keys);
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String key : keys) {
            Map<String, Object> m = LiteJson.asObject(materials.get(key));
            if (m == null || !"img".equals(S(m.get("type")))) continue;
            Map<String, Object> d = LiteJson.asObject(m.get("data"));
            if (d == null) continue;
            String uri = S(d.get("web_uri"));
            if (uri.length() == 0) uri = S(d.get("encrypt_web_uri"));
            if (uri.length() == 0) continue;
            String url = uri.startsWith("http://") || uri.startsWith("https://")
                    ? uri : "https://p3-novel.byteimg.com/origin/" + uri.replaceFirst("^/+", "");
            if (seen.add(url)) out.add(url);
        }
        return out;
    }

    /** 真人讲书主播（abook_id 即独立有声书专辑 ID）。 */
    static final class Narrator {
        String abookId = "";
        String title = "";
    }

    static final class ToneSet {
        final List<Narrator> narrators = new ArrayList<Narrator>();
        int genreType = 0;
    }

    /** 官方音色信息：audio_tones 为真人讲书，tts_tones 为智能朗读。 */
    static ToneSet audioTones(String bookId) throws ApiException {
        ToneSet out = new ToneSet();
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("book_id", bookId);
        Map<String, Object> root = getJson("reading/bookapi/audio/toneinfo/", extra, 12000);
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data == null) return out;
        try { out.genreType = Integer.parseInt(S(data.get("req_book_genre_type"))); }
        catch (Exception ignored) {}
        List<Object> rows = LiteJson.asArray(data.get("audio_tones"));
        if (rows != null) for (Object ro : rows) {
            Map<String, Object> m = LiteJson.asObject(ro);
            if (m == null) continue;
            String id = S(m.get("abook_id_str"));
            if (id.length() == 0) id = S(m.get("abook_id"));
            if (id.length() == 0) continue;
            Narrator n = new Narrator();
            n.abookId = id;
            n.title = S(m.get("title"));
            out.narrators.add(n);
        }
        return out;
    }

    /** 真人有声书播放源（playinfo + spade_a 派生 CENC AES-128 密钥）。 */
    static AudioStream audioPlayinfo(String bookId, String itemId, String toneId) throws ApiException {
        Map<String, String> extra = new LinkedHashMap<String, String>();
        extra.put("book_id", bookId);
        extra.put("item_ids", itemId);
        extra.put("tone_id", toneId != null && toneId.length() > 0 ? toneId : "1");
        extra.put("req_type", "0");
        extra.put("is_local_book", "false");
        Map<String, Object> root = getJson("reading/reader/audio/playinfo/", extra, 18000);
        List<Object> rows = LiteJson.asArray(root.get("data"));
        if (rows != null) {
            for (Object ro : rows) {
                Map<String, Object> row = LiteJson.asObject(ro);
                if (row == null) continue;
                AudioStream s = parseVideoModel(S(row.get("video_model")));
                if (s != null) return s;
            }
        }
        // 兼容直接给 video_model_datas 的变体
        Map<String, Object> data = LiteJson.asObject(root.get("data"));
        if (data != null) {
            List<Object> ds = LiteJson.asArray(data.get("video_model_datas"));
            if (ds != null) for (Object ro : ds) {
                Map<String, Object> row = LiteJson.asObject(ro);
                if (row == null) continue;
                AudioStream s = parseVideoModel(S(row.get("video_model")));
                if (s != null) return s;
            }
        }
        throw new ApiException("playinfo 无可用音频流: " + S(root.get("message")));
    }

    private static AudioStream parseVideoModel(String modelJson) {
        if (modelJson == null || modelJson.length() == 0) return null;
        Map<String, Object> model;
        try { model = LiteJson.asObject(LiteJson.parse(modelJson)); }
        catch (Exception e) { return null; }
        if (model == null) return null;
        List<Object> list = LiteJson.asArray(model.get("video_list"));
        if (list == null) return null;
        for (Object lo : list) {
            Map<String, Object> stream = LiteJson.asObject(lo);
            if (stream == null) continue;
            String url = S(stream.get("main_url"));
            if (url.length() == 0) url = S(stream.get("backup_url"));
            if (url.length() == 0) continue;
            AudioStream out = new AudioStream();
            out.url = url;
            Map<String, Object> enc = LiteJson.asObject(stream.get("encrypt_info"));
            if (enc != null && Boolean.TRUE.equals(enc.get("encrypt"))) {
                out.encrypted = true;
                String method = S(enc.get("encryption_method"));
                if (method.length() > 0 && !"cenc-aes-ctr".equals(method)) continue;
                out.keyHex = deriveSpadeContentKey(S(enc.get("spade_a")));
                if (out.keyHex.length() == 0) out.keyHex = S(enc.get("key_hex"));
                if (out.keyHex.length() != 32) continue;
            }
            return out;
        }
        return null;
    }

    /** 对齐 core/src/endpoints/video.rs derive_spade_content_key。 */
    static String deriveSpadeContentKey(String spadeA) {
        if (spadeA == null || spadeA.trim().length() == 0) return "";
        byte[] raw = FanqieSign.b64d(spadeA.trim());
        if (raw.length < 3) return "";
        long outLen = raw.length - ((raw[0] & 0xff) ^ (raw[1] & 0xff) ^ (raw[2] & 0xff)) + 0x2F;
        if (outLen < 33 || outLen + 1 > raw.length) return "";
        int n = (int) outLen;
        byte[] buf = new byte[n];
        System.arraycopy(raw, 1, buf, 0, n);
        byte[] src = buf.clone();
        int prevA = 0x55, prevB = 0xF6;
        for (int i = 0; i < n; i++) {
            int cur = src[i] & 0xff;
            int keep;
            if ((i & 1) == 1) {
                keep = cur;
            } else {
                keep = prevA;
                prevA = prevB;
                prevB = cur;
            }
            buf[i] = (byte) (((prevA ^ cur) - Integer.bitCount(i) - 0x15) & 0xff);
            prevA = keep;
        }
        return new String(buf, 1, 32, java.nio.charset.Charset.forName("US-ASCII")).toLowerCase(Locale.US);
    }

    /** 递归收集所有 cell_data / book_data / book_hot_content_data 中的书卡。 */
    private static void collectBooks(Object node, List<FanqieApi.Book> out) {
        if (node == null) return;
        if (node instanceof List) {
            List<?> arr = (List<?>) node;
            for (Object o : arr) collectBooks(o, out);
            return;
        }
        Map<String, Object> m = LiteJson.asObject(node);
        if (m == null) return;
        if (m.containsKey("book_id") || m.containsKey("bookId")) {
            FanqieApi.Book b = FanqieApi.parseBook(m);
            if (b.id.length() > 0 && b.title.length() > 0 && FanqieApi.isFormalBook(b)) out.add(b);
        }
        collectBooks(m.get("cell_data"), out);
        collectBooks(m.get("book_data"), out);
        collectBooks(m.get("book_hot_content_data"), out);
        collectBooks(m.get("data"), out);
    }

    private static byte[] httpGet(String url, Map<String, String> headers, int timeout) throws ApiException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            setupTls(c);
            c.setRequestMethod("GET");
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> e : headers.entrySet())
                c.setRequestProperty(e.getKey(), e.getValue());
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (in != null) {
                if ("gzip".equalsIgnoreCase(c.getHeaderField("content-encoding")))
                    in = new GZIPInputStream(in);
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                in.close();
            }
            if (code != 200) throw new ApiException("HTTP " + code + " @ " + url.substring(0, Math.min(90, url.length())));
            return out.toByteArray();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("请求失败: " + e.getMessage(), e);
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

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static String S(Object o) {
        if (o == null) return "";
        if (o instanceof String) return (String) o;
        if (o instanceof Double) {
            double d = ((Double) o).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 9.007199254740992E15) return Long.toString((long) d);
            return java.math.BigDecimal.valueOf(d).toPlainString();
        }
        return String.valueOf(o);
    }

    private static String unescape(String s) {
        if (s == null) return "";
        return s.replace("&#34;", "\"").replace("&quot;", "\"").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'");
    }

    private FanqieCore() { throw new AssertionError(); }
}
