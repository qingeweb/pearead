package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 导入主程序导出的书架+进度 JSON（pearead-lite-shelf-v1.json）。
 *
 * 仅用 java.io 与内置 org 无关的 LiteJson，兼容 API 19。首次运行与每次点
 * 「导入数据」时扫描常见目录，取 exportedAt 最新的一份，按 id 覆盖合并到
 * SharedPreferences，避免重复导入旧文件把进度倒退。
 */
final class LiteShelf {
    private static final String TAG = "LiteShelf";
    private static final String SP = "pearead_lite_shelf";
    private static final String KEY_BOOKS = "books_json";
    private static final String KEY_EXPORTED_AT = "exported_at";
    private static final String K_RESIDUE_CLEANED = "test_residue_cleaned_v1";
    private static final String K_NUMERIC_CLEANED = "numeric_fanqie_cleanup_v1";
    // 一次性清理：旧版把主程序 h|book|（阅读历史）误当书架导入的番茄书
    private static final String K_HISTORY_CLEANED = "history_as_shelf_cleanup_v1";
    // v0.22：把旧版污染写回 WebDAV 的历史书从书架彻底对齐到主程序权威书架。
    private static final String K_AUTH_ALIGN = "auth_shelf_align_v1";
    private static final String FORMAT = "pearead-lite-shelf";
    static final String EXPORT_NAME = "pearead-lite-shelf-v1.json";

    private static final String[] SCAN_DIRS = {
        "/sdcard/Books",
        "/sdcard/Download",
        "/sdcard/pearead",
        Environment.getExternalStorageDirectory().getAbsolutePath(),
    };

    static final class Book {
        String id = "";
        String title = "";
        String author = "";
        String kind = "book";
        String file = "";          // 原书文件名，用于匹配本机 TXT
        String cover = "";         // 封面 URL（主程序 s|book|/h|book| 的 cover 字段）
        String chapterTitle = "";  // 当前章节标题，用于全文定位
        int chapter = -1;
        int chapterCount = -1;
        double progress = -1;
        long textOffset = -1;      // 章内文字偏移（跨设备精确定位，与主程序 textOffset 对齐）
        String chapterId = "";     // 主程序 restore() 要求 chapterId 匹配，否则强制回到章首
        int positionVersion = 2;   // 与主程序 ReaderChapterLayout positionVersion=2 同语义
        long time = 0;
    }

    private final SharedPreferences sp;
    private final List<Book> books = new ArrayList<Book>();
    private long importedAt = 0;

    LiteShelf(Context c) {
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        load();
    }

    List<Book> books() {
        return Collections.unmodifiableList(books);
    }

    /** 从书架移除条目；本机 TXT 文件本身不删除。 */
    void remove(String id) {
        Book target = null;
        for (Book b : books) if (b.id.equals(id)) { target = b; break; }
        if (target != null) { books.remove(target); save(); }
    }

    /**
     * 一次性清理开发期测试残留：测试书源(192.168.1.33 / JS Test Book)、
     * 以及 bug 产生的 legado:fanqie: 错误双前缀条目。只执行一次，不碰真实书。
     */
    void cleanupTestResidue() {
        // 启动优化：两道清理都有一次性标记，已完成后不再遍历/同步写 SP。
        // 以前每次启动都 commit() 一次，低配机磁盘同步会明显拖慢冷启动。
        if (!sp.getBoolean(K_RESIDUE_CLEANED, false)) {
            boolean changed = false;
            java.util.Iterator<Book> it = books.iterator();
            while (it.hasNext()) {
                Book b = it.next();
                if (isResidue(b)) { it.remove(); changed = true; }
            }
            if (changed) save();
            sp.edit().putBoolean(K_RESIDUE_CLEANED, true).apply();
        }
        // 一次性清理旧版本 bug 生成的「纯数字 id 番茄书」副本：这些书应由 OnlineLibrary
        // 的 fanqie: 条目表示，留在 LiteShelf 会导致书架重复显示（400+ 本的根因残留）。
        if (!sp.getBoolean(K_NUMERIC_CLEANED, false)) {
            java.util.Iterator<Book> it2 = books.iterator();
            boolean changed2 = false;
            while (it2.hasNext()) {
                Book b = it2.next();
                if (b != null && isNumericId(b.id)) { it2.remove(); changed2 = true; }
            }
            if (changed2) save();
            sp.edit().putBoolean(K_NUMERIC_CLEANED, true).apply();
        }
    }

    /**
     * 一次性清理旧版把主程序「阅读历史」误当书架导入的番茄书。
     * staleIds 为「仅在 h|book|、从未在 s|book|」的番茄 id（纯数字），只删这些，
     * 不碰用户在lite版本地加的书。只执行一次。
     */
    void cleanupHistoryAsShelf(java.util.Set<String> staleIds) {
        if (sp.getBoolean(K_HISTORY_CLEANED, false)) return;
        java.util.Iterator<Book> it = books.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            Book b = it.next();
            if (b == null || b.id == null) continue;
            if (!b.id.startsWith("fanqie:")) continue;
            String num = b.id.substring(7);
            if (staleIds.contains(num)) { it.remove(); changed = true; }
        }
        if (changed) save();
        sp.edit().putBoolean(K_HISTORY_CLEANED, true).commit();
        Log.i(TAG, "清理误导入历史书 " + staleIds.size() + " 个 id，剩余 " + books.size() + " 本");
    }

    boolean historyCleanupDone() { return sp.getBoolean(K_HISTORY_CLEANED, false); }

    /**
     * v0.22 一次性：把书架对齐到主程序权威集合。
     * keepNumericIds 为修复后云端 s|book| 的纯数字 id（权威62本）。
     * 删除所有 fanqie:<数字> 且数字不在集合里的书（即旧版污染写回的历史书）。
     * 只执行一次，且要求 keep 集合非空，避免异常时空集合清空书架。
     */
    void alignToAuthoritative(java.util.Set<String> keepNumericIds) {
        if (sp.getBoolean(K_AUTH_ALIGN, false)) return;
        if (keepNumericIds == null || keepNumericIds.isEmpty()) return;
        java.util.Iterator<Book> it = books.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            Book b = it.next();
            if (b == null || b.id == null || !b.id.startsWith("fanqie:")) continue;
            String num = b.id.substring(7);
            if (!keepNumericIds.contains(num)) { it.remove(); changed = true; }
        }
        if (changed) save();
        sp.edit().putBoolean(K_AUTH_ALIGN, true).commit();
        Log.i(TAG, "对齐权威书架，删除非权威番茄书，剩余 " + books.size() + " 本");
    }

    /**
     * 常驻自动清理（每次同步调用，无一次性标记）：删除所有 fanqie:<数字> 且数字
     * 不在主程序权威 s|book| 里的书。本地 TXT / legado 书不参与，绝不误删。
     * 返回删除数量。keepNumericIds 必须非空（由 SyncService 数量守卫保证）。
     */
    int pruneToAuthoritative(java.util.Set<String> keepNumericIds) {
        return pruneToAuthoritative(keepNumericIds, null);
    }

    /** 常驻自动清理：保留权威书架 + 本机用户主动加入的新书（localAdded）。 */
    int pruneToAuthoritative(java.util.Set<String> keepNumericIds,
                             java.util.Set<String> localAdded) {
        if (keepNumericIds == null || keepNumericIds.isEmpty()) return 0;
        java.util.Iterator<Book> it = books.iterator();
        boolean changed = false;
        int removed = 0;
        while (it.hasNext()) {
            Book b = it.next();
            if (b == null || b.id == null || !b.id.startsWith("fanqie:")) continue;
            String num = b.id.substring(7);
            if (keepNumericIds.contains(num) ||
                    (localAdded != null && localAdded.contains(num))) continue;
            it.remove(); changed = true; removed++;
        }
        if (changed) save();
        return removed;
    }

    private static boolean isNumericId(String id) {
        if (id == null || id.length() == 0) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** 判定开发期测试残留（测试书源 / 测试书 / bug 产生的双前缀）。 */
    private static boolean isResidue(Book b) {
        if (b == null) return false;
        String id = b.id == null ? "" : b.id;
        String title = b.title == null ? "" : b.title;
        return id.contains("192.168.1.33")
                || "JS Test Book".equals(title)
                || id.startsWith("legado:fanqie:")
                || "Tester".equals(b.author);
    }

    private void load() {
        String json = sp.getString(KEY_BOOKS, "");
        importedAt = sp.getLong(KEY_EXPORTED_AT, 0);
        if (json == null || json.length() == 0) return;
        try {
            Object parsed = LiteJson.parse(json);
            List<Object> arr = LiteJson.asArray(parsed);
            if (arr == null) return;
            books.clear();
            for (Object o : arr) {
                Book b = fromJson(o);
                if (b != null && b.id.length() > 0) books.add(b);
            }
        } catch (Exception e) {
            Log.e(TAG, "load failed: " + e.getMessage());
        }
    }

    private void save() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < books.size(); i++) {
            if (i > 0) sb.append(',');
            Book b = books.get(i);
            sb.append('{')
              .append(q("id")).append(':').append(q(b.id)).append(',')
              .append(q("title")).append(':').append(q(b.title)).append(',')
              .append(q("author")).append(':').append(q(b.author)).append(',')
              .append(q("kind")).append(':').append(q(b.kind)).append(',')
              .append(q("file")).append(':').append(q(b.file)).append(',')
              .append(q("cover")).append(':').append(q(b.cover)).append(',')
              .append(q("chapterTitle")).append(':').append(q(b.chapterTitle)).append(',')
              .append(q("chapter")).append(':').append(b.chapter).append(',')
              .append(q("chapterCount")).append(':').append(b.chapterCount).append(',')
              .append(q("progress")).append(':').append(b.progress).append(',')
              .append(q("textOffset")).append(':').append(b.textOffset).append(',')
              .append(q("chapterId")).append(':').append(q(b.chapterId)).append(',')
              .append(q("positionVersion")).append(':').append(b.positionVersion).append(',')
              .append(q("time")).append(':').append(b.time)
              .append('}');
        }
        sb.append(']');
        SharedPreferences.Editor e = sp.edit();
        e.putString(KEY_BOOKS, sb.toString());
        e.putLong(KEY_EXPORTED_AT, importedAt);
        e.commit();
    }

    /** 导出书架+进度为 JSON 备份文件，返回路径；失败返回 null。 */
    String exportBackup() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"format\":").append(q(FORMAT))
              .append(",\"exportedAt\":").append(System.currentTimeMillis())
              .append(",\"books\":[");
            for (int i = 0; i < books.size(); i++) {
                if (i > 0) sb.append(',');
                Book b = books.get(i);
                sb.append('{')
                  .append(q("id")).append(':').append(q(b.id)).append(',')
                  .append(q("title")).append(':').append(q(b.title)).append(',')
                  .append(q("author")).append(':').append(q(b.author)).append(',')
                  .append(q("kind")).append(':').append(q(b.kind)).append(',')
                  .append(q("file")).append(':').append(q(b.file)).append(',')
                  .append(q("chapterTitle")).append(':').append(q(b.chapterTitle)).append(',')
                  .append(q("chapter")).append(':').append(b.chapter).append(',')
                  .append(q("chapterCount")).append(':').append(b.chapterCount).append(',')
                  .append(q("progress")).append(':').append(b.progress).append(',')
                  .append(q("textOffset")).append(':').append(b.textOffset).append(',')
                  .append(q("time")).append(':').append(b.time)
                  .append('}');
            }
            sb.append("]}");
            File dir = new File("/sdcard/Books");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, EXPORT_NAME);
            java.io.FileWriter w = new java.io.FileWriter(out);
            w.write(sb.toString());
            w.close();
            return out.getAbsolutePath();
        } catch (Exception e) {
            Log.e(TAG, "export failed: " + e.getMessage());
            return null;
        }
    }

    /** 扫描导出文件并合并；返回导入的书数（<=0 表示没有更新）。 */
    int scanAndImport() {
        File best = null;
        long bestAt = importedAt;
        for (String dir : SCAN_DIRS) {
            File d = new File(dir);
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                String name = f.getName().toLowerCase(Locale.US);
                if (!name.startsWith("pearead-lite-shelf") || !name.endsWith(".json")) continue;
                if (!f.isFile() || f.length() <= 0 || f.length() > 8 * 1024 * 1024) continue;
                long at = readExportedAt(f);
                if (at > bestAt) {
                    bestAt = at;
                    best = f;
                }
            }
        }
        if (best == null) return 0;
        List<Book> incoming = parseFile(best);
        if (incoming == null) return 0;
        for (Book b : incoming) {
            if (isResidue(b)) continue;
            int idx = indexOf(b.id);
            if (idx >= 0) books.set(idx, b);
            else books.add(b);
        }
        importedAt = bestAt;
        save();
        Log.i(TAG, "imported " + incoming.size() + " books from " + best.getAbsolutePath());
        return incoming.size();
    }

    private static long readExportedAt(File f) {
        try {
            String text = readText(f);
            Object parsed = LiteJson.parse(text);
            Map<String, Object> root = LiteJson.asObject(parsed);
            if (root == null) return 0;
            if (!FORMAT.equals(LiteJson.str(root.get("format")))) return 0;
            return (long) LiteJson.dbl(root.get("exportedAt"), 0);
        } catch (Exception e) {
            return 0;
        }
    }

    private static List<Book> parseFile(File f) {
        try {
            Object parsed = LiteJson.parse(readText(f));
            Map<String, Object> root = LiteJson.asObject(parsed);
            if (root == null || !FORMAT.equals(LiteJson.str(root.get("format")))) return null;
            List<Object> arr = LiteJson.asArray(root.get("books"));
            if (arr == null) return null;
            List<Book> out = new ArrayList<Book>();
            for (Object o : arr) {
                Book b = fromJson(o);
                if (b != null && b.id.length() > 0) out.add(b);
            }
            return out;
        } catch (Exception e) {
            Log.e(TAG, "parse " + f.getName() + " failed: " + e.getMessage());
            return null;
        }
    }

    private static Book fromJson(Object o) {
        Map<String, Object> m = LiteJson.asObject(o);
        if (m == null) return null;
        Book b = new Book();
        b.id = orEmpty(LiteJson.str(m.get("id")));
        b.title = orEmpty(LiteJson.str(m.get("title")));
        b.author = orEmpty(LiteJson.str(m.get("author")));
        b.kind = orEmpty(LiteJson.str(m.get("kind")));
        b.file = orEmpty(LiteJson.str(m.get("file")));
        b.cover = orEmpty(LiteJson.str(m.get("cover")));
        b.chapterTitle = orEmpty(LiteJson.str(m.get("chapterTitle")));
        b.chapter = LiteJson.num(m.get("chapter"), -1);
        b.chapterCount = LiteJson.num(m.get("chapterCount"), -1);
        b.progress = LiteJson.dbl(m.get("progress"), -1);
        b.textOffset = (long) LiteJson.dbl(m.get("textOffset"), -1);
        b.chapterId = orEmpty(LiteJson.str(m.get("chapterId")));
        b.positionVersion = LiteJson.num(m.get("positionVersion"), 2);
        b.time = (long) LiteJson.dbl(m.get("time"), 0);
        if (b.title.length() == 0) b.title = b.file;
        return b;
    }

    /**
     * 更新/新增在线书条目。在线书没有本地 TXT，file 留空；
     * id 形如 fanqie:<bookId>，与主程序 WebDAV 同步使用同一条记录。
     */
    void upsertOnline(String id, String title, String author, String chapterTitle,
                      int chapter, int chapterCount, double progress, long time) {
        upsertOnline(id, title, author, chapterTitle, chapter, chapterCount, progress, time, -1, null);
    }

    /** 带文字偏移、不带封面的在线书写入。 */
    void upsertOnline(String id, String title, String author, String chapterTitle,
                      int chapter, int chapterCount, double progress, long time, long textOffset) {
        upsertOnline(id, title, author, chapterTitle, chapter, chapterCount, progress, time,
                textOffset, null);
    }

    /** 批量写入开关：true 时 upsertOnline 只改内存不 save，末尾统一 save()（同步提速）。 */
    private boolean batchMode = false;
    void beginBatch() { batchMode = true; }
    void endBatch() { batchMode = false; save(); }

    /** 带封面和文字偏移的在线书写入（同步导入时把主程序 cover/textOffset 一并落库）。 */
    void upsertOnline(String id, String title, String author, String chapterTitle,
                      int chapter, int chapterCount, double progress, long time,
                      long textOffset, String cover) {
        upsertOnline(id, title, author, chapterTitle, chapter, chapterCount, progress, time,
                textOffset, cover, null, 2);
    }

    /** 同步导入/写回专用：额外带 chapterId + positionVersion，避免主程序恢复进度时回到章首。 */
    void upsertOnline(String id, String title, String author, String chapterTitle,
                      int chapter, int chapterCount, double progress, long time,
                      long textOffset, String cover, String chapterId, int positionVersion) {
        if (id == null || id.length() == 0) return;
        Book b = null;
        for (Book existing : books) {
            if (existing.id.equals(id)) { b = existing; break; }
        }
        if (b == null) {
            b = new Book();
            b.id = id;
            b.kind = "book";
            books.add(b);
        }
        if (title != null && title.length() > 0) b.title = title;
        if (author != null && author.length() > 0) b.author = author;
        if (cover != null && cover.length() > 0) b.cover = cover;
        if (chapterTitle != null && chapterTitle.length() > 0) b.chapterTitle = chapterTitle;
        if (chapter >= 0) b.chapter = chapter;
        if (chapterCount > 0) b.chapterCount = chapterCount;
        if (progress >= 0) b.progress = progress;
        if (textOffset >= 0) b.textOffset = textOffset;
        // 显式传空串表示清空旧章锚点，避免与新的 episode/textOffset 拼成跨章记录
        if (chapterId != null) b.chapterId = chapterId;
        if (positionVersion > 0) b.positionVersion = positionVersion;
        if (time > 0) b.time = time;
        if (!batchMode) save();
    }

    /** 文件名匹配（忽略大小写）；返回导入记录或 null。 */
    Book matchByFileName(String fileName) {
        if (fileName == null) return null;
        for (Book b : books) {
            if (b.file.length() > 0 && b.file.equalsIgnoreCase(fileName)) return b;
        }
        return null;
    }

    private int indexOf(String id) {
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    private static String readText(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            InputStreamReader r = new InputStreamReader(in, "UTF-8");
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } finally {
            in.close();
        }
    }

    /** 解析 WebDAV 上主程序导出的 JSON 文本；null 表示无效或格式不符。 */
    static List<Book> parseExportText(String text) {
        if (text == null || text.length() == 0) return null;
        try {
            Object parsed = LiteJson.parse(text);
            Map<String, Object> root = LiteJson.asObject(parsed);
            if (root == null || !FORMAT.equals(LiteJson.str(root.get("format")))) return null;
            List<Object> arr = LiteJson.asArray(root.get("books"));
            if (arr == null) return null;
            List<Book> out = new ArrayList<Book>();
            for (Object o : arr) {
                Book b = fromJson(o);
                if (b != null && b.id.length() > 0) out.add(b);
            }
            return out;
        } catch (Exception e) {
            Log.w(TAG, "parseExportText failed: " + e.getMessage());
            return null;
        }
    }

    /** 取导出时间（exportedAt），无效返回 0。 */
    static long exportedAtOf(String text) {
        if (text == null || text.length() == 0) return 0;
        try {
            Object parsed = LiteJson.parse(text);
            Map<String, Object> root = LiteJson.asObject(parsed);
            if (root == null || !FORMAT.equals(LiteJson.str(root.get("format")))) return 0;
            return (long) LiteJson.dbl(root.get("exportedAt"), 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /** 合并外部来源（CRDT / WebDAV 导出）的书目；返回新增或更新的数量。 */
    int mergeIncoming(List<Book> incoming, long at) {
        if (incoming == null || incoming.isEmpty()) return 0;
        int changed = 0;
        for (Book b : incoming) {
            int idx = indexOf(b.id);
            if (idx >= 0) {
                Book cur = books.get(idx);
                // 双向同步：以业务时间更晚（进度读得最靠后）的记录为准。
                // 云端更旧时不整条替换，否则本地刚翻的新页会被旧快照盖掉。
                if (b.time >= cur.time) {
                    books.set(idx, b);
                    changed++;
                } else {
                    // 云端较旧：只补书名/封面/作者等元数据，进度保持不变。
                    boolean metaChanged = false;
                    if (b.title != null && b.title.length() > 0 && !b.title.equals(cur.title)) { cur.title = b.title; metaChanged = true; }
                    if (b.cover != null && b.cover.length() > 0 && !b.cover.equals(cur.cover)) { cur.cover = b.cover; metaChanged = true; }
                    if (b.author != null && b.author.length() > 0 && !b.author.equals(cur.author)) { cur.author = b.author; metaChanged = true; }
                    if (metaChanged) changed++;
                }
            } else {
                books.add(b);
                changed++;
            }
        }
        if (at > importedAt) importedAt = at;
        save();
        return changed;
    }

    private LiteShelf() { throw new AssertionError(); }
}
