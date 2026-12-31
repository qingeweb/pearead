package com.pearead.lite;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import javax.net.ssl.HttpsURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * lite 版软件内检查更新：与主程序保持一致的「国内镜像优先」通道。
 *
 * 1) 蓝奏云分享目录只查最新 lite 包（复用 LanzouUpdate，ZIP 后缀还原 APK 安装）；
 * 2) 顺带查询上游 ui70/novel-core 最新 release 作为核心协议基线参考。
 *    lite 面向 Android 4.4，纯 Java 实现番茄签名/正文通道（FanqieApi + FanqieCore），
 *    不加载主程序的 fqapi_core .so，因此无需也不可替换核心库文件。
 */
final class LiteUpstreamUpdater {
    private static final String TAG = "LiteUpstreamUpdater";
    private static final String CORE_API = "https://api.github.com/repos/ui70/novel-core/releases?per_page=10";
    private static final String[] MIRRORS = {"https://gh-proxy.com/", "https://ghproxy.cn/", ""};
    private static final int TIMEOUT = 6000;
    private static final int MAX_BYTES = 512 * 1024;

    static final class Status {
        String currentVersion = "";
        String upstreamCoreTag = "";
        String mirror = "";
        LanzouUpdate.Result liteResult;
        boolean liteUpdateAvailable;
    }

    static Status check(Context ctx) {
        Status s = new Status();
        s.currentVersion = currentVersion(ctx);
        try {
            s.liteResult = LanzouUpdate.latestLite();
            if (s.liteResult != null && s.liteResult.version != null) {
                s.liteUpdateAvailable = compareVersion(s.liteResult.version, s.currentVersion) > 0;
            }
        } catch (Exception e) {
            Log.w(TAG, "lite 更新检查失败: " + CloudNet.safeError(e));
        }
        for (int i = 0; i < MIRRORS.length; i++) {
            String prefix = MIRRORS[i];
            try {
                String body = get(prefix + CORE_API);
                // 与主程序一致：上游 release 列表混有 vps-v* 等其他流，只取 core-v*。
                org.json.JSONArray arr = new org.json.JSONArray(body);
                for (int j = 0; j < arr.length(); j++) {
                    String tag = arr.getJSONObject(j).optString("tag_name", "");
                    if (tag.startsWith("core-v")) {
                        s.upstreamCoreTag = tag;
                        s.mirror = prefix.length() > 0
                                ? prefix.replace("https://", "").replace("/", "")
                                : "直连 GitHub";
                        break;
                    }
                }
                if (s.upstreamCoreTag.length() > 0) break;
            } catch (Exception e) {
                Log.w(TAG, "上游核心查询失败(" + (i + 1) + "): " + CloudNet.safeError(e));
            }
        }
        return s;
    }

    static String currentVersion(Context ctx) {
        try {
            PackageInfo p = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return p.versionName == null ? "" : p.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    static int compareVersion(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int va = pa.length > i ? intOf(pa[i]) : 0;
            int vb = pb.length > i ? intOf(pb[i]) : 0;
            if (va != vb) return va > vb ? 1 : -1;
        }
        return 0;
    }

    private static int intOf(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    /** API19 兼容的短超时 HTTPS GET；复用 CloudNet 的 TLSv1.2 信任工厂。 */
    private static String get(String address) throws Exception {
        URL u = new URL(address);
        for (int redirect = 0; redirect < 3; redirect++) {
            HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
            c.setSSLSocketFactory(CloudNet.trustedFactory());
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setRequestMethod("GET");
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Accept", "application/vnd.github+json, application/json");
            h.put("Accept-Encoding", "identity");
            h.put("User-Agent", "pearead-lite");
            for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            int status = c.getResponseCode();
            if (status >= 300 && status < 400 && c.getHeaderField("Location") != null) {
                u = new URL(u, c.getHeaderField("Location"));
                c.disconnect();
                continue;
            }
            if (status != 200) throw new java.io.IOException("HTTP " + status);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > MAX_BYTES) break;
                out.write(buf, 0, n);
            }
            in.close();
            c.disconnect();
            return new String(out.toByteArray(), "UTF-8");
        }
        throw new java.io.IOException("重定向过多");
    }

    private LiteUpstreamUpdater() { throw new AssertionError(); }
}
