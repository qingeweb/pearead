package com.pearead.lite;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 腾讯微云 MCP 官方接口（对齐主程序 WeiyunSyncTransport）。 */
final class WeiyunCloudDrive extends CloudDrive {
    private static final Pattern TOKEN = Pattern.compile(
            "(?:WEIYUN_)?MCP_TOKEN\\s*[=:]\\s*[\"']?([A-Za-z0-9_.-]{16,2048})(?=[\"'\\s;]|$)",
            Pattern.CASE_INSENSITIVE);
    private String parent = "", fileParent = "";
    private int request = 0;

    WeiyunCloudDrive(String credential) throws Exception {
        super(credential);
    }

    private String token() throws IOException {
        String text = credentials.optString("password", credentials.toString());
        Matcher m = TOKEN.matcher(text);
        String value = m.find() ? m.group(1) : text.trim();
        if (!value.matches("[A-Za-z0-9_.-]{16,2048}")) {
            throw new IOException("未识别到微云 API Key，请粘贴从微云官网复制的完整 API Key");
        }
        return value;
    }

    private JSONObject call(String name, JSONObject args) throws Exception {
        JSONObject body = obj(
                "jsonrpc", "2.0", "id", ++request, "method", "tools/call",
                "params", obj("name", "weiyun." + name, "arguments", args));
        CloudNet.Response r = CloudNet.request("POST", "https://www.weiyun.com/api/v3/mcpserver",
                CloudNet.headers("WyHeader", "mcp_token=" + token(),
                        "Content-Type", "application/json"),
                bytes(body.toString()), 8 * 1024 * 1024);
        if (r.status < 200 || r.status >= 300) throw new IOException("微云 HTTP " + r.status);
        JSONObject result = new JSONObject(r.text());
        if (result.has("error")) throw new IOException("微云授权或接口请求失败");
        JSONObject envelope = result.optJSONObject("result");
        if (envelope == null || envelope.optBoolean("isError", false)) {
            throw new IOException("微云拒绝请求，请检查授权目录和 Token");
        }
        JSONArray content = envelope.optJSONArray("content");
        if (content == null) throw new IOException("微云响应无效");
        for (int i = 0; i < content.length(); i++) {
            JSONObject item = content.getJSONObject(i);
            if (!"text".equals(item.optString("type"))) continue;
            JSONObject data = new JSONObject(item.getString("text"));
            Object err = data.opt("error");
            boolean bad = err != null && !"".equals(String.valueOf(err))
                    && !"false".equals(String.valueOf(err)) && !"0".equals(String.valueOf(err));
            int code = data.optInt("code", 0);
            if (bad || code != 0) throw new IOException("微云 " + name + " 操作失败（服务码 " + code + "）");
            return data;
        }
        throw new IOException("微云响应无效");
    }

    private List<JSONObject> entries(boolean root) throws Exception {
        List<JSONObject> all = new ArrayList<JSONObject>();
        final int PAGE = 50;
        for (int offset = 0; offset < 10000; offset += PAGE) {
            JSONObject args = obj("limit", PAGE, "offset", offset, "get_type", 0);
            if (!root) {
                args.put("dir_key", directory);
                args.put("pdir_key", parent);
            }
            JSONObject r = call("list", args);
            if (root) parent = r.optString("pdir_key", "");
            else if (r.optString("pdir_key", "").length() > 0) fileParent = r.optString("pdir_key");
            JSONArray dirs = r.optJSONArray("dir_list");
            JSONArray files = r.optJSONArray("file_list");
            int count = 0;
            if (dirs != null) {
                for (int i = 0; i < dirs.length(); i++) { all.add(dirs.getJSONObject(i)); count++; }
            }
            if (files != null) {
                for (int i = 0; i < files.length(); i++) { all.add(files.getJSONObject(i)); count++; }
            }
            Object finish = r.opt("finish_flag");
            if (finish == null ? count < PAGE
                    : (Boolean.TRUE.equals(finish) || "1".equals(String.valueOf(finish)))) {
                return all;
            }
        }
        throw new IOException("微云授权目录项目过多，请选择专用目录");
    }

    @Override void authenticate(boolean force) throws Exception {
        token();
    }

    void setFolder(String key, String parentKey) {
        directory = key;
        parent = parentKey;
    }

    @Override String prepare(String folder) throws Exception {
        if (directory.length() > 0) return directory;
        String folderId = directory;
        if (folderId.length() > 0) {
            parent = credentials.optString("folderParent", "");
            if (parent.length() == 0) throw new IOException("请选择微云同步目录");
            return folderId;
        }
        requireFolder(folder);
        List<JSONObject> roots = entries(true);
        List<JSONObject> found = new ArrayList<JSONObject>();
        for (JSONObject e : roots) {
            if (folder.equals(e.optString("dir_name"))) found.add(e);
        }
        if (found.size() > 1) throw new IOException("微云存在重名同步文件夹");
        if (found.size() == 1) folderId = found.get(0).optString("dir_key", "");
        else {
            JSONObject created = call("create_dir", obj("pdir_key", parent, "dir_name", folder));
            folderId = created.optString("dir_key", "");
        }
        if (parent.length() == 0 || folderId.length() == 0) {
            throw new IOException("微云未授予文件目录权限");
        }
        directory = folderId;
        return directory;
    }

    @Override JSONArray entries() throws Exception {
        JSONArray out = new JSONArray();
        for (JSONObject e : entries(false)) {
            String name = e.optString("filename", "");
            if (Crdt.isSlot(name)) out.put(obj("name", name, "id", e.optString("file_id")));
        }
        return out;
    }

    private JSONObject findLocal(String name) throws Exception {
        JSONObject found = null;
        for (JSONObject e : entries(false)) {
            if (!name.equals(e.optString("filename"))) continue;
            if (found != null) throw new IOException("微云产生重名快照，暂停同步");
            found = e;
        }
        return found;
    }

    @Override byte[] read(String name) throws Exception {
        requireSlot(name);
        JSONObject file = findLocal(name);
        if (file == null) return null;
        JSONObject r = call("download", obj("items", new JSONArray().put(obj(
                "file_id", file.getString("id"),
                "pdir_key", fileParent.length() > 0 ? fileParent : directory))));
        JSONArray items = r.optJSONArray("items");
        if (items == null || items.length() == 0) throw new IOException("微云下载响应无效");
        JSONObject item = items.getJSONObject(0);
        CloudNet.Response resp = CloudNet.request("GET", item.getString("https_download_url"),
                CloudNet.headers("Cookie", item.optString("cookie", "")), null, MAX);
        if (resp.status != 200) throw new IOException("微云快照下载失败");
        return resp.body;
    }

    @Override void write(String name, byte[] payload) throws Exception {
        requireSlot(name);
        if (payload.length > MAX) throw new IOException("快照超过大小限制");
        JSONObject prior = findLocal(name);
        if (prior != null) {
            call("delete", obj(
                    "file_list", new JSONArray().put(obj(
                            "file_id", prior.getString("id"),
                            "pdir_key", fileParent.length() > 0 ? fileParent : directory)),
                    "delete_completely", true));
            boolean removed = false;
            for (int i = 0; i < 6; i++) {
                if (findLocal(name) == null) { removed = true; break; }
                Thread.sleep(500);
            }
            if (!removed) throw new IOException("微云旧分区尚未更新，请稍后重试");
        }
        WeiyunHash.Hashes hashes = WeiyunHash.compute(payload);
        JSONObject pre = obj("filename", name, "file_size", payload.length,
                "file_sha", hashes.fileSha, "file_md5", hashes.fileMd5,
                "block_sha_list", new JSONArray(),
                "check_sha", hashes.checkSha, "check_data", hashes.checkData);
        for (int round = 0; round < 512; round++) {
            JSONObject r = call("upload", pre);
            if (r.optBoolean("file_exist", false) || r.optInt("upload_state") == 2) return;
            JSONArray channels = r.optJSONArray("channel_list");
            if (channels == null) throw new IOException("微云未返回上传通道");
            JSONObject channel = null;
            for (int i = 0; i < channels.length(); i++) {
                JSONObject c = channels.getJSONObject(i);
                if (c.optLong("len", 0) > 0) { channel = c; break; }
            }
            if (channel == null) throw new IOException("微云未返回上传通道");
            int offset = channel.optInt("offset", -1);
            int end = Math.min(payload.length, offset + channel.optInt("len", 0));
            if (offset < 0 || end <= offset) throw new IOException("微云上传范围无效");
            JSONObject sent = call("upload", obj(
                    "filename", name, "file_size", payload.length,
                    "file_sha", hashes.fileSha, "block_sha_list", new JSONArray(),
                    "check_sha", hashes.checkSha,
                    "upload_key", r.optString("upload_key", ""),
                    "channel_list", channels,
                    "channel_id", channel.opt("id"),
                    "ex", r.opt("ex"),
                    "file_data", CloudDrive.base64(payload, offset, end - offset)));
            if (sent.optInt("upload_state") == 2) return;
        }
        throw new IOException("微云上传尚未完成");
    }

    @Override void delete(String name) throws Exception {}
}
