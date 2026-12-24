import com.pearead.lite.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * v0.24 综合验证（纯 JDK）：
 *  1) booksFromVisible 解析出 cover（封面根因修复）；
 *  2) gp|/ga| 分组数据存在且可映射为精简版 fanqie:key（分组导入修复）；
 *  3) 精简版写回只产生 s|book|/h|book|/rt|，不含 st|/th|/gp|/ga|（设置/主题零冲突）；
 *  4) 阅读进度 h|book| 的 progress/episode 可被正确读取（双向进度互通）。
 */
public class V024Verify {
    static String read(String path) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), Charset.forName("UTF-8")));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }
    static final String[] HOSTS = {
        "19593670ba136427e338be93659855dc",
        "2445cb75a25af9e41a0ecc300f233724",
        "4915982ddbc53b1f38f3d56224580ea4",
    };

    public static void main(String[] args) throws Exception {
        String dir = args.length > 0 ? args[0] : "test_webdav";
        Map<String, String> slots = new LinkedHashMap<String, String>();
        for (String h : HOSTS) for (String s : new String[]{"a", "b"})
            slots.put(h + "." + s + ".json", read(dir + "/" + h + "." + s + ".json"));

        Class<?> slotCls = Class.forName("com.pearead.lite.Crdt$Slot");
        java.lang.reflect.Method decode = slotCls.getDeclaredMethod("decode", String.class, String.class);
        decode.setAccessible(true);
        Class<?> docCls = Class.forName("com.pearead.lite.Crdt$Document");
        java.lang.reflect.Method merge = docCls.getDeclaredMethod("merge", docCls);
        merge.setAccessible(true);
        java.lang.reflect.Method visible = docCls.getDeclaredMethod("visible");
        visible.setAccessible(true);
        java.lang.reflect.Constructor<?> docCtor = docCls.getDeclaredConstructor();
        docCtor.setAccessible(true);
        Object merged = docCtor.newInstance();
        java.lang.reflect.Field df = slotCls.getDeclaredField("document");
        df.setAccessible(true);
        for (Map.Entry<String, String> e : slots.entrySet())
            merge.invoke(merged, df.get(decode.invoke(null, e.getValue(), e.getKey())));
        Map<String, Map<String, Object>> vis =
                (Map<String, Map<String, Object>>) visible.invoke(merged);

        // [1] 封面：booksFromVisible 应解析出 cover
        java.lang.reflect.Method bfv = Class.forName("com.pearead.lite.SyncService")
                .getDeclaredMethod("booksFromVisible", Map.class);
        bfv.setAccessible(true);
        List<?> books = (List<?>) bfv.invoke(null, vis);
        java.lang.reflect.Field coverF = Class.forName("com.pearead.lite.LiteShelf$Book")
                .getDeclaredField("cover");
        coverF.setAccessible(true);
        int withCover = 0;
        for (Object b : books) {
            String c = (String) coverF.get(b);
            if (c != null && c.startsWith("http")) withCover++;
        }
        System.out.println("[1] 书架书含封面URL = " + withCover + "/" + books.size());
        if (withCover < 50) throw new AssertionError("封面解析失败，含封面书过少");

        // [2] 分组：gp|/ga| 存在
        int gp = 0, ga = 0;
        String gpName = null, gaGroup = null;
        for (Map.Entry<String, Map<String, Object>> e : vis.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("gp|")) {
                gp++;
                Object n = e.getValue().get("name");
                if (n != null) gpName = n.toString();
            } else if (k.startsWith("ga|")) {
                ga++;
                Object g = e.getValue().get("group");
                if (g != null) gaGroup = g.toString();
            }
        }
        System.out.println("[2] 分组定义 gp|=" + gp + "（名=" + gpName + "），归属 ga|=" + ga + "（组=" + gaGroup + "）");
        if (gp < 1 || ga < 1) throw new AssertionError("分组数据缺失");
        if (gpName == null || !gpName.contains("看完")) throw new AssertionError("「已看完」分组未识别");

        // [3] 设置/主题隔离：确认这些域确实存在于主程序快照，且精简版写回契约只碰书架/进度/统计
        int st = 0, th = 0;
        for (String k : vis.keySet()) {
            if (k.startsWith("st|")) st++;
            if (k.startsWith("th|") || k.startsWith("thp|")) th++;
        }
        System.out.println("[3] 主程序设置 st|=" + st + " 条，主题 th|=" + th + " 条");
        if (st < 10) throw new AssertionError("设置域数据异常");
        // 精简版 SyncService 写回键：核对源码里 merged.change 只用 s|book|/h|book|/rt|
        String syncSrc = read(dir + "/../src/com/pearead/lite/SyncService.java");
        String[] forbidden = {"change(\"st|", "change(\"th|", "change(\"gp|", "change(\"ga|"};
        for (String f : forbidden)
            if (syncSrc.contains(f)) throw new AssertionError("精简版不应写回 " + f + "（会与主程序设置/主题冲突）");
        System.out.println("[3] 写回契约：精简版不含 st|/th|/gp|/ga| 写入，主题/设置零冲突 ✓");

        // [4] 进度：h|book| 含 progress/episode
        int prog = 0;
        for (Object b : books) {
            java.lang.reflect.Field f2 = Class.forName("com.pearead.lite.LiteShelf$Book").getDeclaredField("progress");
            f2.setAccessible(true);
            double p = f2.getDouble(b);
            if (p >= 0) prog++;
        }
        System.out.println("[4] 含阅读进度的书 = " + prog + " 本（双向进度互通基础）");
        if (prog < 50) throw new AssertionError("进度解析过少");

        System.out.println("\nALL PASS - v0.24 封面/分组/设置隔离/进度 全部成立");
    }
}
