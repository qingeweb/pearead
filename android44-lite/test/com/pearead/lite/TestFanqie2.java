package com.pearead.lite;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/** JVM 单测：番茄小说2源可被解析，且 loginUrl/规则里用到的扩展名齐全。 */
public final class TestFanqie2 {
    public static void main(String[] args) throws Exception {
        String root = args.length > 0 ? args[0] : ".";
        String json = read(root + "/res/raw/fanqie2_source.json");

        List<LegadoSource> srcs = LegadoSource.parseList(json);
        if (srcs.size() != 1) throw new AssertionError("期望 1 个源，实际 " + srcs.size());
        LegadoSource s = srcs.get(0);
        check("番茄小说2".equals(s.name), "name=" + s.name);
        check(s.url.contains("fqapi.komr.cn"), "url=" + s.url);
        check(!s.enabled, "番茄源应默认停用");
        Map<String, Object> rs = LegadoSource.rules(s.ruleSearch);
        check(rs.get("bookList") != null, "搜索规则应含 bookList");
        check(!s.searchUrl.isEmpty(), "应有 searchUrl");
        Map<String, Object> rtCheck = LegadoSource.rules(s.ruleToc);
        check(rtCheck.get("chapterList") != null, "目录规则应含 chapterList");
        check(s.loginUrl.contains("getLoginInfoMap"), "loginUrl 应含 getLoginInfoMap");
        check(s.loginUrl.contains("function Map"), "loginUrl 应定义 Map 函数");

        Map<String, Object> rc = LegadoSource.rules(s.ruleContent);
        String content = String.valueOf(rc.get("content"));
        check(content.contains("hexDecodeToString"), "content 应含 hexDecodeToString");
        check(content.contains("eval(String(source.loginUrl))"), "content 应含 eval loginUrl");
        check(content.contains("Map('密钥')"), "content 应含 Map('密钥')");

        Map<String, Object> rt = LegadoSource.rules(s.ruleToc);
        String toc = String.valueOf(rt.get("chapterList"));
        check(toc.contains("java.androidId"), "toc 应含 androidId");
        check(toc.contains("base64Encode"), "toc 应含 base64Encode");
        check(toc.contains("timeFormat"), "toc 应含 timeFormat");

        // 校验已补齐的扩展名都在 LegadoJs 源码中注册
        String js = read(root + "/src/com/pearead/lite/LegadoJs.java");
        String[] ext = {"androidId", "hexDecodeToString", "timeFormat", "longToast",
                "startBrowserAwait", "getLoginInfoMap", "\"put\"", "refreshSourceHost"};
        for (String e : ext) {
            check(js.contains(e), "LegadoJs 缺少扩展: " + e);
        }

        System.out.println("PASS: 番茄小说2源解析 + 扩展注册校验全部通过");
    }

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("FAIL: " + msg);
    }

    private static String read(String path) throws Exception {
        InputStream in = new FileInputStream(path);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } finally { in.close(); }
    }
}
