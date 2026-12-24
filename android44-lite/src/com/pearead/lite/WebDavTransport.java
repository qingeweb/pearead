package com.pearead.lite;

import java.util.LinkedHashMap;
import java.util.Map;

/** WebDAV / WebDAV 兼容模式传输：复用极简 HTTP/1.1 客户端与坚果云 ETag 增量。 */
final class WebDavTransport implements SyncTransport {
    private final Map<String, String> cfg;
    private final boolean compat;
    private WebDav dav;

    WebDavTransport(Map<String, String> cfg, boolean compat) throws WebDav.DavException {
        this.cfg = cfg;
        this.compat = compat;
        this.dav = open();
    }

    private WebDav open() throws WebDav.DavException {
        return new WebDav(SyncBackend.get(cfg, "endpoint", ""),
                SyncBackend.get(cfg, "user", ""),
                SyncBackend.get(cfg, "password", ""),
                "1".equals(SyncBackend.get(cfg, "insecure", "0")));
    }

    @Override public Map<String, String> listWithEtags() throws Exception {
        if (compat) {
            // 兼容模式面向不提供强 ETag 的服务：每次全量读取，不依赖 ETag 跳过。
            Map<String, String> out = new LinkedHashMap<String, String>();
            for (String name : dav.list()) out.put(name, "");
            return out;
        }
        return dav.listWithEtags();
    }

    @Override public byte[] readBytes(String name) throws Exception { return dav.readBytes(name); }
    @Override public String read(String name) throws Exception { return dav.readRaw(name); }
    @Override public void writeBytes(String name, byte[] bytes) throws Exception { dav.writeBytes(name, bytes); }
    @Override public void write(String name, String text) throws Exception { dav.write(name, text); }
    @Override public String etag(String name) throws Exception {
        return compat ? null : dav.etag(name);
    }
    @Override public void writeText(String name, String text) throws Exception {
        if (!compat) dav.writeText(name, text);
    }
    @Override public boolean parallel() { return !compat; }
    @Override public SyncTransport fork() throws Exception { return new WebDavTransport(cfg, compat); }
    @Override public Map<String, Long> updatedAt() throws Exception { return dav.updatedAt(); }
    @Override public void delete(String name) throws Exception { dav.delete(name); }
    @Override public void close() {
        if (dav != null) { dav.close(); dav = null; }
    }
}
