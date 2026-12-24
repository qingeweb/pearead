package com.pearead.lite;

import android.os.Environment;

import java.io.File;
import java.io.FilenameFilter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 扫描本机 TXT 书籍。只用 java.io，兼容 API 19。 */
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
                    return name.toLowerCase().endsWith(".txt");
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
        byte[] bytes;
        try {
            android.util.Log.i("BookStore", "read " + file.getAbsolutePath() + " len=" + file.length());
            bytes = readAll(file);
        } catch (Exception e) {
            android.util.Log.e("BookStore", "read failed: " + e.getMessage());
            return "无法读取文件: " + e.getMessage();
        }
        // 优先 UTF-8（带 BOM 去掉），失败回退 GBK
        try {
            String utf8 = new String(bytes, "UTF-8");
            if (!hasReplacement(utf8)) return stripBom(utf8);
        } catch (Exception ignored) {
        }
        try {
            return new String(bytes, "GBK");
        } catch (Exception e) {
            return new String(bytes);
        }
    }

    private static byte[] readAll(File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static boolean hasReplacement(String s) {
        int count = 0;
        int len = Math.min(s.length(), 4096);
        for (int i = 0; i < len; i++) {
            if (s.charAt(i) == '\uFFFD') count++;
        }
        // 允许极少量替换字符，避免个别坏字节误判
        return count > 3;
    }

    private static String stripBom(String s) {
        if (s.length() > 0 && s.charAt(0) == '\uFEFF') return s.substring(1);
        return s;
    }

    private BookStore() {
    }
}
