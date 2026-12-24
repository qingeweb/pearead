import com.pearead.lite.*;
import java.lang.reflect.*;
import java.net.URLEncoder;
import java.util.*;

/** 临时探针：打印番茄搜索结果原始字段键，确认是否有连载状态字段。 */
public class RawKeyProbe {
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Class<?> api = Class.forName("com.pearead.lite.FanqieApi");
        Method m = api.getDeclaredMethod("gorgonJson", String.class, String.class);
        m.setAccessible(true);
        String kw = args.length > 0 ? args[0] : "重生药王";
        Object root = m.invoke(null, "search/search", "q=" + URLEncoder.encode(kw, "UTF-8") + "&offset=0&search_id=");
        if (root == null) return;
        Object data = ((java.util.Map<?, ?>) root).get("data");
        if (data instanceof java.util.Map) {
            Object books = ((java.util.Map<?, ?>) data).get("search_result");
            if (books instanceof java.util.List && !((java.util.List<?>) books).isEmpty()) {
                Object first = ((java.util.List<?>) books).get(0);
                if (first instanceof java.util.Map) {
                    java.util.Map<?, ?> bm = (java.util.Map<?, ?>) first;
                    Object bd = bm.get("book_data");
                    System.out.println("book_data exists=" + (bd != null));
                    if (bd instanceof java.util.Map) {
                        System.out.println("book_data.creation_status=" + ((java.util.Map<?, ?>) bd).get("creation_status"));
                        System.out.println("book_data.keySample=" + ((java.util.Map<?, ?>) bd).keySet().toString().substring(0, Math.min(300, ((java.util.Map<?, ?>) bd).keySet().toString().length())));
                    }
                    java.util.List<String> keys = new java.util.ArrayList<String>();
                    for (Object k : bm.keySet()) keys.add(String.valueOf(k));
                    java.util.Collections.sort(keys);
                    for (String k : keys) {
                        if (!k.toLowerCase().matches(".*(status|creation|finish|serial|complete|word_number|chapter|book_id|title).*")) continue;
                        Object v = bm.get(k);
                        String s = String.valueOf(v);
                        if (s.length() > 160) s = s.substring(0, 160) + "...";
                        System.out.println(k + " (" + (v == null ? "null" : v.getClass().getSimpleName()) + ") = " + s);
                    }
                }
            }
        }
    }
}
