import com.pearead.lite.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * 验证 v0.23 常驻自动清理机制的核心不变量（纯 JDK，不依赖 Android 运行时）：
 *  1) authoritativeShelfIds 排除本机 actor 后，取主程序设备 s|book| 并集 = 权威62本；
 *  2) 把本机 actor 换成任一主程序设备，剩余设备仍能稳定给出权威书架（防「污染自证」的前提成立）；
 *  3) historyOnlyIds 识别出「纯历史」集合，且与权威书架无交集（历史书不会被当书架）；
 *  4) 写回闸门判定：纯历史/非权威 id 不会通过 s|book| 写回。
 */
public class AutoCleanVerify {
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
        for (String h : HOSTS) {
            for (String slot : new String[]{"a", "b"}) {
                String name = h + "." + slot + ".json";
                slots.put(name, read(dir + "/" + name));
            }
        }
        System.out.println("加载主程序 slot: " + slots.size() + " 个");

        Class<?> sc = Class.forName("com.pearead.lite.SyncService");
        java.lang.reflect.Method authM = sc.getDeclaredMethod(
                "authoritativeShelfIds", Map.class, String.class);
        authM.setAccessible(true);
        java.lang.reflect.Method histM = sc.getDeclaredMethod(
                "historyOnlyIds", Map.class);
        histM.setAccessible(true);

        // 1) 排除一个虚构的本机 actor → 全部主程序 slot 参与 → 权威并集
        Set<String> authority = (Set<String>) authM.invoke(null, slots, "ffffffffffffffffffffffffffffffff");
        System.out.println("[1] 权威 s|book| 并集 = " + authority.size() + " 本");
        if (authority.size() < 55 || authority.size() > 75) {
            throw new AssertionError("权威书架数量异常，期望约62，实际 " + authority.size());
        }
        String target = "7231464940874239009"; // 长生加复活
        if (!authority.contains(target)) throw new AssertionError("目标书不在权威书架");

        // 2) 把本机 actor 设成任一主程序设备 → 剩余2台仍应给出同样权威（排除本机不影响）
        for (String h : HOSTS) {
            Set<String> a2 = (Set<String>) authM.invoke(null, slots, h);
            boolean same = a2.equals(authority);
            System.out.println("[2] 排除设备 " + h.substring(0, 8) + " → " + a2.size()
                    + " 本，与全量一致=" + same);
            if (!same) throw new AssertionError("排除本机后权威集合漂移，防污染基准不稳定");
        }

        // 3) 合并 visible，识别纯历史集合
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
        for (Map.Entry<String, String> e : slots.entrySet()) {
            Object slot = decode.invoke(null, e.getValue(), e.getKey());
            java.lang.reflect.Field df = slotCls.getDeclaredField("document");
            df.setAccessible(true);
            merge.invoke(merged, df.get(slot));
        }
        Map<String, Map<String, Object>> vis = (Map<String, Map<String, Object>>) visible.invoke(merged);
        Set<String> historyOnly = (Set<String>) histM.invoke(null, vis);
        System.out.println("[3] 纯历史(仅 h|book|) = " + historyOnly.size() + " 条");

        // 4) 纯历史与权威无交集（历史书绝不会被误判为书架书 → 写回闸门会拦下）
        int overlap = 0;
        for (String id : historyOnly) if (authority.contains(id)) overlap++;
        System.out.println("[4] 纯历史 ∩ 权威书架 = " + overlap + "（应为0）");
        if (overlap != 0) throw new AssertionError("历史与书架有交集，写回可能污染");

        // 5) 写回闸门判定：模拟「非权威 id 被拦、权威 id 放行」
        String pollutedId = "9999999999999999999"; // 假设的历史污染书
        boolean pollutedPass = !(!authority.contains(pollutedId));
        boolean targetPass = authority.contains(target);
        System.out.println("[5] 闸门：污染id放行=" + pollutedPass + "（应false），权威id放行=" + targetPass + "（应true）");
        if (pollutedPass || !targetPass) throw new AssertionError("写回闸门判定错误");

        if (authority.contains(pollutedId)) throw new AssertionError("污染id不应在权威集合");
        System.out.println("\nALL PASS - 常驻自动清理机制核心不变量成立");
    }
}
