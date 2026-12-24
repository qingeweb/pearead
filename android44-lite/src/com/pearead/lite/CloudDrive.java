package com.pearead.lite;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.Locale;

/** 云盘会话抽象（单次同步批次内有状态；凭据由 SyncBackend 持久化）。 */
abstract class CloudDrive {
    static final int MAX = 32 * 1024 * 1024;
    static final String DEFAULT_SYNC_FOLDER_NAME = SyncBackend.DEFAULT_FOLDER;
    final JSONObject credentials;
    String directory = "";

    CloudDrive(String credential) throws Exception {
        JSONObject parsed;
        try {
            parsed = new JSONObject(credential == null ? "{}" : credential);
        } catch (JSONException ignored) {
            parsed = obj("access_token", credential == null ? "" : credential);
        }
        credentials = parsed;
    }

    abstract void authenticate(boolean forceRefresh) throws Exception;
    abstract String prepare(String folder) throws Exception;
    abstract org.json.JSONArray entries() throws Exception;
    abstract byte[] read(String name) throws Exception;
    abstract void write(String name, byte[] bytes) throws Exception;
    abstract void delete(String name) throws Exception;

    JSONObject find(String name) throws Exception {
        org.json.JSONArray files = entries();
        JSONObject found = null;
        for (int i = 0; i < files.length(); i++) {
            JSONObject item = files.getJSONObject(i);
            if (!name.equals(item.optString("name"))) continue;
            if (found != null) throw new IOException("存在重名快照，已停止同步");
            found = item;
        }
        return found;
    }

    static JSONObject obj(Object... values) throws JSONException {
        JSONObject result = new JSONObject();
        for (int i = 0; i + 1 < values.length; i += 2) result.put((String) values[i], values[i + 1]);
        return result;
    }

    static byte[] bytes(String value) {
        try { return value.getBytes("UTF-8"); }
        catch (Exception e) { return value.getBytes(); }
    }

    static String digest(String algorithm, byte[] value) throws Exception {
        return hex(MessageDigest.getInstance(algorithm).digest(value));
    }

    static String hex(byte[] value) {
        StringBuilder result = new StringBuilder();
        for (byte b : value) result.append(String.format(Locale.US, "%02x", b & 255));
        return result.toString();
    }

    /** 标准 Base64 编码（无换行，API19 兼容，便于在桌面端直接做协议单测）。 */
    static String base64(byte[] value, int off, int len) {
        final char[] T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
        StringBuilder b = new StringBuilder((len + 2) / 3 * 4);
        int end = off + len;
        for (int i = off; i < end; ) {
            int b1 = value[i++] & 0xff;
            int b2 = i < end ? value[i++] & 0xff : -1;
            int b3 = i < end ? value[i++] & 0xff : -1;
            b.append(T[b1 >>> 2]);
            if (b2 < 0) {
                b.append(T[(b1 & 3) << 4]).append("==");
            } else if (b3 < 0) {
                b.append(T[((b1 & 3) << 4) | (b2 >>> 4)]);
                b.append(T[(b2 & 15) << 2]).append('=');
            } else {
                b.append(T[((b1 & 3) << 4) | (b2 >>> 4)]);
                b.append(T[((b2 & 15) << 2) | (b3 >>> 6)]);
                b.append(T[b3 & 63]);
            }
        }
        return b.toString();
    }

    static String https(String url) throws IOException {
        if (url.startsWith("//")) url = "https:" + url;
        if (url.startsWith("http://")) url = "https://" + url.substring(7);
        if (!url.startsWith("https://")) throw new IOException("下载地址无效");
        return url;
    }

    static void requireSlot(String name) throws IOException {
        if (!Crdt.isSlot(name)) throw new IOException("快照文件名无效");
    }

    static void requireFolder(String folder) throws IOException {
        if (folder == null || folder.trim().length() == 0 || folder.length() > 64
                || ".".equals(folder) || "..".equals(folder)
                || folder.indexOf('/') >= 0 || folder.indexOf('\\') >= 0) {
            throw new IOException("同步目录名无效");
        }
        for (int i = 0; i < folder.length(); i++) {
            if (folder.charAt(i) < 0x20) throw new IOException("同步目录名无效");
        }
    }
}
