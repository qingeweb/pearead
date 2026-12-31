package com.pearead.lite;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** 本机目录传输：用于把局域网对端写入的 CRDT 槽位合并进本机数据。 */
final class LocalFolderTransport implements SyncTransport {
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_.-]+\\.(json|bin)$");
    private final File root;

    LocalFolderTransport(String path) {
        this.root = new File(path);
    }

    private File file(String name) throws Exception {
        if (name == null || !NAME.matcher(name).matches() || name.contains("..")) {
            throw new IllegalArgumentException("文件名非法");
        }
        return new File(root, name);
    }

    private static String etag(File f) {
        return "\"" + Long.toHexString(f.length()) + "-" + Long.toHexString(f.lastModified()) + "\"";
    }

    @Override public Map<String, String> listWithEtags() throws Exception {
        root.mkdirs();
        Map<String, String> out = new LinkedHashMap<String, String>();
        File[] files = root.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && NAME.matcher(f.getName()).matches()) {
                out.put(f.getName(), etag(f));
            }
        }
        return out;
    }

    @Override public byte[] readBytes(String name) throws Exception {
        File f = file(name);
        if (!f.isFile()) return null;
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return b;
        } finally {
            in.close();
        }
    }

    @Override public String read(String name) throws Exception {
        byte[] b = readBytes(name);
        return b == null ? null : new String(b, "UTF-8");
    }

    @Override public void writeBytes(String name, byte[] bytes) throws Exception {
        root.mkdirs();
        File f = file(name);
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(bytes);
        } finally {
            out.close();
        }
        if (f.exists()) f.delete();
        tmp.renameTo(f);
    }

    @Override public void write(String name, String text) throws Exception {
        writeBytes(name, text.getBytes("UTF-8"));
    }

    @Override public String etag(String name) throws Exception {
        File f = file(name);
        return f.isFile() ? etag(f) : null;
    }

    @Override public void writeText(String name, String text) throws Exception {
        write(name, text);
    }

    @Override public Map<String, Long> updatedAt() throws Exception {
        Map<String, String> listed = listWithEtags();
        Map<String, Long> out = new LinkedHashMap<String, Long>();
        for (String name : listed.keySet()) {
            out.put(name, new File(root, name).lastModified());
        }
        return out;
    }

    @Override public void delete(String name) throws Exception {
        File f = file(name);
        if (f.exists()) f.delete();
    }

    @Override public boolean parallel() { return false; }
    @Override public SyncTransport fork() throws Exception { return this; }
    @Override public void close() {}
}
