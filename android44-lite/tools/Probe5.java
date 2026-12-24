package com.pearead.lite;

import java.util.LinkedHashMap;
import java.util.Map;

/** 探测听书频道 tab_index 与有声书 genre。 */
public class Probe5 {
    public static void main(String[] args) throws Exception {
        for (int ti = 0; ti <= 8; ti++) {
            try {
                Map<String, String> ex = new LinkedHashMap<String, String>();
                ex.put("tab_type", "5");
                ex.put("tab_index", String.valueOf(ti));
                ex.put("last_tab_index", "0");
                ex.put("offset", "0");
                Map<String, Object> root = FanqieCore.getJson("reading/bookapi/bookmall/tab/v", ex, 12000);
                Map<String, Object> data = LiteJson.asObject(root.get("data"));
                System.out.println("tab_index=" + ti + " code=" + root.get("code") + " dataKeys=" + (data == null ? "null" : data.keySet()));
                if (data != null) {
                    System.out.println("  " + String.valueOf(data).substring(0, Math.min(600, String.valueOf(data).length())));
                }
            } catch (Exception e) {
                System.out.println("tab_index=" + ti + " ERR " + e);
            }
        }
    }
}
