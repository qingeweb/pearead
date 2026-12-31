package com.pearead.lite;

import android.os.Environment;

import java.io.File;
import java.io.FilenameFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 扫描本机 TXT / EPUB 书籍。只用 java.io，兼容 API 19。 */
final class BookStore {
    private static final String[] DIRS = {
        "/sdcard/Books",
        "/sdcard/Download",
        "/sdcard/novel",
        Environment.getExternalStorageDirectory().getAbsolutePath(),
    };

    static List<File> scan() {
        final List<File> found = new ArrayList<File>();
        for (String dir : DIRS) {
            File d = new File(dir);
            if (!d.isDirectory()) continue;
            File[] files = d.listFiles(new FilenameFilter() {
                @Override
                public boolean accept(File dir, String name) {
                    String lower = name.toLowerCase(java.util.Locale.US);
                    return lower.endsWith(".txt") || lower.endsWith(".epub");
                }
            });
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.length() > 0 && !contains(found, f)) found.add(f);
                }
            }
        }
        Collections.sort(found, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        return found;
    }

    private static boolean contains(List<File> list, File f) {
        for (File x : list) {
            if (x.getAbsolutePath().equals(f.getAbsolutePath())) return true;
        }
        return false;
    }

    static String readText(File file) {
        try {
            android.util.Log.i("BookStore", "read " + file.getAbsolutePath() + " len=" + file.length());
            if (file.length() > 40L * 1024 * 1024) return "文件过大，无法打开";
            // 只看文件头判断编码，随后流式解码，避免整本 byte[] 与 String 同时驻留
            // 在 1GB 运存设备上造成 OOM / 打开黑屏。
            byte[] head = new byte[(int) Math.min(file.length(), 4096L)];
            java.io.FileInputStream probe = new java.io.FileInputStream(file);
            try {
                int got = 0;
                while (got < head.length) {
                    int n = probe.read(head, got, head.length - got);
                    if (n <= 0) break;
                    got += n;
                }
                if (got <= 0) return "";
                boolean utf8 = isLikelyUtf8(head, got);
                return decodeStream(file, utf8 ? "UTF-8" : "GBK", utf8 && head[0] == (byte) 0xEF
                        && got > 2 && head[1] == (byte) 0xBB && head[2] == (byte) 0xBF);
            } finally {
                probe.close();
            }
        } catch (Exception e) {
            android.util.Log.e("BookStore", "read failed: " + e.getMessage());
            return "无法读取文件: " + e.getMessage();
        }
    }

    private static String decodeStream(File file, String charset, boolean bom) throws Exception {
        java.io.InputStreamReader reader = new java.io.InputStreamReader(
                new java.io.FileInputStream(file), charset);
        try {
            StringBuilder sb = new StringBuilder((int) Math.min(file.length(), 4L * 1024 * 1024));
            char[] buf = new char[16384];
            int n;
            boolean first = true;
            while ((n = reader.read(buf)) > 0) {
                int start = 0;
                if (first) {
                    first = false;
                    if (bom && n > 0 && buf[0] == '\uFEFF') start = 1;
                }
                sb.append(buf, start, n - start);
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }

    private static boolean isLikelyUtf8(byte[] head, int len) {
        int i = 0;
        int bad = 0;
        if (len >= 3 && head[0] == (byte) 0xEF && head[1] == (byte) 0xBB && head[2] == (byte) 0xBF) {
            return true;
        }
        while (i < len) {
            int b = head[i] & 0xff;
            if (b < 0x80) {
                i++;
                continue;
            }
            int need;
            int cp;
            if ((b & 0xe0) == 0xc0) { need = 1; cp = b & 0x1f; }
            else if ((b & 0xf0) == 0xe0) { need = 2; cp = b & 0x0f; }
            else if ((b & 0xf8) == 0xf0) { need = 3; cp = b & 0x07; }
            else { bad++; i++; continue; }
            if (i + need >= len) return bad <= 3;
            boolean ok = true;
            for (int j = 1; j <= need; j++) {
                int c = head[i + j] & 0xff;
                if ((c & 0xc0) != 0x80) { ok = false; break; }
                cp = (cp << 6) | (c & 0x3f);
            }
            if (!ok || cp < 0x80 || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) {
                bad++;
                i++;
            } else {
                i += need + 1;
            }
            if (bad > 3) return false;
        }
        return true;
    }

    private static String stripBom(String s) {
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') return s.substring(1);
        return s;
    }

    private BookStore() {
    }
}
