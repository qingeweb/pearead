package com.pearead.lite;
import java.util.LinkedHashMap;
import java.util.Map;
public class Probe8 {
    public static void main(String[] args) throws Exception {
        String abook = args.length > 0 ? args[0] : "7667511491595127870";
        System.out.println("=== directory(" + abook + ") ===");
        java.util.List<FanqieApi.Chapter> chs = FanqieCore.directory(abook);
        System.out.println("chapters=" + chs.size());
        for (int i = 0; i < Math.min(3, chs.size()); i++) System.out.println("  " + chs.get(i).id + " " + chs.get(i).title);
        if (chs.isEmpty()) return;
        for (String tone : new String[]{"0", "1", "2"}) {
            try {
                FanqieCore.AudioStream st = FanqieCore.audioPlayinfo(abook, chs.get(0).id, tone);
                System.out.println("tone=" + tone + " enc=" + st.encrypted + " key=" + st.keyHex
                    + " url=" + st.url.substring(0, Math.min(160, st.url.length())));
            } catch (Exception e) { System.out.println("tone=" + tone + " ERR " + e); }
        }
    }
}
