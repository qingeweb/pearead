package com.pearead.lite;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** HTTP layer for Legado sources: headers, cookies, charset and templates. */
final class LegadoHttp {
    static final String UA =
            "Mozilla/5.0 (Linux; Android 4.4.2; JDRead) AppleWebKit/537.36 "
          + "(KHTML, like Gecko) Version/4.0 Mobile Safari/537.36";

    static final class Request {
        String url = "";
        String method = "GET";
        String body = "";
        String charset = "UTF-8";
        Map<String, String> headers = new LinkedHashMap<String, String>();
    }

    static final class Response {
        String url = "";
        int code = 0;
        String body = "";
        Map<String, String> headers = new LinkedHashMap<String, String>();
    }

    private final LegadoStore store;

    LegadoHttp(LegadoStore store) { this.store = store; }

    static Map<String, String> parseHeaderString(String raw) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (raw == null) return out;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("//")) continue;
            int i = t.indexOf(':');
            if (i <= 0) continue;
            String k = t.substring(0, i).trim();
            String v = t.substring(i + 1).trim();
            if (!k.isEmpty()) put(out, k, v);
        }
        return out;
    }

    private static void put(Map<String, String> map, String k, String v) {
        for (String old : new ArrayList<String>(map.keySet())) {
            if (old.equalsIgnoreCase(k)) { map.remove(old); break; }
        }
        map.put(k, v);
    }

    static String resolve(String base, String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.isEmpty()) return base == null ? "" : base;
        if (u.startsWith("data:") || u.startsWith("javascript:")) return u;
        try {
            if (base != null && base.length() > 0) return new URL(new URL(base), u).toString();
        } catch (Exception ignored) {}
        return u;
    }

    /** Legado URL templates: {{key}}, {{page}}, {{baseUrl}}, {{@get:name}}. */
    static String interpolate(String template, String key, int page, String baseUrl,
                              Map<String, String> vars, boolean encode) {
        if (template == null) return "";
        String out = template;
        out = out.replace("{{baseUrl}}", baseUrl == null ? "" : baseUrl);
        out = out.replace("{{page}}", String.valueOf(page));
        if (out.contains("{{key}}")) {
            out = out.replace("{{key}}", encode ? NetSource.enc(key == null ? "" : key, "UTF-8") : (key == null ? "" : key));
        }
        while (out.contains("{{@get:")) {
            int a = out.indexOf("{{@get:");
            int b = out.indexOf("}}", a);
            if (b < 0) break;
            String name = out.substring(a + 7, b).trim().replace("{", "").replace("}", "");
            String val = vars == null ? "" : (vars.get(name) == null ? "" : vars.get(name));
            out = out.substring(0, a) + (encode ? NetSource.enc(val, "UTF-8") : val) + out.substring(b + 2);
        }
        return out;
    }

    Response send(Request req, LegadoSource src) throws NetSource.NetException {
        HttpURLConnection c = null;
        try {
            URL url = new URL(req.url);
            c = (HttpURLConnection) url.openConnection();
            if (c instanceof javax.net.ssl.HttpsURLConnection) {
                javax.net.ssl.HttpsURLConnection hs = (javax.net.ssl.HttpsURLConnection) c;
                javax.net.ssl.SSLSocketFactory f = Tls.modernSslFactory();
                if (f != null) hs.setSSLSocketFactory(f);
                hs.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                    @Override public boolean verify(String h, javax.net.ssl.SSLSession s) { return true; }
                });
            }
            c.setRequestMethod(req.method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setUseCaches(false);

            Map<String, String> headers = new LinkedHashMap<String, String>();
            put(headers, "User-Agent", UA);
            put(headers, "Accept", "text/html,application/json,*/*");
            if (src != null) {
                for (Map.Entry<String, String> e : parseHeaderString(src.header).entrySet()) {
                    put(headers, e.getKey(), e.getValue());
                }
            }
            for (Map.Entry<String, String> e : req.headers.entrySet()) put(headers, e.getKey(), e.getValue());
            String cookie = src == null ? "" : store.cookie(src.key());
            if (!cookie.isEmpty()) put(headers, "Cookie", cookie);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey().equalsIgnoreCase("Cookie") && e.getValue().trim().isEmpty()) continue;
                c.setRequestProperty(e.getKey(), e.getValue());
            }

            if (!req.body.isEmpty()) {
                boolean hasType = false;
                for (String k : headers.keySet()) {
                    if (k.equalsIgnoreCase("Content-Type")) { hasType = true; break; }
                }
                if (!hasType) c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                c.setDoOutput(true);
                OutputStream os = c.getOutputStream();
                try { os.write(req.body.getBytes(req.charset)); } finally { os.close(); }
            }

            int code = c.getResponseCode();
            String setCookie = c.getHeaderField("Set-Cookie");
            if (setCookie != null && !setCookie.isEmpty() && src != null) {
                store.mergeCookies(src.key(), setCookie);
            }
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] bytes = readAll(in);
            String body = decode(bytes, req.charset);
            int bad = 0;
            for (int i = 0; i < Math.min(body.length(), 1024); i++) {
                if (body.charAt(i) == '\uFFFD') bad++;
            }
            if (bad > 4 && !"GBK".equalsIgnoreCase(req.charset)) body = decode(bytes, "GBK");

            Response r = new Response();
            r.url = c.getURL().toString();
            r.code = code;
            r.body = body;
            for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() == null) continue;
                r.headers.put(e.getKey().toLowerCase(Locale.US),
                        e.getValue().isEmpty() ? "" : e.getValue().get(0));
            }
            return r;
        } catch (NetSource.NetException e) {
            throw e;
        } catch (Exception e) {
            throw new NetSource.NetException("网络请求失败：" + e.getMessage(), e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally { in.close(); }
    }

    private static String decode(byte[] bytes, String charset) {
        try {
            String s = new String(bytes, charset);
            if (s.length() > 0 && s.charAt(0) == '\uFEFF') return s.substring(1);
            return s;
        } catch (Exception e) { return new String(bytes); }
    }
}
