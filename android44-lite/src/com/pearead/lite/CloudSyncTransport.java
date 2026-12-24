package com.pearead.lite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** 云盘统一传输适配器：把 CloudDrive 接到 SyncTransport。 */
final class CloudSyncTransport implements SyncTransport {
    private final SyncBackend backend;
    private final android.content.Context context;
    private final String provider;
    private final Map<String, String> cfg;
    private CloudDrive drive;

    CloudSyncTransport(android.content.Context context, String provider, Map<String, String> cfg) {
        this.context = context;
        this.backend = new SyncBackend(context);
        this.provider = provider;
        this.cfg = cfg;
    }

    CloudDrive drive() {
        return drive;
    }

    /** 仅认证并创建驱动，不创建/选择同步目录（供目录浏览使用）。 */
    CloudDrive authDrive() throws Exception {
        ensureAuth();
        return drive;
    }

    private void ensure() throws Exception {
        ensureAuth();
        String folderId = SyncBackend.get(cfg, "folderId", "");
        if (folderId.length() > 0) {
            if (drive instanceof WeiyunCloudDrive) {
                ((WeiyunCloudDrive) drive).setFolder(folderId, SyncBackend.get(cfg, "folderParent", ""));
            } else {
                drive.directory = folderId;
            }
        }
    }

    private void ensureAuth() throws Exception {
        if (drive != null) return;
        String credential = SyncBackend.get(cfg, "password", "{}");
        if ("ali".equals(provider)) drive = new AliCloudDrive(credential);
        else if ("quark".equals(provider)) drive = new QuarkCloudDrive(credential);
        else if ("tianyi".equals(provider)) drive = new TianyiCloudDrive(credential);
        else if ("mobile139".equals(provider)) drive = new MobileCloudDrive(credential);
        else if ("weiyun".equals(provider)) drive = new WeiyunCloudDrive(credential);
        else throw new IllegalStateException("未知云盘: " + provider);
        String before = drive.credentials.toString();
        drive.authenticate("1".equals(SyncBackend.get(cfg, "forceRefresh", "0")));
        String after = drive.credentials.toString();
        if (!before.equals(after)) {
            backend.saveCredentials(provider, after);
            cfg.put("password", after);
        }
    }

    @Override public Map<String, String> listWithEtags() throws Exception {
        ensure();
        if (drive.directory.length() == 0) {
            String folder = SyncBackend.get(cfg, "endpoint", "");
            drive.prepare(folder.length() > 0 ? folder : CloudDrive.DEFAULT_SYNC_FOLDER_NAME);
        }
        JSONArray entries = drive.entries();
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.getJSONObject(i);
            String name = item.optString("name", "");
            if (!Crdt.isSlot(name)) continue;
            // 云盘无 WebDAV ETag：用内容哈希（或大小+修改时间）作稳定指纹，
            // 内容未变的槽位下次同步直接跳过下载与解码，避免每次全量重读。
            String hash = item.optString("content_hash", "");
            if (hash.length() == 0) hash = item.optString("sha1", "");
            if (hash.length() == 0) {
                String size = item.optString("size", "");
                String updated = item.optString("updated_at", "");
                if (size.length() > 0 && updated.length() > 0) hash = size + ":" + updated;
            }
            out.put(name, hash);
        }
        return out;
    }

    @Override public byte[] readBytes(String name) throws Exception {
        ensure();
        return drive.read(name);
    }

    @Override public String read(String name) throws Exception {
        byte[] bytes = readBytes(name);
        return bytes == null ? null : new String(bytes, "UTF-8");
    }

    @Override public void writeBytes(String name, byte[] bytes) throws Exception {
        ensure();
        drive.write(name, bytes);
    }

    @Override public void write(String name, String text) throws Exception {
        writeBytes(name, Crdt.utf8(text));
    }

    @Override public String etag(String name) {
        // 写回后目录列表缓存已失效，重新取一次指纹即可跳过自己刚写的槽位。
        try {
            return listWithEtags().get(name);
        } catch (Exception ignored) {
            return null;
        }
    }
    @Override public void writeText(String name, String text) throws Exception {
        // 可读清单仅用于人工查看，云盘同步不额外消耗上传次数。
    }
    @Override public boolean parallel() { return drive instanceof AliCloudDrive; }
    @Override public SyncTransport fork() {
        return new CloudSyncTransport(context, provider, cfg);
    }
    @Override public void close() { drive = null; }

    @Override public Map<String, Long> updatedAt() throws Exception {
        ensure();
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        JSONArray entries = drive.entries();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.getJSONObject(i);
            String name = item.optString("name", "");
            String text = item.optString("updated_at", "");
            if (!Crdt.isSlot(name) || text.length() == 0) continue;
            Long time = parseIso(text);
            if (time != null) out.put(name, time);
        }
        return out;
    }

    @Override public void delete(String name) throws Exception {
        ensure();
        drive.delete(name);
    }

    /** API19 兼容的 ISO-8601 时间解析（支持 Z、±HH:MM 与毫秒）。 */
    static Long parseIso(String text) {
        try {
            long ms = 0;
            int tz = 0;
            int plus = text.indexOf('+', 10);
            int z = text.indexOf('Z', 10);
            String body = text;
            if (plus > 0) {
                String sign = text.substring(plus + 1);
                int h = Integer.parseInt(sign.substring(0, 2));
                int m = sign.length() >= 5 ? Integer.parseInt(sign.substring(3, 5)) : 0;
                tz = (h * 60 + m) * 60000;
                body = text.substring(0, plus);
            } else if (z > 0) {
                body = text.substring(0, z);
            }
            int dot = body.indexOf('.', 10);
            String secs = body;
            if (dot > 0) {
                String frac = body.substring(dot + 1);
                while (frac.length() < 3) frac += "0";
                ms = Integer.parseInt(frac.substring(0, 3));
                secs = body.substring(0, dot);
            }
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("UTC"));
            c.clear();
            String[] parts = secs.split("[-T:]");
            if (parts.length < 6) return null;
            c.set(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) - 1,
                    Integer.parseInt(parts[2]), Integer.parseInt(parts[3]),
                    Integer.parseInt(parts[4]), Integer.parseInt(parts[5]));
            return c.getTimeInMillis() + ms - tz;
        } catch (Exception ignored) {
            return null;
        }
    }
}
