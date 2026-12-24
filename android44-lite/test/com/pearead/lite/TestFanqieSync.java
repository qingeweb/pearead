package com.pearead.lite;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JVM 单测：番茄书进度 WebDAV 双向同步的 id 映射与解析。
 * 主程序番茄书 CRDT key = s|book|<纯数字bookId> / h|book|<纯数字bookId>；
 * 精简版内部 id = fanqie:<纯数字bookId>。
 */
public final class TestFanqieSync {
    static void check(boolean ok, String msg) {
        System.out.println((ok ? "PASS " : "FAIL ") + msg);
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        String numId = "6594705115637091336";

        // 1) 内部 id → 宿主 bookId
        check(numId.equals(SyncService.toHostBookId("fanqie:" + numId)),
                "fanqie:<数字> → 纯数字 bookId");
        check(SyncService.toHostBookId("legado:xxx") == null,
                "legado 书不同步到主程序 CRDT");
        check("local_123_abc".equals(SyncService.toHostBookId("local_123_abc")),
                "本地书 id 原样保留");

        // 2) 模拟主程序 CRDT visible 记录，解析番茄进度
        Map<String, Map<String, Object>> visible = new HashMap<String, Map<String, Object>>();
        Map<String, Object> shelf = new HashMap<String, Object>();
        shelf.put("id", numId);
        shelf.put("kind", "book");
        shelf.put("title", "极品狂医");
        shelf.put("author", "玉面浮屠");
        shelf.put("source", "fanqie");
        visible.put("s|book|" + numId, shelf);

        Map<String, Object> hist = new HashMap<String, Object>();
        hist.put("id", numId);
        hist.put("kind", "book");
        hist.put("episode", 100);
        hist.put("chapterCount", 3849);
        hist.put("chapterTitle", "第101章 测试");
        hist.put("progress", 101.0 / 3849);
        hist.put("time", 1797568896543L);
        visible.put("h|book|" + numId, hist);

        List<LiteShelf.Book> books = SyncService.booksFromVisible(visible);
        check(books.size() == 1, "解析出 1 本番茄书");
        LiteShelf.Book b = books.get(0);
        check(numId.equals(b.id), "番茄书 id=纯数字 bookId");
        check("极品狂医".equals(b.title), "书名正确");
        check(b.chapter == 100, "章节进度 episode=100");
        check(b.chapterCount == 3849, "总章数=3849");
        check(Math.abs(b.progress - 101.0 / 3849) < 1e-9, "progress 正确");
        check("第101章 测试".equals(b.chapterTitle), "章节标题正确");

        // 3) 导出方向：映射后 key 与主程序一致
        String hostId = SyncService.toHostBookId("fanqie:" + numId);
        check(("s|book|" + hostId).equals("s|book|" + numId),
                "导出 key = s|book|<纯数字> 与主程序一致");

        System.out.println("=== ALL PASS ===");
    }
}
