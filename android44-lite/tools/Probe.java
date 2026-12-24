package com.pearead.lite;

import java.lang.reflect.Method;
import java.util.Map;

/** 本地探测工具：不打包进 APK，仅用于验证 FanqieApi 现有签名链路。 */
public class Probe {
    static String trunc(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "...(" + s.length() + ")";
    }

    public static void main(String[] args) throws Exception {
        Method g = FanqieApi.class.getDeclaredMethod("gorgonJson", String.class, String.class);
        g.setAccessible(true);
        String[] paths = args.length > 0 ? args : new String[]{
                "bookmall/tab|tab_type=9&offset=0&count=20",
                "bookmall/tab|tab_type=5&offset=0&count=20",
                "directory/all_items|book_id=7012225329896885255",
        };
        for (String spec : paths) {
            int p = spec.indexOf('|');
            String path = p < 0 ? spec : spec.substring(0, p);
            String params = p < 0 ? "" : spec.substring(p + 1);
            try {
                long t0 = System.currentTimeMillis();
                Object o = g.invoke(null, path, params);
                Map<String, Object> m = (Map<String, Object>) o;
                System.out.println("=== " + path + "?" + params + " (" + (System.currentTimeMillis() - t0) + "ms)");
                System.out.println(trunc(m == null ? "NULL" : String.valueOf(m), 1400));
            } catch (Exception e) {
                Throwable c = e.getCause() != null ? e.getCause() : e;
                System.out.println("=== " + path + "?" + params + " ERR " + c);
                c.printStackTrace(System.out);
            }
        }
    }
}
