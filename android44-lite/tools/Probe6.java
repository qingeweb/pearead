package com.pearead.lite;
import java.util.LinkedHashMap;
import java.util.Map;
public class Probe6 {
    public static void main(String[] args) throws Exception {
        String bid = args.length > 0 ? args[0] : "7639662469333388313";
        String[] paths = {
            "reading/bookapi/audio/toneinfo/",
            "reading/bookapi/audio/toneinfo/v",
            "reading/bookapi/audio/detail/is_local_book",
            "reading/bookapi/audio/detail/",
            "reading/bookapi/audio/tone_info/v",
            "reading/reader/audio/toneinfo/",
            "reading/reader/audio/toneinfo/v",
            "reading/bookapi/audio/detail/v",
            "reading/reader/audio/detail/",
        };
        for (String p : paths) {
            try {
                Map<String, String> ex = new LinkedHashMap<String, String>();
                ex.put("book_id", bid);
                Map<String, Object> r = FanqieCore.getJson(p, ex, 8000);
                System.out.println("PATH " + p + " -> " + String.valueOf(r).substring(0, Math.min(400, String.valueOf(r).length())));
            } catch (Exception e) {
                System.out.println("PATH " + p + " ERR " + e.getMessage());
            }
        }
    }
}
