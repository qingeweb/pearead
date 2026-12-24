package com.pearead.lite;
import java.util.LinkedHashMap;
import java.util.Map;
public class Probe7 {
    public static void main(String[] args) throws Exception {
        FanqieCore.Feed af = FanqieCore.homeTab(5, 0, "", 4);
        for (int i = 0; i < Math.min(12, af.books.size()); i++) {
            FanqieApi.Book b = af.books.get(i);
            Map<String, String> ex = new LinkedHashMap<String, String>();
            ex.put("book_id", b.id);
            Map<String, Object> r = FanqieCore.getJson("reading/bookapi/audio/toneinfo/", ex, 10000);
            Map<String, Object> d = LiteJson.asObject(r.get("data"));
            Object at = d == null ? null : d.get("audio_tones");
            Object tt = d == null ? null : d.get("tts_tones");
            Object gt = d == null ? null : d.get("req_book_genre_type");
            System.out.println("[" + i + "] " + b.id + " " + b.title + " genreType=" + gt
                + " audioTones=" + (at == null ? 0 : LiteJson.asArray(at).size())
                + " ttsTones=" + (tt == null ? 0 : LiteJson.asArray(tt).size()));
            if (at != null && !LiteJson.asArray(at).isEmpty()) {
                System.out.println("   audio_tones=" + String.valueOf(at).substring(0, Math.min(400, String.valueOf(at).length())));
            }
        }
    }
}
