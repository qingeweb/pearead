import java.io.*;
import java.nio.charset.Charset;
import java.util.*;

/** 解析云端本机 slot，统计 s|book| / h|book| 数量，确认写回未再污染。 */
public class CloudSlotCheck {
    static String read(String p) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(p), Charset.forName("UTF-8")));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }
    public static void main(String[] args) throws Exception {
        for (String p : args) {
            String text = read(p);
            String name = new File(p).getName();
            Class<?> slotCls = Class.forName("com.pearead.lite.Crdt$Slot");
            java.lang.reflect.Method decode = slotCls.getDeclaredMethod("decode", String.class, String.class);
            decode.setAccessible(true);
            // 用规范 actor 文件名校验
            String slotName = name.startsWith("b4d3")
                    ? "b4d3f09c7cf11c6e8aac37ebaf2cf03c." + (name.contains(".a.") ? "a" : "b") + ".json"
                    : name;
            Object slot = decode.invoke(null, text, slotName);
            java.lang.reflect.Field df = slotCls.getDeclaredField("document");
            df.setAccessible(true);
            Object doc = df.get(slot);
            java.lang.reflect.Method visible = doc.getClass().getDeclaredMethod("visible");
            visible.setAccessible(true);
            Map<String, Map<String, Object>> vis =
                    (Map<String, Map<String, Object>>) visible.invoke(doc);
            int shelf = 0, hist = 0;
            Set<String> shelfIds = new HashSet<String>();
            for (String k : vis.keySet()) {
                if (k.startsWith("s|book|")) { shelf++; shelfIds.add(k.substring(7)); }
                else if (k.startsWith("h|book|")) hist++;
            }
            System.out.println(name + ": s|book|=" + shelf + ", h|book|=" + hist);
            if (shelf > 0 && shelf <= 70) {
                System.out.println("  书架 id 数=" + shelfIds.size() + "（应在 55~75 权威区间，未膨胀到120+）");
            }
        }
    }
}
