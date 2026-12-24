package com.pearead.lite;

import android.net.Uri;
import android.util.Base64;

import org.json.JSONObject;

import java.io.IOException;
import java.net.URL;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;

/**
 * 天翼云盘 PC 端原生账号密码登录（API19 兼容，零 WebView）。
 *
 * <p>流程对齐开源项目 gowsp/cloud189 的 loginSubmit 实现：
 * unifyLoginForPC 302 跳转 → appConf → encryptConf → RSA PKCS1v15 加密账号密码 →
 * loginSubmit 获取 SSON 与 toUrl → getSessionForPC 换取 accessToken。
 *
 * <p>前提：天翼账号需关闭「设备锁」（官方 App/网页安全设置），否则服务端会要求二次设备校验。
 * 这里不保存账号密码，只把最终 accessToken 交给 SyncBackend 持久化。
 */
final class TianyiLogin {
    private static final String LOGIN_ENTRY =
            "https://cloud.189.cn/unifyLoginForPC.action";
    private static final String OPEN_ORIGIN = "https://open.e.189.cn";
    private static final String RETURN_URL =
            "https://m.cloud.189.cn/zhuanti/2020/loginErrorPc/index.html";
    private static final String APP_ID = "9317140619";

    private static Map<String, String> form(String... pairs) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    private static void collectCookies(Map<String, String> cookies, CloudNet.Response r) {
        if (r == null || r.headers == null) return;
        for (Map.Entry<String, List<String>> entry : r.headers.entrySet()) {
            if (!"Set-Cookie".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null) continue;
            for (String line : entry.getValue()) {
                for (String pair : line.split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        String name = pair.substring(0, eq).trim();
                        String value = pair.substring(eq + 1).trim();
                        if (!value.isEmpty()) cookies.put(name, value);
                    }
                }
            }
        }
    }

    private static String cookieHeader(Map<String, String> cookies) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (b.length() > 0) b.append("; ");
            b.append(e.getKey()).append('=').append(e.getValue());
        }
        return b.toString();
    }

    private static String post(String url, Map<String, String> params, Map<String, String> headers,
                               Map<String, String> cookies) throws Exception {
        Map<String, String> h = new LinkedHashMap<String, String>(headers);
        h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        if (!cookies.isEmpty()) h.put("Cookie", cookieHeader(cookies));
        CloudNet.Response r = CloudNet.request("POST", url, h,
                CloudDrive.bytes(TianyiCloudDrive.join(params, false)), 256 * 1024);
        collectCookies(cookies, r);
        if (r.status != 200) throw new IOException("天翼登录 HTTP " + r.status);
        return r.text();
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        Uri u = Uri.parse(url);
        for (String name : new String[] {"appId", "lt", "reqId"}) {
            String value = u.getQueryParameter(name);
            if (value != null && value.length() > 0) out.put(name, value);
        }
        return out;
    }

    private static String rsaHex(String pubKeyBase64, String plain) throws Exception {
        String pem = pubKeyBase64.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s", "");
        byte[] der = Base64.decode(pem, Base64.DEFAULT);
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        return CloudDrive.hex(cipher.doFinal(CloudDrive.bytes(plain)));
    }

    /** @return 可直接传入 TianyiCloudDrive 的凭据 JSON（含 access_token）。 */
    static JSONObject login(String username, String password) throws Exception {
        String account = username == null ? "" : username.trim();
        if (account.isEmpty() || password == null || password.length() == 0)
            throw new IOException("请输入天翼账号和密码");
        if (account.length() > 128 || password.length() > 128)
            throw new IOException("账号或密码长度超限");

        // 1. 跟随完整 302 跳转链（cloud.189.cn → api/portal → open.e.189.cn 登录页），
        //    从最终 Location 提取 lt / reqId / appId，并保留沿途 Cookie。
        Map<String, String> cookies = new LinkedHashMap<String, String>();
        Map<String, String> entry = form(
                "appId", APP_ID,
                "clientType", "10020",
                "timeStamp", Long.toString(System.currentTimeMillis()),
                "returnURL", RETURN_URL);
        String address = LOGIN_ENTRY + "?" + TianyiCloudDrive.join(entry, true);
        String location = null;
        for (int hop = 0; hop < 6; hop++) {
            Map<String, String> h = TianyiCloudDrive.map(
                    "Accept", "text/html,application/xhtml+xml",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36");
            if (!cookies.isEmpty()) h.put("Cookie", cookieHeader(cookies));
            CloudNet.Response jump = CloudNet.requestRaw("GET", address, h, null, 64 * 1024);
            collectCookies(cookies, jump);
            String next = CloudNet.header(jump, "Location");
            if (jump.status >= 300 && jump.status < 400 && next != null && next.length() > 0) {
                location = new URL(new URL(address), next).toString();
                address = location;
                continue;
            }
            break;
        }
        if (location == null || !location.contains("lt="))
            throw new IOException("天翼登录入口未返回有效跳转地址");
        Map<String, String> q = query(location);
        String appKey = q.containsKey("appId") ? q.get("appId") : APP_ID;
        String reqId = q.containsKey("reqId") ? q.get("reqId") : "";
        String lt = q.containsKey("lt") ? q.get("lt") : "";
        Map<String, String> baseHeaders = form(
                "Origin", OPEN_ORIGIN,
                "Referer", location,
                "Reqid", reqId,
                "lt", lt);

        // 2. appConf 与 encryptConf：获取 RSA 公钥与表单常量。
        JSONObject appConf = new JSONObject(post(
                OPEN_ORIGIN + "/api/logbox/oauth2/appConf.do",
                form("version", "2.0", "appKey", appKey), baseHeaders, cookies)).optJSONObject("data");
        JSONObject encConf = new JSONObject(post(
                OPEN_ORIGIN + "/api/logbox/config/encryptConf.do",
                form("appId", "cloud"),
                form("Referer", location), cookies)).optJSONObject("data");
        if (appConf == null || encConf == null)
            throw new IOException("天翼加密配置获取失败");
        String pubKey = encConf.optString("pubKey", "");
        String pre = encConf.optString("pre", "");
        if (pubKey.isEmpty()) throw new IOException("天翼 RSA 公钥缺失");

        // 3. 提交加密后的账号密码。
        String encName = rsaHex(pubKey, account);
        String encPwd = rsaHex(pubKey, password);
        Map<String, String> submit = form(
                "version", "v2.0",
                "appKey", appConf.optString("appKey", appKey),
                "accountType", appConf.optString("accountType", "1"),
                "userName", pre + encName,
                "epd", pre + encPwd,
                "captchaType", "",
                "validateCode", "",
                "smsValidateCode", "",
                "captchaToken", "",
                "returnUrl", location,
                "mailSuffix", appConf.optString("mailSuffix", "@189.cn"),
                "dynamicCheck", "FALSE",
                "clientType", appConf.optString("clientType", "10020"),
                "cb_SaveName", "0",
                "isOauth2", appConf.optString("isOauth2", "true"),
                "state", "",
                "paramId", appConf.optString("paramId", ""));
        Map<String, String> submitHeaders = new LinkedHashMap<String, String>(baseHeaders);
        if (!cookies.isEmpty()) submitHeaders.put("Cookie", cookieHeader(cookies));
        CloudNet.Response submitted = CloudNet.request("POST",
                OPEN_ORIGIN + "/api/logbox/oauth2/loginSubmit.do", submitHeaders,
                CloudDrive.bytes(TianyiCloudDrive.join(submit, false)), 256 * 1024);
        collectCookies(cookies, submitted);
        if (submitted.status != 200) throw new IOException("天翼登录 HTTP " + submitted.status);
        JSONObject result = new JSONObject(submitted.text());
        String code = result.optString("result", "");
        if (!"0".equals(code) && !"200".equals(code)) {
            String msg = result.optString("msg", "登录失败")
                    .replaceAll("https?://[^\\s]+", "[url]")
                    .replaceAll("[\\r\\n]+", " ")
                    .trim();
            if (msg.length() > 60) msg = msg.substring(0, 60);
            throw new IOException("天翼登录：" + msg + "（请确认已关闭设备锁）");
        }
        String toUrl = result.optString("toUrl", "");
        if (toUrl.isEmpty()) throw new IOException("天翼登录未返回回调地址");
        String sson = CloudNet.cookieValue(submitted, "SSON");

        // 4. 用回调地址换取 accessToken / refreshToken。
        if (sson != null && sson.length() > 0) cookies.put("SSON", sson);
        String sessionUrl = "https://api.cloud.189.cn/getSessionForPC.action?"
                + TianyiCloudDrive.join(form(
                        "rand", Long.toString(System.currentTimeMillis()),
                        "clientType", "TELEPC",
                        "version", "7.1.8.0",
                        "channelId", "web_cloud.189.cn"), true);
        JSONObject session = new JSONObject(post(
                sessionUrl,
                form("redirectURL", toUrl),
                form("Referer", "https://cloud.189.cn/"), cookies));
        String token = session.optString("accessToken", "");
        if (token.isEmpty()) throw new IOException("天翼未返回 accessToken，请关闭设备锁后重试");
        return CloudDrive.obj(
                "access_token", token,
                "refresh_token", session.optString("refreshToken", ""),
                "session_key", session.optString("sessionKey", ""),
                "session_secret", session.optString("sessionSecret", ""),
                "login_name", session.optString("loginName", account));
    }
}
