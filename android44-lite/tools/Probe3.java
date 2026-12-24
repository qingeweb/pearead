package com.pearead.lite;

import java.util.LinkedHashMap;
import java.util.Map;

/** 本地探测：验证官方漫画详情与 playinfo 在当前 Java 签名引擎下的响应。 */
public class Probe3 {
    public static void main(String[] args) throws Exception {
        FanqieCore.Feed feed = FanqieCore.homeTab(9, 0, "", 8);
        System.out.println("comic feed books=" + feed.books.size() + " sid=" + feed.sessionId + " next=" + feed.nextOffset);
        for (int i = 0; i < Math.min(3, feed.books.size()); i++) {
            FanqieApi.Book b = feed.books.get(i);
            System.out.println("book[" + i + "] id=" + b.id + " title=" + b.title + " first=" + b.firstChapterItemId);
        }
        String id = args.length > 0 ? args[0] : (feed.books.isEmpty() ? "7012225329896885255" : feed.books.get(0).id);
        System.out.println("=== comicMaterials(" + id + ") ===");
        try {
            java.util.List<String> urls = FanqieCore.comicMaterials(id);
            System.out.println("materials=" + urls.size());
            for (int i = 0; i < Math.min(3, urls.size()); i++) System.out.println("  " + urls.get(i));
        } catch (Exception e) {
            System.out.println("ERR " + e);
        }
        System.out.println("=== getJson detail/v ===");
        try {
            Map<String, String> extra = new LinkedHashMap<String, String>();
            extra.put("book_id", id);
            Map<String, Object> root = FanqieCore.getJson("reading/bookapi/detail/v", extra, 15000);
            System.out.println("keys=" + (root == null ? "null" : root.keySet()));
            if (root != null) {
                Object d = root.get("data");
                System.out.println("data=" + (d == null ? "null" : String.valueOf(d).substring(0, Math.min(400, String.valueOf(d).length()))));
            }
        } catch (Exception e) {
            System.out.println("ERR " + e);
        }
        System.out.println("=== directory(" + id + ") ===");
        try {
            java.util.List<FanqieApi.Chapter> chs = FanqieCore.directory(id);
            System.out.println("chapters=" + chs.size());
            for (int i = 0; i < Math.min(3, chs.size()); i++) System.out.println("  " + chs.get(i).id + " " + chs.get(i).title);
        } catch (Exception e) {
            System.out.println("ERR " + e);
        }
        System.out.println("=== audio feed ===");
        try {
            FanqieCore.Feed af = FanqieCore.homeTab(5, 0, "", 4);
            System.out.println("audio books=" + af.books.size());
            for (int i = 0; i < Math.min(3, af.books.size()); i++) {
                FanqieApi.Book b = af.books.get(i);
                System.out.println("audio[" + i + "] id=" + b.id + " title=" + b.title + " first=" + b.firstChapterItemId);
            }
            if (!af.books.isEmpty()) {
                FanqieApi.Book b = af.books.get(0);
                String[] tones = {"1", "99", "2", "0"};
                for (String tone : tones) {
                    try {
                        FanqieCore.AudioStream st = FanqieCore.audioPlayinfo(b.id, b.firstChapterItemId, tone);
                        System.out.println("tone=" + tone + " enc=" + st.encrypted + " key=" + st.keyHex + " url=" + st.url.substring(0, Math.min(120, st.url.length())));
                    } catch (Exception e) {
                        System.out.println("tone=" + tone + " ERR " + e);
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("ERR " + e);
        }
    }
}
