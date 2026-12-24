package com.pearead.lite;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

/** JVM 单测：内置书源种子能被解析引擎正确加载为可搜索/可目录的源。 */
public class TestBuiltinSources {
    static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }

    static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } finally { in.close(); }
    }

    public static void main(String[] args) throws Exception {
        String base = args.length > 0 ? args[0] : "android44-lite";
        File json = new File(base, "res/raw/builtin_sources.json");
        check(json.exists(), "builtin_sources.json missing: " + json);
        String text = read(json);
        List<LegadoSource> srcs = LegadoSource.parseList(text);
        check(srcs.size() >= 5, "parsed sources too few: " + srcs.size());

        int searchable = 0, tocable = 0;
        for (LegadoSource s : srcs) {
            check(s.name != null && s.name.length() > 0, "empty name");
            check(s.url != null && s.url.length() > 0, "empty url for " + s.name);
            // enabled 默认 true，支持搜索需要 searchUrl + bookList
            if (s.supportsSearch()) searchable++;
            MapCheck: {
                Object o = LegadoSource.parseObject(s.ruleToc);
                java.util.Map<String, Object> m = LiteJson.asObject(o);
                if (m != null && LegadoSource.s(m.get("chapterList")).length() > 0) tocable++;
            }
        }
        check(searchable == srcs.size(), "not all sources searchable: " + searchable + "/" + srcs.size());
        check(tocable == srcs.size(), "not all sources have toc: " + tocable + "/" + srcs.size());

        // 验证兼容：每个源 raw 非空（导出无损）
        for (LegadoSource s : srcs) check(s.raw.length() > 0, "empty raw for " + s.name);

        System.out.println("OK: " + srcs.size() + " builtin sources, "
                + searchable + " searchable, " + tocable + " with toc");
    }
}
