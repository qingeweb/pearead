import java.lang.reflect.*;

/** 反射调用 FanqieApi.gorgonJson 抓取官方首页原始响应，用于分析榜单/推荐 cell 结构。 */
public class DumpHome {
    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
        Method g = api.getDeclaredMethod("gorgonJson", String.class, String.class);
        g.setAccessible(true);
        String path = args.length > 0 ? args[0] : "bookstore/homepage";
        String params = args.length > 1 ? args[1] : "";
        Object root = g.invoke(null, path, params);
        if (root == null) { System.out.println("NULL RESPONSE"); return; }
        // 用 FanqieApi.syncJson 重新序列化（若不可用则用 LiteJson）
        Class<?> crdt = Class.forName("com.pearead.lite.Crdt");
        Method sj = crdt.getDeclaredMethod("syncJson", Object.class);
        sj.setAccessible(true);
        String json = (String) sj.invoke(null, root);
        System.out.println("LEN=" + json.length());
        java.io.FileOutputStream fos = new java.io.FileOutputStream("home.json");
        fos.write(json.getBytes("UTF-8"));
        fos.close();
        System.out.println("SAVED home.json");
        System.out.println(json.substring(0, Math.min(json.length(), 1500)));
    }
}
