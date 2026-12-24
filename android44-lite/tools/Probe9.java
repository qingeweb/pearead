package com.pearead.lite;
public class Probe9 {
    public static void main(String[] args) throws Exception {
        FanqieCore.Feed f = FanqieCore.homeTab(2, 0, "", 0);
        System.out.println("page0 books=" + f.books.size() + " sid=" + f.sessionId + " next=" + f.nextOffset);
        String sid = f.sessionId, off = f.nextOffset;
        for (int i = 1; i <= 6; i++) {
            if (off.length() == 0) { System.out.println("exhausted at " + i); break; }
            try {
                FanqieCore.Feed g = FanqieCore.homeTab(2, Integer.parseInt(off), sid, 0);
                System.out.println("page" + i + " off=" + off + " books=" + g.books.size() + " next=" + g.nextOffset + " first=" + (g.books.isEmpty() ? "" : g.books.get(0).title));
                if (g.nextOffset.equals(off)) { System.out.println("offset stuck"); break; }
                sid = g.sessionId.length() > 0 ? g.sessionId : sid;
                off = g.nextOffset;
            } catch (Exception e) { System.out.println("page" + i + " ERR " + e); break; }
        }
    }
}
