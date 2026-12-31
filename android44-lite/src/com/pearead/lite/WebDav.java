package com.pearead.lite;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 极简 WebDAV 客户端。
 *
 * 不用 HttpURLConnection：Android 4.4 的 HttpURLConnection 底层是 OkHttp，
 * setRequestMethod("PROPFIND"/"MKCOL") 会抛 ProtocolException（方法白名单），
 * 反射改 java.net.HttpURLConnection.method 也改不到 OkHttp 实现类自己的字段，
 * 结果实际发出去的是 GET，坚果云回 501。
 * 这里直接用 Socket / SSLSocket 手写 HTTP/1.1，方法完全可控，零额外依赖。
 *
 * 与主程序 WebDavSyncTransport 同协议：Basic 认证、MKCOL、PROPFIND(Depth 1)、GET、PUT。
 */
final class WebDav {
    static final class DavException extends Exception {
        DavException(String m) { super(m); }
        DavException(String m, Throwable c) { super(m, c); }
    }

    private static final int CONNECT_TIMEOUT = 15000;
    // PUT 大 slot（~176KB）到坚果云时服务端处理+上行可能超过 12 秒，
    // 之前的 12 秒导致 Read timed out；读回 30 秒（v0.24 验证可成功写入）。
    private static final int READ_TIMEOUT = 30000;

    private final String endpoint; // 以 / 结尾的目录 URL
    private final String auth;
    private final String host;
    private final int port;
    private final boolean https;
    // 连接复用：一次同步的多次 GET/PUT 复用同一 TCP/TLS 连接，避免每次重新握手（同步慢的主因）。
    private Socket keepAlive;
    // 本次请求是否复用了旧连接；复用失败时重建重试一次（服务端会单方面关闭闲置的 keep-alive，
    // 客户端仍拿死 socket 发请求就会 Read timed out —— 并行读取后主连接闲置几十秒的典型故障）。
    private boolean lastUsedKeepAlive;
    private Map<String, String> responseHeaders = new LinkedHashMap<String, String>();
    /** 最近一次 PROPFIND 的修改时间，供 updatedAt() 复用，避免多一次目录往返。 */
    private Map<String, Long> lastModifiedMap = new LinkedHashMap<String, Long>();

    void close() {
        if (keepAlive != null) {
            try { keepAlive.close(); } catch (Exception ignored) {}
            keepAlive = null;
        }
    }

    WebDav(String endpoint, String user, String password, boolean allowInsecureTls) throws DavException {
        if (endpoint == null || endpoint.length() == 0) throw new DavException("请填写 WebDAV 地址");
        String ep = endpoint.endsWith("/") ? endpoint : endpoint + "/";
        if (!ep.startsWith("http://") && !ep.startsWith("https://")) {
            throw new DavException("WebDAV 地址需以 http(s):// 开头");
        }
        this.endpoint = ep;
        this.auth = "Basic " + base64(Crdt.utf8((user == null ? "" : user) + ":"
                + (password == null ? "" : password)));
        URL u;
        try { u = new URL(ep); } catch (Exception e) { throw new DavException("WebDAV 地址无效"); }
        this.host = u.getHost();
        this.https = "https".equalsIgnoreCase(u.getProtocol());
        this.port = u.getPort() > 0 ? u.getPort() : (https ? 443 : 80);
    }

    String root() {
        return endpoint;
    }

    /** 轻量 HTTP 响应：状态码 + 原始正文 + UTF-8 文本。 */
    private static final class Resp {
        final int status;
        final byte[] raw;
        final String body;
        Resp(int status, byte[] raw) {
            this.status = status;
            this.raw = raw;
            this.body = decodeUtf8(raw);
        }

        private static String decodeUtf8(byte[] bytes) {
            try { return new String(bytes, "UTF-8"); }
            catch (java.io.UnsupportedEncodingException e) { return new String(bytes); }
        }
    }

    /** 发一条 HTTP 请求；若复用的旧连接已失效（Read timed out 等），重建连接重试一次。 */
    private Resp request(String method, String urlStr, Map<String, String> extraHeaders, byte[] body)
            throws DavException {
        DavException first = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return requestOnce(method, urlStr, extraHeaders, body);
            } catch (DavException e) {
                // 连接类失败（超时/断管/连接重置）一律重建连接重试一次；PUT 幂等，安全。
                android.util.Log.w("WebDav", "请求 " + method + " 第" + (attempt + 1)
                        + "次失败(reuse=" + lastUsedKeepAlive + "): " + e.getMessage());
                if (attempt == 0 && isConnectionFailure(e)) {
                    close(); // 丢弃旧连接，下次强制新建
                    first = e;
                    continue;
                }
                throw e;
            }
        }
        throw first != null ? first : new DavException("请求失败");
    }

    /** 判断是否为连接类失败（值得重建重试），HTTP 业务错误不重试。 */
    private static boolean isConnectionFailure(DavException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        return m.contains("连接失败") || m.contains("timed out")
                || m.contains("broken pipe") || m.contains("reset")
                || e.getCause() instanceof java.io.IOException;
    }

    /** 直接发一条 HTTP/1.1 请求，方法字符串原样送出；连接在本实例内复用。 */
    private Resp requestOnce(String method, String urlStr, Map<String, String> extraHeaders, byte[] body)
            throws DavException {
        Socket sock = null;
        boolean reusable = false;
        try {
            URL u = new URL(urlStr);
            String path = u.getPath();
            if (path == null || path.length() == 0) path = "/";
            // 路径里的中文等非常规字符需做 UTF-8 percent 编码，否则坚果云返回 400。
            path = encodePath(path);

            // 复用上一次连接；不可用则新建。
            lastUsedKeepAlive = (keepAlive != null && !keepAlive.isClosed());
            if (lastUsedKeepAlive) {
                sock = keepAlive;
            } else {
                sock = openSocket();
                keepAlive = sock;
            }

            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            req.append("Host: ").append(host);
            if (port != (https ? 443 : 80)) req.append(':').append(port);
            req.append("\r\n");
            req.append("Authorization: ").append(auth).append("\r\n");
            req.append("Accept-Encoding: identity\r\n");
            req.append("Connection: keep-alive\r\n");
            if (extraHeaders != null) {
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            if (body != null) req.append("Content-Length: ").append(body.length).append("\r\n");
            req.append("\r\n");

            OutputStream os = sock.getOutputStream();
            os.write(req.toString().getBytes("ISO-8859-1"));
            if (body != null) os.write(body);
            os.flush();

            InputStream in = sock.getInputStream();
            String statusLine = readLine(in);
            if (statusLine == null) throw new IOException("服务器无响应");
            int sp = statusLine.indexOf(' ');
            if (sp < 0) throw new IOException("响应状态行无效：" + statusLine);
            int status;
            try {
                status = Integer.parseInt(statusLine.substring(sp + 1, sp + 4).trim());
            } catch (Exception e) {
                throw new IOException("响应状态码无效：" + statusLine);
            }
            Map<String, String> headers = new LinkedHashMap<String, String>();
            while (true) {
                String line = readLine(in);
                if (line == null || line.length() == 0) break;
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US),
                            line.substring(colon + 1).trim());
                }
            }
            responseHeaders = headers;
            byte[] data;
            String te = headers.get("transfer-encoding");
            String cl = headers.get("content-length");
            String conn = headers.get("connection");
            boolean closeHint = conn != null && conn.toLowerCase(Locale.US).contains("close");
            // 204/304 语义上无响应体：坚果云 PUT 成功回 204 且不发 Content-Length，
            // 若走 readToEnd 会在 keep-alive 连接上死等 EOF 直到超时（写回失败的真正根因）。
            boolean noBodyExpected = status == 204 || status == 304 || "HEAD".equals(method)
                    || (cl == null && (te == null || !te.toLowerCase(Locale.US).contains("chunked"))
                        && ("PUT".equals(method) || "MKCOL".equals(method)
                            || "DELETE".equals(method)) && status >= 200 && status < 300);
            if (noBodyExpected) {
                data = new byte[0];
                reusable = !closeHint;
            } else if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
                data = readChunked(in);
                reusable = !closeHint;
            } else if (cl != null) {
                int len;
                try { len = Integer.parseInt(cl.trim()); } catch (Exception e) { len = 0; }
                data = len > 0 ? readFully(in, len) : new byte[0];
                reusable = !closeHint;
            } else {
                // 无长度信息：只能读到 EOF，连接不能复用
                data = readToEnd(in);
                reusable = false;
            }
            return new Resp(status, data);
        } catch (Exception e) {
            close(); // 出错后连接不可信，丢弃重建
            throw new DavException("连接失败：" + e.getMessage(), e);
        } finally {
            if (!reusable) close();
        }
    }

    /** 建立一条新连接（TLS 或明文）。 */
    private Socket openSocket() throws Exception {
        Socket s;
        if (https) {
            SSLSocketFactory factory = Tls.modernSslFactory();
            if (factory == null) factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            s = factory.createSocket();
            s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT);
            SSLSocket ssl = (SSLSocket) s;
            try {
                Method sh = ssl.getClass().getMethod("setHostname", String.class);
                sh.invoke(ssl, host);
            } catch (Exception ignored) {
                // 老 ROM 无 SNI setter；信任所有证书，Host 头已带正确域名。
            }
            ssl.setSoTimeout(READ_TIMEOUT);
            ssl.startHandshake();
        } else {
            s = new Socket();
            s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT);
            s.setSoTimeout(READ_TIMEOUT);
        }
        return s;
    }

    void prepare() throws DavException {
        Resp r = request("MKCOL", endpoint, null, null);
        if (r.status != 200 && r.status != 201 && r.status != 204 && r.status != 405) {
            throw new DavException("WebDAV 目录不可用（HTTP " + r.status + "）");
        }
    }

    /** PROPFIND Depth 1，返回符合 slot 命名的文件名。 */
    List<String> list() throws DavException {
        List<String> names = new ArrayList<String>();
        for (String name : listWithEtags().keySet()) {
            if (Crdt.isSlot(name)) names.add(name);
        }
        return names;
    }

    /**
     * PROPFIND Depth 1，一次请求同时取回文件名与 ETag（坚果云支持 d:getetag）。
     * ETag 未变的 slot 可跳过 GET 与 JSON 解码，实现真正的增量同步。
     */
    Map<String, String> listWithEtags() throws DavException {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Depth", "1");
        h.put("Content-Type", "application/xml; charset=utf-8");
        byte[] body = Crdt.utf8(
                "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\">"
                        + "<d:prop><d:resourcetype/><d:getetag/><d:getlastmodified/></d:prop></d:propfind>");
        Resp r = request("PROPFIND", endpoint, h, body);
        if (r.status != 207) {
            throw new DavException("WebDAV 列表失败（HTTP " + r.status + "）"
                    + (r.body == null || r.body.length() == 0 ? "" : " " + r.body.trim()));
        }
        String xml = r.body;
        Map<String, String> out = new LinkedHashMap<String, String>();
        Map<String, Long> modified = new LinkedHashMap<String, Long>();
        int pos = 0;
        while (true) {
            int a = indexOfIgnoreCase(xml, "<d:response", pos);
            if (a < 0) a = indexOfIgnoreCase(xml, "<response", pos);
            if (a < 0) break;
            int b = indexOfIgnoreCase(xml, "</d:response", a);
            if (b < 0) b = indexOfIgnoreCase(xml, "</response", a);
            if (b < 0) break;
            String block = xml.substring(a, b);
            String href = tagText(block, "href");
            String etag = tagText(block, "getetag");
            String lastMod = tagText(block, "getlastmodified");
            if (href != null) {
                String name = lastSegment(unescape(href.trim()));
                if (name.length() > 0) {
                    out.put(name, etag == null ? "" : etag.trim());
                    Long t = lastMod == null ? null : parseHttpDate(lastMod.trim());
                    if (t != null) modified.put(name, t);
                }
            }
            pos = b + 13;
        }
        lastModifiedMap = modified;
        return out;
    }

    /** 从一个 XML 片段里取 <d:tag>...</d:tag> 或 <tag>...</tag> 的内容。 */
    private static String tagText(String xml, String tag) {
        int a = indexOfIgnoreCase(xml, "<d:" + tag, 0);
        int b = a < 0 ? indexOfIgnoreCase(xml, "<" + tag, 0) : a;
        if (b < 0) return null;
        int gt = xml.indexOf('>', b);
        if (gt < 0) return null;
        int close = indexOfIgnoreCase(xml, "</d:" + tag, gt);
        int close2 = indexOfIgnoreCase(xml, "</" + tag, gt);
        int end = close;
        if (close2 >= 0 && (close < 0 || close2 < close)) end = close2;
        if (end < 0) return null;
        return xml.substring(gt + 1, end);
    }

    /** 只取 ETag（HEAD，无正文）：写回后刷新本地 ETag 缓存，下次同步免于重下自己刚写的槽。 */
    String etag(String name) throws DavException {
        Map<String, String> h = new LinkedHashMap<String, String>();
        Resp r = request("HEAD", endpoint + name, h, null);
        for (Map.Entry<String, String> e : responseHeaders.entrySet()) {
            if ("etag".equals(e.getKey())) return e.getValue();
        }
        return null;
    }

    String read(String name) throws DavException {
        if (!Crdt.isSlot(name) && !LiteShelf.EXPORT_NAME.equals(name)) {
            throw new DavException("文件名非法");
        }
        return readRaw(name);
    }

    String readRaw(String name) throws DavException {
        byte[] raw = readBytes(name);
        return raw == null ? null : Resp.decodeUtf8(raw);
    }

    byte[] readBytes(String name) throws DavException {
        if (!Crdt.isSlot(name) && !LiteShelf.EXPORT_NAME.equals(name)) {
            throw new DavException("文件名非法");
        }
        Resp r = request("GET", endpoint + name, null, null);
        if (r.status == 404) return null;
        if (r.status != 200) throw new DavException("读取失败（HTTP " + r.status + "）");
        return r.raw;
    }

    void write(String name, String text) throws DavException {
        writeBytes(name, Crdt.utf8(text));
    }

    void writeBytes(String name, byte[] bytes) throws DavException {
        if (!Crdt.isSlot(name)) throw new DavException("文件名非法");
        if (bytes.length > CloudDrive.MAX) throw new DavException("快照超过大小限制");
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json; charset=utf-8");
        Resp r = request("PUT", endpoint + name, h, bytes);
        if (r.status != 200 && r.status != 201 && r.status != 204) {
            throw new DavException("写入失败（HTTP " + r.status + "）");
        }
    }

    /** 写入人类可读的设备/备份时间索引文件（不参与 CRDT，仅便于在网盘里查看）。 */
    void writeText(String name, String text) throws DavException {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "text/plain; charset=utf-8");
        Resp r = request("PUT", endpoint + name, h, Crdt.utf8(text));
        if (r.status != 200 && r.status != 201 && r.status != 204) {
            throw new DavException("写入索引失败（HTTP " + r.status + "）");
        }
    }

    // ---------- HTTP 底层流读取 ----------

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), "ISO-8859-1");
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off == len ? out : java.util.Arrays.copyOf(out, off);
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
        while (true) {
            String sizeLine = readLine(in);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try { size = Integer.parseInt(sizeLine.trim(), 16); } catch (Exception e) { break; }
            if (size == 0) {
                while (true) {
                    String t = readLine(in);
                    if (t == null || t.length() == 0) break;
                }
                break;
            }
            byte[] chunk = readFully(in, size);
            out.write(chunk);
            readLine(in); // 块尾 CRLF
        }
        return out.toByteArray();
    }

    private static byte[] readToEnd(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) b.write(buf, 0, n);
        return b.toByteArray();
    }

    // ---------- 工具 ----------

    /** 对 URL 路径做 UTF-8 percent 编码，保留 '/' 与已编码序列。 */
    private static String encodePath(String path) {
        if (path == null) return "/";
        byte[] bytes = Crdt.utf8(path);
        StringBuilder b = new StringBuilder(bytes.length + 8);
        final char[] HEX = "0123456789ABCDEF".toCharArray();
        for (byte bb : bytes) {
            int c = bb & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '/' || c == '-' || c == '_'
                    || c == '.' || c == '~' || c == ':' || c == '@') {
                b.append((char) c);
            } else {
                b.append('%').append(HEX[c >>> 4]).append(HEX[c & 0xf]);
            }
        }
        return b.toString();
    }

    private static String lastSegment(String path) {
        if (path == null) return "";
        String p = path;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    private static String unescape(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try {
                    b.append((char) Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException ignored) {
                }
            }
            b.append(c);
        }
        return b.toString();
    }

    private static int indexOfIgnoreCase(String hay, String needle, int from) {
        int n = needle.length();
        int limit = hay.length() - n;
        for (int i = Math.max(0, from); i <= limit; i++) {
            int j = 0;
            for (; j < n; j++) {
                if (Character.toLowerCase(hay.charAt(i + j))
                        != Character.toLowerCase(needle.charAt(j))) break;
            }
            if (j == n) return i;
        }
        return -1;
    }

    /** 删除指定历史槽位。 */
    void delete(String name) throws DavException {
        if (!Crdt.isSlot(name)) throw new IllegalArgumentException("快照文件名无效");
        Resp r = request("DELETE", endpoint + name, null, null);
        if (r.status != 200 && r.status != 204 && r.status != 404) {
            throw new DavException("WebDAV 删除失败（HTTP " + r.status + "）");
        }
    }

    /** 读取目录内各槽位的最后修改时间（毫秒 UTC），不支持时返回空表。 */
    Map<String, Long> updatedAt() throws DavException {
        if (!lastModifiedMap.isEmpty()) return lastModifiedMap;
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Depth", "1");
        h.put("Content-Type", "application/xml; charset=utf-8");
        byte[] body = Crdt.utf8("<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\">"
                + "<d:prop><d:getlastmodified/></d:prop></d:propfind>");
        Resp r = request("PROPFIND", endpoint, h, body);
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        if (r.status != 207 || r.body == null) return out;
        String xml = r.body;
        int pos = 0;
        while (true) {
            int a = indexOfIgnoreCase(xml, "<d:response", pos);
            if (a < 0) a = indexOfIgnoreCase(xml, "<response", pos);
            if (a < 0) break;
            int b = indexOfIgnoreCase(xml, "</d:response", a);
            if (b < 0) b = indexOfIgnoreCase(xml, "</response", a);
            if (b < 0) break;
            String block = xml.substring(a, b);
            String href = tagText(block, "href");
            String modified = tagText(block, "getlastmodified");
            if (href != null && modified != null) {
                String name = lastSegment(unescape(href.trim()));
                Long time = parseHttpDate(modified.trim());
                if (Crdt.isSlot(name) && time != null) out.put(name, time);
            }
            pos = b + 13;
        }
        lastModifiedMap = out;
        return out;
    }

    private static Long parseHttpDate(String text) {
        if (text != null && text.matches("[0-9]{10,16}")) {
            try { return Long.parseLong(text); } catch (Exception ignored) {}
        }
        String[] formats = {
                "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
                "EEEE, dd-MMM-yy HH:mm:ss 'GMT'",
                "EEE MMM d HH:mm:ss yyyy"
        };
        java.util.TimeZone gmt = java.util.TimeZone.getTimeZone("GMT");
        for (int i = 0; i < formats.length; i++) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(formats[i], java.util.Locale.US);
                f.setTimeZone(gmt);
                f.setLenient(false);
                return f.parse(text).getTime();
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static String base64(byte[] data) {
        final char[] T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < data.length) {
            int b1 = data[i++] & 0xff;
            int b2 = i < data.length ? data[i++] & 0xff : -1;
            int b3 = i < data.length ? data[i++] & 0xff : -1;
            b.append(T[b1 >>> 2]);
            if (b2 < 0) {
                b.append(T[(b1 & 0x3) << 4]).append("==");
            } else if (b3 < 0) {
                b.append(T[((b1 & 0x3) << 4) | (b2 >>> 4)]);
                b.append(T[(b2 & 0xf) << 2]).append('=');
            } else {
                b.append(T[((b1 & 0x3) << 4) | (b2 >>> 4)]);
                b.append(T[((b2 & 0xf) << 2) | (b3 >>> 6)]);
                b.append(T[b3 & 0x3f]);
            }
        }
        return b.toString();
    }
}
