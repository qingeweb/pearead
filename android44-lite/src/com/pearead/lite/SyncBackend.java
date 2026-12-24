package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 多端同步存储服务注册与配置（对齐主程序 SyncProvider.values）。
 * 每种服务的凭据按 provider 独立保存；旧的 WebDAV 配置自动迁移。
 */
final class SyncBackend {
    static final String SP = "pearead_lite_sync";
    static final String K_PROVIDER = "provider";
    static final String DEFAULT_FOLDER = "pearead";

    static final String[] IDS = {
        "webdav", "webdav-compat", "ali", "quark", "tianyi",
        "mobile139", "weiyun", "ftp", "ftps", "smb"
    };
    static final String[] TITLES = {
        "WebDAV", "WebDAV 兼容模式", "阿里云盘", "夸克网盘", "天翼云盘",
        "中国移动云盘", "腾讯微云", "FTP", "FTPS", "SMB"
    };

    static String title(String provider) {
        for (int i = 0; i < IDS.length; i++) {
            if (IDS[i].equals(provider)) return TITLES[i];
        }
        return TITLES[0];
    }

    static boolean isWebDav(String provider) {
        return "webdav".equals(provider) || "webdav-compat".equals(provider);
    }

    static boolean isCloud(String provider) {
        return "ali".equals(provider) || "quark".equals(provider)
                || "tianyi".equals(provider) || "mobile139".equals(provider)
                || "weiyun".equals(provider);
    }

    private final Context context;
    private final SharedPreferences sp;

    SyncBackend(Context context) {
        this.context = context;
        this.sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    String provider() {
        String p = sp.getString(K_PROVIDER, "");
        for (String id : IDS) if (id.equals(p)) return p;
        return "webdav";
    }

    void select(String provider) {
        for (String id : IDS) {
            if (id.equals(provider)) {
                sp.edit().putString(K_PROVIDER, id).commit();
                return;
            }
        }
    }

    /** 读取指定 provider 的配置；WebDAV 自动兼容旧版独立字段。 */
    Map<String, String> config(String provider) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        String raw = sp.getString("cfg_" + provider, "");
        if (raw.length() > 0) {
            try {
                Map<String, Object> m = LiteJson.asObject(LiteJson.parse(raw));
                if (m != null) {
                    for (Map.Entry<String, Object> e : m.entrySet()) {
                        String v = LiteJson.str(e.getValue());
                        if (v != null) out.put(e.getKey(), v);
                    }
                }
            } catch (Exception ignored) {}
        }
        if (isWebDav(provider)) {
            String ep = sp.getString("endpoint", "");
            String user = sp.getString("user", "");
            String pass = sp.getString("password", "");
            if (!out.containsKey("endpoint") && ep.length() > 0) out.put("endpoint", ep);
            if (!out.containsKey("user") && user.length() > 0) out.put("user", user);
            if (!out.containsKey("password") && pass.length() > 0) out.put("password", pass);
            if (!out.containsKey("insecure")) out.put("insecure", sp.getBoolean("insecure", false) ? "1" : "0");
        }
        return out;
    }

    void save(String provider, Map<String, String> cfg) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : cfg.entrySet()) {
            if (e.getValue() == null) continue;
            if (!first) b.append(',');
            first = false;
            b.append('"').append(e.getKey()).append("\":").append(quote(e.getValue()));
        }
        b.append('}');
        SharedPreferences.Editor ed = sp.edit().putString("cfg_" + provider, b.toString());
        if (isWebDav(provider)) {
            ed.putString("endpoint", get(cfg, "endpoint", ""))
              .putString("user", get(cfg, "user", ""))
              .putString("password", get(cfg, "password", ""))
              .putBoolean("insecure", "1".equals(get(cfg, "insecure", "0")));
        }
        ed.commit();
    }

    /** 云盘 token 轮换后写回凭据，避免下次启动重复登录。 */
    void saveCredentials(String provider, String credentials) {
        Map<String, String> cfg = config(provider);
        cfg.put("password", credentials);
        save(provider, cfg);
    }

    static String get(Map<String, String> cfg, String key, String def) {
        String v = cfg == null ? null : cfg.get(key);
        return v == null ? def : v;
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    /** 根据当前 provider 建立传输；调用方负责 close()。 */
    SyncTransport open() throws Exception {
        return open(provider());
    }

    SyncTransport open(String provider) throws Exception {
        Map<String, String> cfg = config(provider);
        if ("webdav".equals(provider) || "webdav-compat".equals(provider)) {
            return new WebDavTransport(cfg, "webdav-compat".equals(provider));
        }
        if ("ftp".equals(provider) || "ftps".equals(provider)) {
            return new FtpTransport(cfg, "ftps".equals(provider));
        }
        if ("smb".equals(provider)) {
            return new SmbTransport(cfg);
        }
        if (isCloud(provider)) {
            return new CloudSyncTransport(context, provider, cfg);
        }
        throw new IllegalStateException("未知存储服务: " + provider);
    }
}
