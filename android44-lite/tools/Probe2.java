package com.pearead.lite;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/** 本地探测工具：验证新核心 api5-normal-sinfonlineb.fqnovel.com + x-ladon/x-argus。 */
public class Probe2 {
    static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    static TreeMap<String, String> baseParams() {
        TreeMap<String, String> p = new TreeMap<String, String>();
        String[][] ps = {
                {"iid", "1234567890"}, {"device_id", "1234567890123456789"}, {"ac", "wifi"},
                {"channel", "xiaomi_1967_64"}, {"aid", "1967"}, {"app_name", "novelapp"},
                {"version_code", "72432"}, {"version_name", "7.2.4.32"},
                {"device_platform", "android"}, {"os", "android"}, {"ssmix", "a"},
                {"device_type", "25053RT47C"}, {"device_brand", "Redmi"}, {"language", "zh"},
                {"os_api", "36"}, {"os_version", "16"}, {"manifest_version_code", "72432"},
                {"resolution", "1280*2620"}, {"dpi", "520"}, {"update_version_code", "72432"},
                {"host_abi", "arm64-v8a"}, {"dragon_device_type", "phone"}, {"pv_player", "72432"},
                {"compliance_status", "0"}, {"need_personal_recommend", "1"},
                {"player_so_load", "1"}, {"is_android_pad_screen", "0"},
                {"client_template", "0"}, {"last_tab_index", "0"}, {"client_req_type", "1"},
                {"tab_index", "0"}, {"offset", "0"}, {"cold_start_session", "1"},
                {"req_rank_algo", "101"}, {"network_type", "4"}, {"device_level", "3"},
        };
        for (String[] kv : ps) p.put(kv[0], kv[1]);
        return p;
    }

    static String get(String path, String extra) throws Exception {
        TreeMap<String, String> p = baseParams();
        for (String seg : extra.split("&")) {
            if (seg.length() == 0) continue;
            int q = seg.indexOf('=');
            p.put(q < 0 ? seg : seg.substring(0, q), q < 0 ? "" : seg.substring(q + 1));
        }
        StringBuilder q = new StringBuilder();
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (q.length() > 0) q.append('&');
            q.append(e.getKey()).append('=').append(enc(e.getValue()));
        }
        String query = q.toString();
        String url = "https://api5-normal-sinfonlineb.fqnovel.com/" + path.replaceFirst("^/+", "") + "?" + query;
        long ts = System.currentTimeMillis() / 1000L;
        String argus = FanqieSign.argusSign(query, ts, 1967, FanqieSign.LC_ID,
                p.get("device_id"), p.get("iid"), null);
        String ladon = FanqieSign.ladonEncrypt(ts, FanqieSign.LC_ID, 1967, null);
        Map<String, String> h = new java.util.LinkedHashMap<String, String>();
        h.put("User-Agent", "com.dragon.read");
        h.put("x-khronos", String.valueOf(ts));
        h.put("x-ss-req-ticket", String.valueOf(ts * 1000L));
        h.put("x-ladon", ladon);
        h.put("x-argus", argus);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("GET");
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            if ("gzip".equalsIgnoreCase(c.getHeaderField("content-encoding"))) in = new GZIPInputStream(in);
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
        c.disconnect();
        String s = new String(out.toByteArray(), "UTF-8");
        return code + " " + (s.length() > 1200 ? s.substring(0, 1200) + "...(" + s.length() + ")" : s);
    }

    public static void main(String[] args) throws Exception {
        String[] specs = args.length > 0 ? args : new String[]{
                "/reading/bookapi/bookmall/tab/v|tab_type=9&tab_index=8&last_tab_index=0",
                "/reading/bookapi/bookmall/tab/v|tab_type=5&tab_index=4&last_tab_index=0",
                "/reading/bookapi/bookmall/tab/v|tab_type=2&tab_index=0&last_tab_index=0",
        };
        for (String spec : specs) {
            int p = spec.indexOf('|');
            String path = spec.substring(0, p);
            String extra = spec.substring(p + 1);
            long t0 = System.currentTimeMillis();
            try {
                System.out.println("=== " + path + "?" + extra + " [" + (System.currentTimeMillis() - t0) + "ms]");
                System.out.println(get(path, extra));
            } catch (Exception e) {
                System.out.println("ERR " + e);
            }
        }
    }
}
