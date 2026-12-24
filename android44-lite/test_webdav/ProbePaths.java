import java.lang.reflect.*;

/** 批量探测番茄官方榜单/推荐接口路径，看哪个返回有效数据。 */
public class ProbePaths {
    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
        Method g = api.getDeclaredMethod("gorgonJson", String.class, String.class);
        g.setAccessible(true);
        String[][] tests = {
            {"bookstore/rank", ""},
            {"bookstore/rank_list", ""},
            {"rank/list", ""},
            {"bookmall/rank", ""},
            {"book/rank", ""},
            {"bookstore/homepage", "tab_type=2&offset=0"},
            {"bookmall/homepage", "tab_type=2&offset=0"},
            {"recommend/homepage", ""},
            {"bookstore/rank/list", ""},
            {"bookstore/hot_rank", ""},
        };
        for (String[] t : tests) {
            try {
                Object root = g.invoke(null, t[0], t[1]);
                if (root == null) { System.out.println(t[0] + " -> NULL"); continue; }
                java.util.Map<?,?> m = (java.util.Map<?,?>) root;
                Object code = m.get("code");
                Object d = m.get("data");
                String dn = d == null ? "null" : (d instanceof java.util.List ? "list["+((java.util.List)d).size()+"]" : d.getClass().getSimpleName());
                System.out.println(t[0] + " -> code=" + code + " data=" + dn);
            } catch (Exception e) {
                Throwable c = e.getCause() == null ? e : e.getCause();
                String msg = c.getMessage() == null ? "" : c.getMessage();
                System.out.println(t[0] + " -> ERR " + msg.substring(0, Math.min(80, msg.length())));
            }
        }
    }
}
