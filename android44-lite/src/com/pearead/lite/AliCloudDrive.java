package com.pearead.lite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/** 阿里云盘官方开放接口（对齐主程序 AliSyncTransport）。 */
final class AliCloudDrive extends CloudDrive {
    private String access = "", drive = "";
    private List<JSONObject> entriesCache;

    AliCloudDrive(String credential) throws Exception {
        super(credential);
    }

    private Map<String, String> headers() {
        return CloudNet.headers(
                "Authorization", "Bearer " + access,
                "Origin", "https://www.alipan.com",
                "Referer", "https://www.alipan.com/",
                "Content-Type", "application/json");
    }

    private JSONObject post(String path, JSONObject body) throws Exception {
        CloudNet.Response r = CloudNet.request("POST", "https://api.alipan.com" + path,
                headers(), bytes(body.toString()), 4 * 1024 * 1024);
        if (r.status < 200 || r.status >= 300) {
            throw new IOException("阿里云盘 HTTP " + r.status + "，请重新登录");
        }
        // 阿里云盘删除等接口 2xx 返回空正文；空响应视为成功，避免误报清理失败。
        String text = r.text() == null ? "" : r.text().trim();
        if (text.length() == 0) return new JSONObject();
        JSONObject result = new JSONObject(text);
        if (result.has("code")) throw new IOException("阿里云盘接口拒绝请求，请重新登录");
        return result;
    }

    @Override void authenticate(boolean force) throws Exception {
        if (drive.length() > 0) return;
        access = credentials.optString("access_token", "");
        String expire = credentials.optString("expire_time", "");
        long expireAt = 0;
        if (expire.length() > 0) {
            try {
                SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
                fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
                expireAt = fmt.parse(expire).getTime();
            } catch (Exception ignored) {}
        }
        boolean fresh = !force && access.length() > 0
                && expireAt > System.currentTimeMillis() + 5 * 60 * 1000L;
        if (!fresh) {
            String refresh = credentials.optString("refresh_token", "");
            if (refresh.length() == 0) throw new IOException("阿里登录失效，请重新登录");
            CloudNet.Response r = CloudNet.request("POST", "https://auth.alipan.com/v2/account/token",
                    CloudNet.headers("Content-Type", "application/json"),
                    bytes(obj("refresh_token", refresh, "grant_type", "refresh_token").toString()),
                    256 * 1024);
            if (r.status < 200 || r.status >= 300) throw new IOException("阿里登录失效，请重新登录");
            JSONObject token = new JSONObject(r.text());
            if (!token.has("access_token")) throw new IOException("阿里登录失效，请重新登录");
            Iterator<String> it = token.keys();
            while (it.hasNext()) {
                String k = it.next();
                credentials.put(k, token.get(k));
            }
            access = token.getString("access_token");
        }
        if (access.length() == 0) throw new IOException("请先通过阿里云盘网页登录");
        drive = credentials.optString("default_drive_id", "");
        if (drive.length() == 0) {
            JSONObject user = post("/v2/user/get", new JSONObject());
            drive = user.optString("default_drive_id", "");
        }
        if (drive.length() == 0) throw new IOException("阿里云盘未返回默认盘");
    }

    List<JSONObject> entries(String parent) throws Exception {
        List<JSONObject> out = new ArrayList<JSONObject>();
        String marker = "";
        // 按更新时间倒序：时间最新的槽排在最前，目录里堆积大量历史备份时也能优先命中。
        for (int page = 0; page < 8; page++) {
            JSONObject r = post("/v2/file/list", obj(
                    "drive_id", drive, "parent_file_id", parent, "limit", 200,
                    "marker", marker, "order_by", "updated_at", "order_direction", "DESC"));
            JSONArray items = r.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i));
            }
            marker = r.optString("next_marker", "");
            if (marker.length() == 0) return out;
        }
        throw new IOException("阿里目录项目过多，请选择专用同步目录");
    }

    @Override String prepare(String folder) throws Exception {
        if (directory.length() > 0) return directory;
        authenticate(false);
        String folderId = directory;
        if (folderId.length() == 0) {
            requireFolder(folder);
            List<JSONObject> found = new ArrayList<JSONObject>();
            for (JSONObject e : entries("root")) {
                if (folder.equals(e.optString("name"))) found.add(e);
            }
            if (found.size() > 1) throw new IOException("阿里存在重名同步目录");
            if (found.size() == 1) {
                if (!"folder".equals(found.get(0).optString("type"))) {
                    throw new IOException("同名项目不是文件夹");
                }
                folderId = found.get(0).getString("file_id");
            } else {
                JSONObject created = post("/adrive/v2/file/createWithFolders", obj(
                        "drive_id", drive, "parent_file_id", "root", "name", folder,
                        "type", "folder", "check_name_mode", "refuse"));
                folderId = created.optString("file_id", "");
            }
        }
        if (folderId.length() == 0) throw new IOException("阿里云盘目录不可用");
        directory = folderId;
        return directory;
    }

    @Override JSONArray entries() throws Exception {
        if (entriesCache == null) entriesCache = entries(directory);
        JSONArray out = new JSONArray();
        for (JSONObject e : entriesCache) {
            String name = e.optString("name", "");
            if (!Crdt.isSlot(name)) continue;
            JSONObject meta = obj("name", name, "id", e.optString("file_id"));
            // 透传内容哈希/大小与修改时间：前者供增量同步跳过未变槽，后者供历史槽清理判断活跃度
            String hash = e.optString("content_hash", "");
            if (hash.length() > 0) meta.put("content_hash", hash);
            meta.put("size", e.optString("size", ""));
            meta.put("updated_at", e.optString("updated_at", ""));
            out.put(meta);
        }
        return out;
    }

    @Override byte[] read(String name) throws Exception {
        requireSlot(name);
        JSONObject file = find(name);
        if (file == null) return null;
        JSONObject url = post("/v2/file/get_download_url", obj(
                "drive_id", drive, "file_id", file.getString("id"), "expire_sec", 600));
        CloudNet.Response r = CloudNet.request("GET", url.getString("url"),
                CloudNet.headers("Referer", "https://www.aliyundrive.com/"), null, MAX);
        if (r.status != 200) throw new IOException("阿里快照下载失败 HTTP " + r.status);
        return r.body;
    }

    @Override void write(String name, byte[] payload) throws Exception {
        requireSlot(name);
        if (payload.length > MAX) throw new IOException("快照超过大小限制");
        JSONObject created = post("/adrive/v2/file/createWithFolders", obj(
                "drive_id", drive, "parent_file_id", directory, "name", name,
                "type", "file", "size", payload.length, "check_name_mode", "overwrite",
                "content_hash_name", "none", "proof_version", "v1",
                "part_info_list", new JSONArray().put(obj("part_number", 1))));
        if (!created.optBoolean("rapid_upload", false)) {
            JSONArray parts = created.optJSONArray("part_info_list");
            if (parts == null || parts.length() != 1) throw new IOException("阿里返回了不支持的上传分片");
            String uploadUrl = parts.getJSONObject(0).getString("upload_url");
            CloudNet.Response r = CloudNet.exactPut(uploadUrl,
                    CloudNet.headers("Content-Type", ""), payload, 1024);
            if (r.status < 200 || r.status >= 300) throw new IOException("阿里快照上传失败 HTTP " + r.status);
            post("/v2/file/complete", obj(
                    "drive_id", drive, "file_id", created.getString("file_id"),
                    "upload_id", created.getString("upload_id")));
        }
        entriesCache = null;
    }

    @Override void delete(String name) throws Exception {
        requireSlot(name);
        JSONObject file = find(name);
        if (file == null) return;
        try {
            post("/v2/file/delete", obj(
                    "drive_id", drive, "file_id", file.getString("id")));
        } finally {
            entriesCache = null;
        }
    }
}
