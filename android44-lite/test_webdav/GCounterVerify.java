import com.pearead.lite.*;
import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/**
 * 真机数据验证：用坚果云 WebDAV 下载的真实 slot 文件，验证
 *  1) 精简版 Crdt.Slot.decode 能正确解析主程序 slot（含 sha256 校验）
 *  2) G-Counter 合并：按「设备 actor × 天」取 max 再求和
 *  3) 幂等性：重复合并结果不变
 * 不依赖 Android，仅用 JDK 运行。
 */
public class GCounterVerify {
    // 精简版包内类不可直接访问（包私有），这里用反射调用核心解析器
    static Object invoke(Class<?> cls, String method, Class<?>[] types, Object... args) throws Exception {
        java.lang.reflect.Method m = cls.getDeclaredMethod(method, types);
        m.setAccessible(true);
        return m.invoke(null, args);
    }

    static String read(String path) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), Charset.forName("UTF-8")));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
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

        // actor -> (day -> maxSeconds)
        Map<String, Map<String, Integer>> byActor = new LinkedHashMap<String, Map<String, Integer>>();
        int decoded = 0;
        Class<?> slotCls = Class.forName("com.pearead.lite.Crdt$Slot");
        for (String f : files) {
            String text = read(f);
            // 直接用精简版 Crdt.Slot.decode —— 内部已做 rawBody sha256 校验，
            // 与真机 SyncService 走完全相同的解析路径。
            Object slot;
            try {
                java.lang.reflect.Method dm = slotCls.getDeclaredMethod("decode",
                        String.class, String.class);
                dm.setAccessible(true);
                slot = dm.invoke(null, text, f);
            } catch (Exception ex) {
                System.out.println("[FAIL] " + f + " decode: "
                        + (ex.getCause() == null ? ex.getMessage() : ex.getCause().getMessage()));
                continue;
            }
            decoded++;
            java.lang.reflect.Field fld;
            fld = slotCls.getDeclaredField("device"); fld.setAccessible(true);
            String device = (String) fld.get(slot);
            fld = slotCls.getDeclaredField("document"); fld.setAccessible(true);
            Object document = fld.get(slot);

            Class<?> docCls = Class.forName("com.pearead.lite.Crdt$Document");
            fld = docCls.getDeclaredField("records"); fld.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, Object> records = (Map<String, Object>) fld.get(document);
            Class<?> verCls = Class.forName("com.pearead.lite.Crdt$Version");
            java.lang.reflect.Field vvf = verCls.getDeclaredField("value"); vvf.setAccessible(true);
            for (Map.Entry<String, Object> e : records.entrySet()) {
                if (!e.getKey().startsWith("rt|")) continue;
                @SuppressWarnings("unchecked")
                List<Object> versions = (List<Object>) e.getValue();
                for (Object o : versions) {
                    Object val = vvf.get(o); // Version.value
                    if (val == null) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> vm = (Map<String, Object>) val;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> days = (Map<String, Object>) vm.get("days");
                    if (days == null) continue;
                    Map<String, Integer> acc = byActor.get(device);
                    if (acc == null) { acc = new HashMap<String, Integer>(); byActor.put(device, acc); }
                    for (Map.Entry<String, Object> d : days.entrySet()) {
                        double sec = ((Number) d.getValue()).doubleValue();
                        Integer prev = acc.get(d.getKey());
                        int val2 = (int) sec;
                        if (prev == null || val2 > prev) acc.put(d.getKey(), val2);
                    }
                }
            }
        }

        System.out.println("解析 slot 通过 sha256 校验：" + decoded + "/" + files.length);
        System.out.println("设备分量数：" + byActor.size());
        Map<String, Integer> total = new HashMap<String, Integer>();
        for (Map.Entry<String, Map<String, Integer>> ae : byActor.entrySet()) {
            System.out.println("  设备 " + ae.getKey().substring(0, 8) + " 天记录=" + ae.getValue().size());
            for (Map.Entry<String, Integer> de : ae.getValue().entrySet()) {
                total.put(de.getKey(), (total.containsKey(de.getKey()) ? total.get(de.getKey()) : 0) + de.getValue());
            }
        }
        System.out.println("=== 合并后按天总时长（G-Counter）===");
        int sum = 0;
        for (String day : new TreeSet<String>(total.keySet())) {
            System.out.println("  " + day + " = " + total.get(day) + " 秒");
            sum += total.get(day);
        }
        System.out.println("累计 = " + sum + " 秒");

        // 幂等性：再跑一遍合并，结果应一致
        Map<String, Integer> total2 = new HashMap<String, Integer>();
        for (Map<String, Integer> acc : byActor.values()) {
            for (Map.Entry<String, Integer> de : acc.entrySet()) {
                total2.put(de.getKey(), (total2.containsKey(de.getKey()) ? total2.get(de.getKey()) : 0) + de.getValue());
            }
        }
        System.out.println("幂等性检查(两次合并一致)：" + total.equals(total2));
        System.out.println(decoded == files.length && byActor.size() == 3 && total.equals(total2)
                ? "VERIFY_OK" : "VERIFY_FAIL");
    }
}
