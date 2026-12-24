package com.pearead.lite;

import java.util.LinkedHashMap;
import java.util.Map;

/** 本地探测：真人讲书（有声书）playinfo 与音色接口。 */
public class Probe4 {
    public static void main(String[] args) throws Exception {
        FanqieCore.Feed af = FanqieCore.homeTab(5, 0, "", 4);
        System.out.println("audio books=" + af.books.size());
        FanqieApi.Book b = af.books.get(0);
        System.out.println("book=" + b.id + " " + b.title + " genre=" + b.genre + " first=" + b.firstChapterItemId);
        Map<String, Object> d = FanqieCore.getJson("reading/bookapi/detail/v",
                new LinkedHashMap<String, String>() {{ put("book_id", b.id); }}, 15000);
        Map<String, Object> data = LiteJson.asObject(d.get("data"));
        if (data != null) {
            for (String k : new String[]{"book_type", "comic_book_type", "genre", "audio_thumb_uri", "tts_distribution", "relate_novel_bookid", "author_name", "first_chapter_item_id", "abook_id"}) {
                System.out.println("  " + k + "=" + data.get(k));
            }
        }
        String[] paths = {
                "reading/reader/audio/tone/v",
                "reading/reader/audio/tones/v",
                "reading/bookapi/audio/tone/v",
                "reading/reader/audio/tone_info/",
                "reading/reader/audio/playlist/",
        };
        for (String p : paths) {
            try {
                Map<String, String> ex = new LinkedHashMap<String, String>();
                ex.put("book_id", b.id);
                Map<String, Object> r = FanqieCore.getJson(p, ex, 8000);
                System.out.println("PATH " + p + " -> " + String.valueOf(r).substring(0, Math.min(300, String.valueOf(r).length())));
            } catch (Exception e) {
                System.out.println("PATH " + p + " ERR " + e);
            }
        }
        // 尝试 genre 参数变化
        for (String genre : new String[]{"1", "0", "4"}) {
            Map<String, String> ex = new LinkedHashMap<String, String>();
            ex.put("book_id", b.id);
            ex.put("item_ids", b.firstChapterItemId);
            ex.put("tone_id", "0");
            ex.put("req_type", "0");
            ex.put("is_local_book", "false");
            ex.put("genre", genre);
            try {
                Map<String, Object> r = FanqieCore.getJson("reading/reader/audio/playinfo/", ex, 12000);
                System.out.println("genre=" + genre + " -> " + String.valueOf(r).substring(0, Math.min(260, String.valueOf(r).length())));
            } catch (Exception e) {
                System.out.println("genre=" + genre + " ERR " + e);
            }
        }
    }
}
