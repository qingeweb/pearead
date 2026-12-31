package com.pearead.lite;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * lite版蓝奏云检查更新与内置下载：只匹配文件名含 lite 的最新 APK。
 * 复用 CloudNet 的 API19 + TLSv1.2 传输层；分享页 t/k 动态变量名每次随机轮换，
 * 必须从 `'t':var` / `'k':var` 反查，不能写死。
 */
final class LanzouUpdate {
    static final String FOLDER_URL = "https://xiuku.lanzoue.com/b03cbndq3i";
    static final String PASSWORD = "6666";
    private static final String BASE = "https://xiuku.lanzoue.com";
    private static final String AJAX = "https://apifile2.woozooo.com/ajaxfolder.php?file=";
    private static final String APK_HOST = "https://developer2oss.lanzouc.com:661";
    /** 桌面浏览器 UA；手机 UA 会触发「非会员不支持分享 apk」。 */
    static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/100.0.4896.143 Safari/537.36";
    private static final int[] ACW_POS = {
            0xf, 0x23, 0x1d, 0x18, 0x21, 0x10, 0x1, 0x26, 0xa, 0x9,
            0x13, 0x1f, 0x28, 0x1b, 0x16, 0x17, 0x19, 0xd, 0x6, 0xb,
            0x27, 0x12, 0x14, 0x8, 0xe, 0x15, 0x20, 0x1a, 0x2, 0x1e,
            0x7, 0x4, 0x11, 0x5, 0x3, 0x1c, 0x22, 0x25, 0xc, 0x24
    };
    private static final String ACW_MASK = "3000176000856006061501533003690027800375";
    private static String acwCookie;
    /** 蓝奏云/阿里云盾下发的风控 Cookie，ajax.php 校验必须原样回传。 */
    private static final Map<String, String> cookies = new LinkedHashMap<String, String>();

    static final class Result {
        final String version;
        final String name;
        final String size;
        final String id;
        final String url;

        Result(String version, String name, String size, String id) {
            this.version = version;
            this.name = name;
            this.size = size;
            this.id = id;
            this.url = BASE + "/" + id;
        }

        /** 蓝奏云以 .zip 分享 APK，本地落盘安装时需还原为 .apk。 */
        String installName() {
            return name.replaceFirst("(?i)\\.zip$", ".apk");
        }
    }

    private static final class Candidate {
        final String id;
        final String name;
        final String size;
        final String version;

        Candidate(String id, String name, String size, String version) {
            this.id = id;
            this.name = name;
            this.size = size;
            this.version = version;
        }
    }

    private static String pick(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static String varValue(String html, String name) {
        if (name == null) return null;
        return pick(Pattern.compile("var\\s+" + Pattern.quote(name) + "\\s*=\\s*'([^']+)'"), html);
    }

    private static int compareVersion(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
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

    private static String form(String... kv) throws UnsupportedEncodingException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (i > 0) sb.append('&');
            sb.append(URLEncoder.encode(kv[i], "UTF-8"))
              .append('=')
              .append(URLEncoder.encode(kv[i + 1], "UTF-8"));
        }
        return sb.toString();
    }

    /** 从阿里云盾 var arg1='...' 挑战页计算 acw_sc__v2 Cookie，无需 WebView。 */
    private static String solveAcw(String html) {
        Matcher m = Pattern.compile("var\\s+arg1\\s*=\\s*'([0-9A-Fa-f]+)'").matcher(html);
        if (!m.find()) return null;
        String arg1 = m.group(1);
        if (arg1.length() < ACW_POS.length) return null;
        char[] boxed = new char[ACW_POS.length];
        for (int i = 0; i < arg1.length(); i++) {
            for (int j = 0; j < ACW_POS.length; j++) {
                if (ACW_POS[j] == i + 1) {
                    boxed[j] = arg1.charAt(i);
                    break;
                }
            }
        }
        String unboxed = new String(boxed);
        int n = Math.min(unboxed.length(), ACW_MASK.length());
        StringBuilder out = new StringBuilder();
        for (int x = 0; x + 1 < n; x += 2) {
            int a = Integer.parseInt(unboxed.substring(x, x + 2), 16)
                    ^ Integer.parseInt(ACW_MASK.substring(x, x + 2), 16);
            String h = Integer.toHexString(a);
            if (h.length() == 1) out.append('0');
            out.append(h);
        }
        return out.toString();
    }

    private static void captureCookies(CloudNet.Response r) {
        if (r == null || r.headers == null) return;
        for (Map.Entry<String, List<String>> e : r.headers.entrySet()) {
            if (!"Set-Cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) continue;
            for (String line : e.getValue()) {
                String pair = line.split(";")[0].trim();
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String name = pair.substring(0, eq).trim();
                if ("acw_tc".equals(name) || "cdn_sec_tc".equals(name)
                        || "down_ip".equals(name) || "acw_sc__v2".equals(name)) {
                    cookies.put(name, pair.substring(eq + 1).trim());
                }
            }
        }
    }

    private static String cookieHeader() {
        if (cookies.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static Map<String, String> browserHeaders(String... kv) {
        Map<String, String> h = CloudNet.headers(kv);
        // 蓝奏云下载风控会校验浏览器语言头；缺失时直链返回「网络异常，需要验证后下载」页面。
        if (!h.containsKey("Accept-Language")) h.put("Accept-Language", "zh-CN,zh;q=0.9");
        return h;
    }

    private static Map<String, String> headers(String... kv) {
        Map<String, String> h = browserHeaders(kv);
        String c = cookieHeader();
        if (c != null) h.put("Cookie", c);
        return h;
    }

    private static CloudNet.Response get(String url, String... kv) throws Exception {
        CloudNet.Response r = CloudNet.request("GET", url, headers(kv), null, 1024 * 512);
        captureCookies(r);
        String solved = solveAcw(r.text());
        if (solved != null) {
            acwCookie = solved;
            cookies.put("acw_sc__v2", solved);
            r = CloudNet.request("GET", url, headers(kv), null, 1024 * 512);
            captureCookies(r);
        }
        return r;
    }

    private static CloudNet.Response post(String url, String body, String... kv) throws Exception {
        CloudNet.Response r = CloudNet.request("POST", url, headers(kv),
                body.getBytes("UTF-8"), 1024 * 512);
        captureCookies(r);
        String solved = solveAcw(r.text());
        if (solved != null) {
            acwCookie = solved;
            cookies.put("acw_sc__v2", solved);
            r = CloudNet.request("POST", url, headers(kv),
                    body.getBytes("UTF-8"), 1024 * 512);
            captureCookies(r);
        }
        return r;
    }

    /** null 表示文件夹中没有lite版 APK；有新版时由调用方与当前版本比较。 */
    static Result latestLite() throws Exception {
        CloudNet.Response page = get(FOLDER_URL, "User-Agent", DESKTOP_UA);
        if (page.status != 200) throw new Exception("无法打开版本列表页 (" + page.status + ")");
        String html = page.text();
        String t = varValue(html, pick(Pattern.compile("'t'\\s*:\\s*([A-Za-z_]\\w*)"), html));
        String k = varValue(html, pick(Pattern.compile("'k'\\s*:\\s*([A-Za-z_]\\w*)"), html));
        String fid = pick(Pattern.compile("ajaxfolder\\.php\\?file=(\\d+)"), html);
        String uid = pick(Pattern.compile("'uid'\\s*:\\s*'([^']+)'"), html);
        String puid = pick(Pattern.compile("'puid'\\s*:\\s*'([^']+)'"), html);
        if (t == null || k == null || fid == null || uid == null || puid == null) {
            throw new Exception("版本列表页格式已变化");
        }

        String body = form("lx", "2", "fid", fid, "uid", uid, "puid", puid,
                "pg", "1", "rep", "0", "t", t, "k", k, "up", "1", "ls", "1", "pwd", PASSWORD);
        CloudNet.Response resp = post(AJAX + fid, body,
                "User-Agent", DESKTOP_UA, "Referer", FOLDER_URL,
                "X-Requested-With", "XMLHttpRequest",
                "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        if (resp.status != 200) throw new Exception("版本列表请求失败 (" + resp.status + ")");
        JSONObject payload = new JSONObject(resp.text());
        if (!"1".equals(payload.optString("zt"))) {
            throw new Exception(payload.optString("info", "提取码无效"));
        }
        JSONArray list = payload.optJSONArray("text");
        if (list == null) throw new Exception("服务器返回数据格式异常");

        List<Candidate> found = new ArrayList<Candidate>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "");
            String name = item.optString("name_all", "");
            String size = item.optString("size", "");
            String lower = name.toLowerCase();
            boolean isPackage = lower.endsWith(".apk") || lower.endsWith(".zip");
            if (id.length() == 0 || !isPackage || !lower.contains("lite")) continue;
            Matcher vm = Pattern.compile("(\\d+\\.\\d+\\.\\d+)").matcher(name);
            if (!vm.find()) continue;
            found.add(new Candidate(id, name, size, vm.group(1)));
        }
        if (found.isEmpty()) return null;
        Candidate best = found.get(0);
        for (int i = 1; i < found.size(); i++) {
            if (compareVersion(found.get(i).version, best.version) > 0) best = found.get(i);
        }
        return new Result(best.version, best.name, best.size, best.id);
    }

    /** 解析单文件页的真实下载候选直链；桌面 UA 直接走 APK 下载链，不探测落地页。 */
    static List<String> downloadCandidates(Result result) throws Exception {
        CloudNet.Response page = get(result.url, "User-Agent", DESKTOP_UA);
        String html = page.text();
        String fid = pick(Pattern.compile("var\\s+fid\\s*=\\s*(\\d+)"), html);
        String iframe = pick(Pattern.compile("<iframe[^>]*src=\"([^\"]+)\""), html);
        if (fid == null || iframe == null) return new ArrayList<String>();
        String iframeUrl = iframe.startsWith("/") ? BASE + iframe : iframe;

        CloudNet.Response frame = get(iframeUrl, "User-Agent", DESKTOP_UA, "Referer", result.url);
        String frameHtml = frame.text();
        String ajaxdata = varValue(frameHtml,
                pick(Pattern.compile("'websignkey'\\s*:\\s*([A-Za-z_]\\w*)"), frameHtml));
        String wpSign = varValue(frameHtml,
                pick(Pattern.compile("'sign'\\s*:\\s*([A-Za-z_]\\w*)"), frameHtml));
        if (ajaxdata == null) ajaxdata = varValue(frameHtml, "ajaxdata");
        if (wpSign == null) wpSign = varValue(frameHtml, "wp_sign");
        if (ajaxdata == null || wpSign == null) return new ArrayList<String>();

        String body = form("action", "downprocess", "websignkey", ajaxdata,
                "signs", ajaxdata, "sign", wpSign, "websign", "", "kd", "0", "ves", "1");
        CloudNet.Response resp = post(BASE + "/ajaxfiles.php?file=" + fid, body,
                "User-Agent", DESKTOP_UA, "Referer", iframeUrl,
                "X-Requested-With", "XMLHttpRequest",
                "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        String raw = resp.text();
        android.util.Log.i("LanzouUpdate", "ajaxfiles status=" + resp.status
                + " len=" + (resp.body == null ? -1 : resp.body.length)
                + " head=" + raw.substring(0, Math.min(120, raw.length())).replace('\n', ' '));
        JSONObject payload = new JSONObject(raw);
        String url = payload.optString("url", "");
        if (url.length() == 0) return new ArrayList<String>();
        String dom = payload.optString("dom", "");
        List<String> candidates = new ArrayList<String>();
        candidates.add(APK_HOST + "/file/" + url + "&toolsdown");
        if (dom.length() > 0 && !dom.equals(APK_HOST)) {
            candidates.add(dom + "/file/" + url + "&toolsdown");
        }
        return candidates;
    }

    /** 直链偶尔返回「系统发现您的网络异常，需要验证后下载」落地页，按页面 ajax.php 换取真实地址。 */
    private static List<String> resolveVerifyUrls(String landingUrl, String html) {
        List<String> out = new ArrayList<String>();
        if (html == null || !html.contains("ajax.php")) return out;
        String file = pick(Pattern.compile("'file'\\s*:\\s*'([^']+)'"), html);
        String sign = pick(Pattern.compile("'sign'\\s*:\\s*'([^']+)'"), html);
        if (file == null || sign == null) return out;
        String ajaxUrl;
        try {
            ajaxUrl = new java.net.URL(landingUrl).toURI().resolve("ajax.php").toString();
        } catch (Exception e) {
            return out;
        }
        for (int el = 1; el <= 3; el++) {
            try {
                String body = form("file", file, "el", String.valueOf(el), "sign", sign);
                CloudNet.Response r = post(ajaxUrl, body,
                        "User-Agent", DESKTOP_UA, "Referer", landingUrl,
                        "X-Requested-With", "XMLHttpRequest",
                        "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                JSONObject data = new JSONObject(r.text());
                String u = data.optString("url", "");
                if (!"1".equals(data.optString("zt")) || u.length() == 0
                        || u.contains("SignError")) continue;
                out.add(new java.net.URL(landingUrl).toURI().resolve(u).toString());
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static boolean isApk(CloudNet.Response r) {
        return r != null && r.status == 200 && r.body != null
                && r.body.length >= 100 * 1024 && r.body[0] == 0x50 && r.body[1] == 0x4b;
    }

    private static String headHex(CloudNet.Response r) {
        if (r == null || r.body == null || r.body.length < 2) return "-";
        return String.format("%02x%02x", r.body[0] & 0xff, r.body[1] & 0xff);
    }

    private static void logHtml(CloudNet.Response r) {
        try {
            String t = r == null ? "" : r.text();
            if (t.length() > 0) {
                android.util.Log.i("LanzouUpdate", "html=" + t.substring(0, Math.min(360, t.length()))
                        .replace('\n', ' ').replace('\r', ' '));
            }
        } catch (Exception ignored) {}
    }

    static final class DownloadResult {
        final File file;
        final String error;
        DownloadResult(File file, String error) {
            this.file = file;
            this.error = error;
        }
    }

    /** 后台线程调用：解析并下载更新包，不触碰 UI，也不拉起安装界面。 */
    static DownloadResult downloadToFile(final Context ctx, final Result result,
                                         final CloudNet.ProgressListener listener) {
        final String safe = result.installName().replaceAll("[\\\\/:*?\"<>|]", "_");
        File dir = new File(ctx.getExternalFilesDir(null), "updates");
        if (!dir.exists()) dir.mkdirs();
        final File out = new File(dir, safe);
        List<String> candidates;
        try {
            candidates = downloadCandidates(result);
        } catch (Exception e) {
            android.util.Log.e("LanzouUpdate", "resolve failed: " + e.getClass().getSimpleName(), e);
            return new DownloadResult(null, "下载地址解析失败：" + CloudNet.safeError(e));
        }
        if (candidates.isEmpty()) {
            android.util.Log.w("LanzouUpdate", "no download candidates");
            return new DownloadResult(null, "未返回下载地址");
        }
        for (String url : candidates) {
            try {
                // 真实 APK 直链无需 Cookie；带上分享页风控 Cookie 反而可能触发「网络异常」验证页。
                CloudNet.Response resp = CloudNet.request("GET", url,
                        browserHeaders("User-Agent", DESKTOP_UA, "Referer", BASE + "/",
                                "Accept", "*/*", "Accept-Encoding", "identity"),
                        null, 20 * 1024 * 1024, listener);
                android.util.Log.i("LanzouUpdate", "download url=" + url + " status="
                        + (resp == null ? -1 : resp.status) + " len="
                        + (resp == null || resp.body == null ? -1 : resp.body.length)
                        + " head=" + headHex(resp));
                if (!isApk(resp)) logHtml(resp);
                if (isApk(resp)) {
                    writeApk(out, resp);
                    return new DownloadResult(out, null);
                }
                captureCookies(resp);
                // 备用下载域名可能返回阿里云盾 acw_sc__v2 挑战页；解出 Cookie 后重试一次。
                String solved = solveAcw(resp == null ? "" : resp.text());
                if (solved != null) {
                    acwCookie = solved;
                    cookies.put("acw_sc__v2", solved);
                    CloudNet.Response retry = CloudNet.request("GET", url,
                            headers("User-Agent", DESKTOP_UA, "Referer", BASE + "/",
                                    "Accept", "*/*", "Accept-Encoding", "identity"),
                            null, 20 * 1024 * 1024, listener);
                    if (isApk(retry)) {
                        writeApk(out, retry);
                        return new DownloadResult(out, null);
                    }
                    resp = retry;
                }
                for (String verified : resolveVerifyUrls(url, resp == null ? "" : resp.text())) {
                    CloudNet.Response apk = CloudNet.request("GET", verified,
                            headers("User-Agent", DESKTOP_UA, "Referer", url),
                            null, 20 * 1024 * 1024, listener);
                    if (!isApk(apk)) continue;
                    writeApk(out, apk);
                    return new DownloadResult(out, null);
                }
            } catch (Exception e) {
                android.util.Log.w("LanzouUpdate", "download failed: " + CloudNet.safeError(e));
                if (out.exists()) out.delete();
            }
        }
        return new DownloadResult(null, "需要人机验证或下载地址失效");
    }

    /** 应用内下载并调起安装；返回 null 表示已调起安装，否则返回错误说明。 */
    static String installApk(final Context ctx, final Result result) {
        return installApk(ctx, result, null);
    }

    static String installApk(final Context ctx, final Result result,
                             final CloudNet.ProgressListener listener) {
        DownloadResult r = downloadToFile(ctx, result, listener);
        if (r.error == null) installIntent(ctx, r.file);
        return r.error;
    }

    /** UI 线程调用：后台下载更新包，主线程展示进度、调起安装或提示失败。 */
    static void installApkAsync(final Activity act, final Result result) {
        final ProgressDialog pd = new ProgressDialog(act);
        pd.setMessage("正在下载 lite 更新包…");
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                final DownloadResult downloaded = downloadToFile(act, result,
                        new CloudNet.ProgressListener() {
                            @Override public void onProgress(final int received, final int total) {
                                ui.post(new Runnable() {
                                    @Override public void run() {
                                        try {
                                            if (total > 0) {
                                                pd.setProgress((int) (received * 100L / total));
                                            }
                                        } catch (Exception ignored) {}
                                    }
                                });
                            }
                        });
                ui.post(new Runnable() {
                    @Override public void run() {
                        try { pd.dismiss(); } catch (Exception ignored) {}
                        if (act.isFinishing()) return;
                        if (downloaded.error == null) {
                            installIntent(act, downloaded.file);
                        } else {
                            Toast.makeText(act, "更新下载失败：" + downloaded.error,
                                    Toast.LENGTH_LONG).show();
                            startWebViewFallback(act, result, null);
                        }
                    }
                });
            }
        }, "lanzou-download").start();
    }

    private static void writeApk(File out, CloudNet.Response resp) throws Exception {
        FileOutputStream fos = new FileOutputStream(out);
        try {
            fos.write(resp.body);
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static void installIntent(Context ctx, File out) {
        Intent install = new Intent(Intent.ACTION_VIEW);
        install.setDataAndType(Uri.fromFile(out), "application/vnd.android.package-archive");
        install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(install);
    }

    /**
     * 蓝奏云风控/会员限制时，用内置 WebView 执行阿里云盾 JS 挑战并自动点下载。
     * 以桌面 UA 加载单文件页，避免手机浏览器「非会员不支持分享 apk」提示。
     */
    /** 在主线程启动内置 WebView 自动完成蓝奏云验证下载；失败时回调 onFail。 */
    static void startWebViewFallback(final Activity act, final Result result, final Runnable onFail) {
        final String desktopUa = DESKTOP_UA;
        final File dir = new File(act.getExternalFilesDir(null), "updates");
        if (!dir.exists()) dir.mkdirs();
        final File out = new File(dir, result.installName().replaceAll("[\\\\/:*?\"<>|]", "_"));
        act.runOnUiThread(new Runnable() {
            @Override public void run() {
                final FrameLayout host = new FrameLayout(act);
                host.setAlpha(0f);
                final WebView web = new WebView(act);
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setDomStorageEnabled(true);
                web.getSettings().setUserAgentString(desktopUa);
                host.addView(web, new FrameLayout.LayoutParams(1, 1));
                final FrameLayout decor = (act.getWindow().getDecorView() instanceof FrameLayout)
                        ? (FrameLayout) act.getWindow().getDecorView() : null;
                if (decor != null) decor.addView(host, new FrameLayout.LayoutParams(1, 1));
                CookieManager.getInstance().setAcceptCookie(true);
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
                }

                final Handler main = new Handler(Looper.getMainLooper());
                final long start = SystemClock.elapsedRealtime();
                final boolean[] done = new boolean[1];
                final Runnable cleanup = new Runnable() {
                    @Override public void run() {
                        try {
                            host.removeView(web);
                            if (decor != null) decor.removeView(host);
                            web.destroy();
                        } catch (Exception ignored) {}
                    }
                };
                final Runnable startDownload = new Runnable() {
                    @Override public void run() {
                        final String url = (String) web.getTag();
                        if (url == null) return;
                        new Thread(new Runnable() {
                            @Override public void run() {
                                String err = downloadViaWebViewCookies(act, url, desktopUa, out);
                                main.post(new Runnable() {
                                    @Override public void run() {
                                        cleanup.run();
                                        if (err == null) installIntent(act, out);
                                        else if (onFail != null) onFail.run();
                                    }
                                });
                            }
                        }).start();
                    }
                };
                web.setDownloadListener(new DownloadListener() {
                    @Override public void onDownloadStart(String url, String ua,
                                                          String cd, String mime, long len) {
                        if (done[0]) return;
                        done[0] = true;
                        web.setTag(url);
                        startDownload.run();
                    }
                });
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                        if (url != null && url.contains("/file/") && !url.contains(".php")) {
                            if (!done[0]) {
                                done[0] = true;
                                web.setTag(url);
                                startDownload.run();
                            }
                            return true;
                        }
                        return false;
                    }
                });
                final Runnable poll = new Runnable() {
                    @Override public void run() {
                        if (done[0]) return;
                        if (SystemClock.elapsedRealtime() - start > 50_000) {
                            done[0] = true;
                            cleanup.run();
                            if (onFail != null) onFail.run();
                            return;
                        }
                        final String js = "(function(){"
                                + "var a=document.querySelector('#go a, #tourl a.txt, a.txt');"
                                + "if(a){a.click();return 'clicked';}"
                                + "if(typeof down_r==='function'){down_r(2);return 'verify';}"
                                + "return 'wait';})()";
                        web.evaluateJavascript(js, null);
                        main.postDelayed(this, 1500);
                    }
                };
                try {
                    web.loadUrl(result.url);
                    main.postDelayed(poll, 1500);
                } catch (Exception e) {
                    done[0] = true;
                    cleanup.run();
                    if (onFail != null) onFail.run();
                }
            }
        });
    }

    private static String downloadViaWebViewCookies(Context ctx, String url,
                                                    String ua, File out) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(45000);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Referer", BASE + "/");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null && cookies.length() > 0) {
                conn.setRequestProperty("Cookie", cookies);
            }
            if (conn.getResponseCode() != 200) return "下载失败";
            InputStream in = conn.getInputStream();
            byte[] magic = new byte[2];
            if (in.read(magic) < 2 || magic[0] != 0x50 || magic[1] != 0x4b) {
                in.close();
                return "未返回 APK 文件";
            }
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write(magic);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                fos.flush();
            } finally {
                fos.close();
                in.close();
            }
            if (out.length() < 100 * 1024) {
                out.delete();
                return "下载内容过小";
            }
            return null;
        } catch (Exception e) {
            if (out.exists()) out.delete();
            return String.valueOf(e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private LanzouUpdate() { throw new AssertionError(); }
}
