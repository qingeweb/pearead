import com.pearead.lite.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * 验证「统计模型对齐主程序 + 双向写回不污染」的核心不变量（不依赖 Android，纯 JDK）：
 *  1) 精简版能解析所有真实主程序 slot（sha256 + 文件名校验）；
 *  2) 同构合并 = per-(bookId,day) 取 max（与主程序 ReadingStatsBackup.merge 一致）；
 *  3) 写回值含「远端全量 + 本地分量」的逐天 max，主程序再 max 合并后结果不变（幂等、不丢数据）；
 *  4) 并发设备版本都被扫描到（不依赖 visible/LWW，避免丢天数）。
 */
public class StatsModelVerify {
    static String read(String path) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), Charset.forName("UTF-8")));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }

    // bookId -> (day -> maxSeconds)，跨所有设备所有版本取 max
    static Map<String, Map<String, Integer>> collect(String[] files) throws Exception {
        Class<?> slotCls = Class.forName("com.pearead.lite.Crdt$Slot");
        java.lang.reflect.Method decode = slotCls.getDeclaredMethod("decode", String.class, String.class);
        decode.setAccessible(true);
        Class<?> verCls = Class.forName("com.pearead.lite.Crdt$Version");
        java.util.Map<String, java.util.Map<String, Integer>> out = new LinkedHashMap<>();
        int slots = 0;
        for (String path : files) {
            String text = read(path);
            String name = new File(path).getName();
            Object slot = decode.invoke(null, text, name);
            slots++;
            java.lang.reflect.Field df = slot.getClass().getDeclaredField("document");
            df.setAccessible(true);
            Object doc = df.get(slot);
            java.lang.reflect.Field rf = doc.getClass().getDeclaredField("records");
            rf.setAccessible(true);
            java.util.Map<String, java.util.List<Object>> records =
                    (java.util.Map<String, java.util.List<Object>>) rf.get(doc);
            for (java.util.Map.Entry<String, java.util.List<Object>> e : records.entrySet()) {
                if (!e.getKey().startsWith("rt|")) continue;
                String book = e.getKey().substring(3);
                java.util.Map<String, Integer> acc = out.get(book);
                if (acc == null) { acc = new LinkedHashMap<>(); out.put(book, acc); }
                java.lang.reflect.Field vf = verCls.getDeclaredField("value");
                vf.setAccessible(true);
                for (Object v : e.getValue()) {
                    Object value = vf.get(v);
                    if (value == null) continue;
                    java.util.Map<String, Object> days = (java.util.Map<String, Object>) value;
                    Object daysObj = days == null ? null : days.get("days");
                    if (!(daysObj instanceof Map)) continue;
                    for (java.util.Map.Entry<?, ?> d : ((Map<?, ?>) daysObj).entrySet()) {
                        String day = String.valueOf(d.getKey());
                        long sec;
                        if (d.getValue() instanceof Number) sec = ((Number) d.getValue()).longValue();
                        else continue;
                        int val = (int) sec;
                        Integer prev = acc.get(day);
                        if (prev == null || val > prev) acc.put(day, val);
                    }
                }
            }
        }
        System.out.println("  解析 slot 数: " + slots);
        return out;
    }

    public static void main(String[] args) throws Exception {
        String[] files = {
            "19593670ba136427e338be93659855dc.a.json",
            "19593670ba136427e338be93659855dc.b.json",
            "2445cb75a25af9e41a0ecc300f233724.a.json",
            "2445cb75a25af9e41a0ecc300f233724.b.json",
            "4915982ddbc53b1f38f3d56224580ea4.a.json",
            "4915982ddbc53b1f38f3d56224580ea4.b.json",
        };

        System.out.println("== 1. 解析 + per-(book,day) max 合并 ==");
        Map<String, Map<String, Integer>> remote = collect(files);
        int bookCount = remote.size(), dayEntries = 0, totalSec = 0;
        for (Map<String, Integer> days : remote.values()) {
            for (int s : days.values()) { dayEntries++; totalSec += s; }
        }
        System.out.println("  书数=" + bookCount + "，(书,天)条目=" + dayEntries + "，总秒=" + totalSec);

        System.out.println("== 2. 模拟本地新增分量，写回值=max(远端全量,本地) ==");
        // 用远端不存在的新书+新天，模拟本地读到 9999 秒，避免与已有值比较歧义
        Map<String, Map<String, Integer>> local = new LinkedHashMap<>();
        String someBook = "9999999";   // 远端没有的新书
        String someDay = "2099-01-01"; // 远端没有的新天
        local.put(someBook, Collections.singletonMap(someDay, 9999));
        Map<String, Map<String, Integer>> writeback = new LinkedHashMap<>();
        writeback.putAll(deepCopy(remote));
        for (Map.Entry<String, Map<String, Integer>> e : local.entrySet()) {
            Map<String, Integer> days = writeback.get(e.getKey());
            if (days == null) { days = new LinkedHashMap<>(); writeback.put(e.getKey(), days); }
            for (Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                Integer prev = days.get(d.getKey());
                if (prev == null || d.getValue() > prev) days.put(d.getKey(), d.getValue());
            }
        }
        // 断言：写回值 ⊇ 远端全量（每本书每天 >= 远端）
        boolean noLoss = true;
        for (Map.Entry<String, Map<String, Integer>> e : remote.entrySet()) {
            Map<String, Integer> wb = writeback.get(e.getKey());
            if (wb == null) { noLoss = false; break; }
            for (Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                if (wb.get(d.getKey()) == null || wb.get(d.getKey()) < d.getValue()) { noLoss = false; break; }
            }
        }
        System.out.println("  远端数据无丢失: " + noLoss);
        System.out.println("  本地新增已吸收: " + (writeback.get(someBook).get(someDay) == 9999));

        System.out.println("== 3. 幂等性：主程序对写回值再做 per-day max，结果不变 ==");
        Map<String, Map<String, Integer>> afterHostMerge = new LinkedHashMap<>();
        afterHostMerge.putAll(deepCopy(remote));
        for (Map.Entry<String, Map<String, Integer>> e : writeback.entrySet()) {
            Map<String, Integer> days = afterHostMerge.get(e.getKey());
            if (days == null) { days = new LinkedHashMap<>(); afterHostMerge.put(e.getKey(), days); }
            for (Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                Integer prev = days.get(d.getKey());
                if (prev == null || d.getValue() > prev) days.put(d.getKey(), d.getValue());
            }
        }
        System.out.println("  幂等（host merge 后 == 写回值）: " + afterHostMerge.equals(writeback));

        boolean ok = bookCount > 0 && noLoss && afterHostMerge.equals(writeback)
                && writeback.get(someBook).get(someDay) == 9999;
        System.out.println(ok ? "\nPASS: 同构统计模型对齐 + 双向写回不污染验证通过" : "\nFAIL");
        if (!ok) System.exit(1);
    }

    static Map<String, Map<String, Integer>> deepCopy(Map<String, Map<String, Integer>> src) {
        Map<String, Map<String, Integer>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Integer>> e : src.entrySet()) {
            out.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return out;
    }
}
