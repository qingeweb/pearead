package com.pearead.lite;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

/**
 * 云盘 HTTPS 传输层（对齐主程序 CloudNet，API19 兼容）。
 * 使用系统证书信任链并显式启用 TLSv1.2，兼顾 4.4 兼容性与证书校验。
 */
final class CloudNet {
    interface ProgressListener {
        void onProgress(int received, int total);
    }

    static final class Response {
        int status;
        byte[] body;
        Map<String, List<String>> headers;

        String text() {
            try { return new String(body, "UTF-8"); }
            catch (Exception e) { return new String(body); }
        }
    }

    static Map<String, String> headers(String... pairs) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) h.put(pairs[i], pairs[i + 1]);
        return h;
    }

    private static SSLSocketFactory trustedFactory() throws Exception {
        TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, factory.getTrustManagers(), null);
        final SSLSocketFactory base = ctx.getSocketFactory();
        return new SSLSocketFactory() {
            @Override public String[] getDefaultCipherSuites() { return base.getDefaultCipherSuites(); }
            @Override public String[] getSupportedCipherSuites() { return base.getSupportedCipherSuites(); }
            private Socket tune(Socket s) {
                if (s instanceof SSLSocket) {
                    SSLSocket ssl = (SSLSocket) s;
                    ssl.setEnabledProtocols(new String[]{"TLSv1.2"});
                    if (android.os.Build.VERSION.SDK_INT >= 20) {
                        SSLParameters p = ssl.getSSLParameters();
                        p.setEndpointIdentificationAlgorithm("HTTPS");
                        ssl.setSSLParameters(p);
                    }
                }
                return s;
            }
            @Override public Socket createSocket() throws IOException { return tune(base.createSocket()); }
            @Override public Socket createSocket(Socket s, String h, int p, boolean a) throws IOException {
                return tune(base.createSocket(s, h, p, a));
            }
            @Override public Socket createSocket(String h, int p) throws IOException { return tune(base.createSocket(h, p)); }
            @Override public Socket createSocket(String h, int p, java.net.InetAddress l, int lp) throws IOException {
                return tune(base.createSocket(h, p, l, lp));
            }
            @Override public Socket createSocket(java.net.InetAddress h, int p) throws IOException {
                return tune(base.createSocket(h, p));
            }
            @Override public Socket createSocket(java.net.InetAddress h, int p, java.net.InetAddress l, int lp) throws IOException {
                return tune(base.createSocket(h, p, l, lp));
            }
        };
    }

    /** 不跟随重定向的单次 HTTPS 请求（用于读取登录跳转 Location 与 Set-Cookie）。 */
    static Response requestRaw(String method, String address, Map<String, String> headers, byte[] body, int max)
            throws Exception {
        return exchangeOnce(method, address, headers, body, max, null);
    }

    static Response request(String method, String address, Map<String, String> headers, byte[] body, int max)
            throws Exception {
        return request(method, address, headers, body, max, null);
    }

    static Response request(String method, String address, Map<String, String> headers, byte[] body,
                            int max, ProgressListener listener) throws Exception {
        URL u = new URL(address);
        for (int redirects = 0; redirects < 6; redirects++) {
            Response r = exchangeOnce(method, u.toString(), headers, body, max, listener);
            if (r.status >= 300 && r.status < 400 && header(r, "Location") != null) {
                if (!"GET".equals(method)) throw new IOException("API 重定向已拒绝");
                URL next = new URL(u, header(r, "Location"));
                if (!next.getHost().equalsIgnoreCase(u.getHost())) {
                    Map<String, String> safe = new LinkedHashMap<String, String>();
                    for (Map.Entry<String, String> h : headers.entrySet()) {
                        String k = h.getKey();
                        if ("Accept".equalsIgnoreCase(k) || "Accept-Encoding".equalsIgnoreCase(k)
                                || "Range".equalsIgnoreCase(k)
                                || "Referer".equalsIgnoreCase(k)
                                || ("Cookie".equalsIgnoreCase(k) && h.getValue() != null
                                    && isLanzouCookieHeader(h.getValue()))) {
                            safe.put(k, h.getValue());
                        }
                    }
                    headers = safe;
                }
                u = next;
                continue;
            }
            return r;
        }
        throw new IOException("重定向次数过多");
    }

    private static Response exchangeOnce(String method, String address, Map<String, String> headers,
                                         byte[] body, int max, ProgressListener listener) throws Exception {
        URL u = new URL(address);
        if (!"https".equalsIgnoreCase(u.getProtocol())) throw new IOException("非 HTTPS 地址已拒绝");
        HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
        c.setSSLSocketFactory(trustedFactory());
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestMethod(method);
        boolean hasAccept = false;
        boolean hasEncoding = false;
        for (Map.Entry<String, String> h : headers.entrySet()) {
            c.setRequestProperty(h.getKey(), h.getValue());
            if ("Accept".equalsIgnoreCase(h.getKey())) hasAccept = true;
            if ("Accept-Encoding".equalsIgnoreCase(h.getKey())) hasEncoding = true;
        }
        if (!hasAccept) c.setRequestProperty("Accept", "application/json, */*");
        // Android 4.4 的 HttpURLConnection 不自动解压 gzip；跨域跳转后必须显式要求原始字节，
        // 否则下载 APK 时会拿到 gzip 头（1f8b）而校验失败。
        if (!hasEncoding) c.setRequestProperty("Accept-Encoding", "identity");
        if (body != null) {
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            OutputStream out = c.getOutputStream();
            try {
                out.write(body);
            } finally {
                out.close();
            }
        }
        int status = c.getResponseCode();
        Response r = new Response();
        r.status = status;
        r.headers = c.getHeaderFields();
        InputStream raw = status < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int total = c.getContentLength();
        if (raw != null) {
            InputStream in = raw;
            try {
                // 即使声明了 Accept-Encoding: identity，蓝奏云备用下载域仍可能返回 gzip；
                // 按魔数识别并透明解压，避免把压缩字节当成 APK 或 HTML 处理。
                java.io.PushbackInputStream peek = new java.io.PushbackInputStream(in, 2);
                byte[] magic = new byte[2];
                int got = peek.read(magic);
                if (got > 0) peek.unread(magic, 0, got);
                if (got == 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b) {
                    in = new java.util.zip.GZIPInputStream(peek);
                } else {
                    in = peek;
                }
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (bytes.size() + n > max) throw new IOException("响应超过大小限制");
                    bytes.write(buf, 0, n);
                    if (listener != null && total > 100 * 1024) {
                        listener.onProgress(bytes.size(), total);
                    }
                }
            } finally {
                in.close();
            }
        }
        r.body = bytes.toByteArray();
        c.disconnect();
        return r;
    }

    /** 仅允许蓝奏云/阿里云盾风控 Cookie 随跨域下载跳转传递，避免泄漏登录凭据。 */
    private static boolean isLanzouCookieHeader(String value) {
        for (String pair : value.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) return false;
            String name = pair.substring(0, eq).trim();
            if (!"acw_tc".equals(name) && !"cdn_sec_tc".equals(name)
                    && !"down_ip".equals(name) && !"acw_sc__v2".equals(name)) {
                return false;
            }
        }
        return true;
    }

    static String header(Response r, String name) {
        if (r == null || r.headers == null) return null;
        for (Map.Entry<String, List<String>> entry : r.headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey()) && entry.getValue() != null
                    && !entry.getValue().isEmpty()) return entry.getValue().get(0);
        }
        return null;
    }

    /** 从 Set-Cookie 中提取指定 Cookie 值。 */
    static String cookieValue(Response r, String name) {
        if (r == null || r.headers == null) return null;
        for (Map.Entry<String, List<String>> entry : r.headers.entrySet()) {
            if (!"Set-Cookie".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null) continue;
            for (String line : entry.getValue()) {
                for (String pair : line.split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0 && name.equalsIgnoreCase(pair.substring(0, eq).trim()))
                        return pair.substring(eq + 1).trim();
                }
            }
        }
        return null;
    }

    /** 按原始签名头发送 PUT（OSS V4 要求 Content-Type 等头原样提交）。 */
    static Response exactPut(String address, Map<String, String> headers, byte[] body, int max)
            throws Exception {
        return exactRequest("PUT", address, headers, body, max);
    }

    static Response exactRequest(String method, String address, Map<String, String> headers,
                                 byte[] body, int max) throws Exception {
        if (!method.matches("[A-Z]+")) throw new IOException("HTTP 方法无效");
        if (body == null) body = new byte[0];
        URL url = new URL(address);
        if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IOException("非 HTTPS 地址已拒绝");
        int port = url.getPort() < 0 ? 443 : url.getPort();
        Socket transport = new Socket();
        transport.connect(new InetSocketAddress(url.getHost(), port), 15000);
        transport.setSoTimeout(25000);
        SSLSocket socket = (SSLSocket) trustedFactory().createSocket(transport, url.getHost(), port, true);
        try {
            socket.startHandshake();
            String path = url.getFile().isEmpty() ? "/" : url.getFile();
            if (path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0) throw new IOException("路径无效");
            StringBuilder head = new StringBuilder(method).append(' ').append(path)
                    .append(" HTTP/1.1\r\nHost: ").append(url.getHost());
            if (port != 443) head.append(':').append(port);
            head.append("\r\nContent-Length: ").append(body.length).append("\r\nConnection: close\r\n");
            for (Map.Entry<String, String> h : headers.entrySet()) {
                String k = h.getKey(), v = h.getValue();
                if (!k.matches("[A-Za-z0-9-]+") || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0)
                    throw new IOException("请求头无效");
                if ("Host".equalsIgnoreCase(k) || "Content-Length".equalsIgnoreCase(k)
                        || "Connection".equalsIgnoreCase(k)) continue;
                head.append(k).append(": ").append(v).append("\r\n");
            }
            OutputStream out = socket.getOutputStream();
            out.write(head.append("\r\n").toString().getBytes("ISO-8859-1"));
            out.write(body);
            out.flush();
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            String status = httpLine(in);
            String[] parts = status.split(" ", 3);
            if (parts.length < 2) throw new IOException("响应状态无效");
            Response response = new Response();
            response.status = Integer.parseInt(parts[1]);
            response.headers = new LinkedHashMap<String, List<String>>();
            int headerBytes = 0;
            for (String line; !(line = httpLine(in)).isEmpty(); ) {
                headerBytes += line.length();
                if (headerBytes > 32768) throw new IOException("响应头过大");
                int at = line.indexOf(':');
                if (at > 0) {
                    String key = line.substring(0, at);
                    List<String> list = response.headers.get(key);
                    if (list == null) {
                        list = new ArrayList<String>();
                        response.headers.put(key, list);
                    }
                    list.add(line.substring(at + 1).trim());
                }
            }
            boolean chunked = false;
            int length = -1;
            for (Map.Entry<String, List<String>> h : response.headers.entrySet()) {
                if ("Transfer-Encoding".equalsIgnoreCase(h.getKey()))
                    chunked = h.getValue().get(0).toLowerCase(Locale.US).contains("chunked");
                if ("Content-Length".equalsIgnoreCase(h.getKey()))
                    length = Integer.parseInt(h.getValue().get(0));
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            if (chunked) {
                while (true) {
                    String line = httpLine(in);
                    int size = Integer.parseInt(line.split(";", 2)[0].trim(), 16);
                    if (size == 0) break;
                    readExact(in, data, size, max);
                    if (!httpLine(in).isEmpty()) throw new IOException("分块结束标记无效");
                }
            } else if (length >= 0) {
                readExact(in, data, length, max);
            } else {
                for (int b; (b = in.read()) != -1; ) {
                    if (data.size() >= max) throw new IOException("响应超过大小限制");
                    data.write(b);
                }
            }
            response.body = data.toByteArray();
            return response;
        } finally {
            socket.close();
            transport.close();
        }
    }

    static String httpLine(InputStream in) throws Exception {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1; ) {
            if (c == '\n') {
                return new String(data.toByteArray(), "ISO-8859-1").replaceFirst("\\r$", "");
            }
            if (data.size() > 8192) throw new IOException("响应行过长");
            data.write(c);
        }
        throw new EOFException("响应不完整");
    }

    static void readExact(InputStream in, ByteArrayOutputStream out, int count, int max)
            throws Exception {
        if (count < 0 || out.size() + count > max) throw new IOException("响应超过大小限制");
        byte[] buf = new byte[Math.min(4096, Math.max(1, count))];
        while (count > 0) {
            int n = in.read(buf, 0, Math.min(count, buf.length));
            if (n < 0) throw new EOFException("响应体不完整");
            out.write(buf, 0, n);
            count -= n;
        }
    }

    static String safeError(Exception e) {
        String s = e.getMessage();
        if (s == null) s = e.getClass().getSimpleName();
        s = s.replaceAll("https?://[^\\s]+", "[endpoint]")
                .replaceAll("(?i)(token|cookie|authorization|code|key)\\s*[:=]\\s*[^ ,;]+", "$1=[redacted]")
                .replaceAll("[A-Za-z0-9_-]{24,}", "[redacted]")
                .replaceAll("[0-9]{10,}", "[redacted]");
        return s.length() > 160 ? s.substring(0, 160) : s;
    }
}
