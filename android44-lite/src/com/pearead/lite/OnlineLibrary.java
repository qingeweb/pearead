package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 在线书库：书名/章节目录/逐章正文缓存/阅读进度。
 *
 * 设计目标：
 *  - 在线阅读：正文按章拉取，读过的章节落盘缓存，下次离线可读；
 *  - 下载缓存：显式批量缓存若干章，并可导出合并 TXT（兼容旧的“下载 txt”习惯）；
 *  - 进度互通：同时写入 LiteShelf，走与主程序相同的 WebDAV CRDT 规则同步。
 *
 * 所有存储只用 java.io / SharedPreferences，兼容 Android 4.4 / API19。
 */
final class OnlineLibrary {
    private static final String TAG = "OnlineLibrary";
    private static final String SP = "pearead_lite_online";
    private static final String KEY_BOOKS = "books_v1";

    static final String SOURCE_FANQIE = "fanqie";
    static final String SOURCE_LEGADO = "legado:";
    private static final String K_HISTORY_CLEANED = "history_as_shelf_cleanup_v1";
    private static final String K_AUTH_ALIGN = "auth_shelf_align_v1";

    static final class OnlineBook {
        String id = "";
        String bookId = "";
        String title = "";
        String author = "";
        String source = "";
        String description = "";
        String cover = "";
        int chapterTotal = -1;
        int chapterIndex = 0;
        int pageIndex = 0;
        long textOffset = -1;      // 章内文字偏移，跨设备精确定位
        String currentChapterId = "";
        String currentChapterTitle = "";
        int positionVersion = 2;   // 与主程序 ReaderChapterLayout 对齐
        boolean inShelf = true;    // false = 仅试读/阅读过，未手动加入书架
        long addedAt = 0;
        long updatedAt = 0;
    }

    interface ProgressCallback {
        void onProgress(int done, int total);
    }

    private final Context ctx;
    private final SharedPreferences sp;
    private FallbackSource fallback;
    private final File root;
    private final File chapterDir;
    private final File cacheDir;
    private final List<OnlineBook> books = new ArrayList<OnlineBook>();

    OnlineLibrary(Context c) {
        ctx = c;
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        File sd = Environment.getExternalStorageDirectory();
        root = new File(sd, "Books/.pearead_lite");
        chapterDir = new File(root, "chapters");
        cacheDir = new File(root, "cache");
        if (!root.exists()) root.mkdirs();
        if (!chapterDir.exists()) chapterDir.mkdirs();
        if (!cacheDir.exists()) cacheDir.mkdirs();
        load();
    }

    /** 一次性清理开发期测试残留（测试书源 / 测试书）。 */
    void cleanupTestResidue() {
        java.util.Iterator<OnlineBook> it = books.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            OnlineBook b = it.next();
            boolean test = (b.id != null && b.id.contains("192.168.1.33"))
                    || "JS Test Book".equals(b.title)
                    || (b.id != null && b.id.startsWith("legado:fanqie:"));
            if (test) { it.remove(); changed = true; }
        }
        if (changed) save();
    }

    /**
     * 一次性清理旧版把主程序阅读历史误导入的番茄在线书。
     * staleIds 为「仅在 h|book|、从未在 s|book|」的番茄 id，只删这些。
     * 由 SyncService 与 LiteShelf 的同名清理同步触发，用独立 SP 标记只跑一次。
     */
    void cleanupHistoryAsShelf(java.util.Set<String> staleIds) {
        if (sp.getBoolean(K_HISTORY_CLEANED, false)) return;
        java.util.Iterator<OnlineBook> it = books.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            OnlineBook b = it.next();
            if (b == null || !SOURCE_FANQIE.equals(b.source)) continue;
            if (b.bookId != null && staleIds.contains(b.bookId)) { it.remove(); changed = true; }
        }
        if (changed) save();
        sp.edit().putBoolean(K_HISTORY_CLEANED, true).commit();
        Log.i(TAG, "清理误导入历史在线书 " + staleIds.size() + " 个 id，剩余 " + books.size() + " 本");
    }

    /** v0.22 一次性：把在线书对齐到主程序权威番茄 id 集合，删除非权威的番茄在线书。 */
    void alignToAuthoritative(java.util.Set<String> keepNumericIds) {
        if (sp.getBoolean(K_AUTH_ALIGN, false)) return;
        if (keepNumericIds == null || keepNumericIds.isEmpty()) return;
        java.util.Iterator<OnlineBook> it = books.iterator();
        boolean changed = false;
        while (it.hasNext()) {
            OnlineBook b = it.next();
            if (b == null || !SOURCE_FANQIE.equals(b.source)) continue;
            if (b.bookId == null || !keepNumericIds.contains(b.bookId)) { it.remove(); changed = true; }
        }
        if (changed) save();
        sp.edit().putBoolean(K_AUTH_ALIGN, true).commit();
        Log.i(TAG, "对齐权威在线书架，剩余 " + books.size() + " 本");
    }

    /** 常驻自动清理（每次同步调用，无一次性标记）：删除所有非权威番茄在线书。
     *  本地 legado 书不参与。返回删除数量。 */
    int pruneToAuthoritative(java.util.Set<String> keepNumericIds) {
        return pruneToAuthoritative(keepNumericIds, null);
    }

    /** 常驻自动清理：权威书架 + 2 小时新书窗口 + 本机主动加入的新书都保留。 */
    int pruneToAuthoritative(java.util.Set<String> keepNumericIds,
                             java.util.Set<String> localAdded) {
        if (keepNumericIds == null || keepNumericIds.isEmpty()) return 0;
        // 本机 2 小时内从书城/出版频道新加的书先保留，避免被紧接着的常驻同步
        // 当成「非权威」秒删；超过窗口仍未进入主程序权威书架的再收敛清理。
        long freshCutoff = System.currentTimeMillis() - 2 * 60 * 60 * 1000L;
        java.util.Iterator<OnlineBook> it = books.iterator();
        boolean changed = false;
        int removed = 0;
        while (it.hasNext()) {
            OnlineBook b = it.next();
            if (b == null || !SOURCE_FANQIE.equals(b.source)) continue;
            if (!b.inShelf) continue; // 仅阅读未入架的书不参与书架权威清理
            // 2 小时新书窗口只保护本机主动加入的书（local_added_v1）；
            // 由同步从旧云端快照导回、但云端权威已删除的书必须立即收敛，
            // 否则删除后会在lite版书架残留一本幽灵书直到窗口过期。
            boolean freshLocal = b.addedAt > freshCutoff
                    && b.bookId != null && localAdded != null && localAdded.contains(b.bookId);
            if (freshLocal) continue;
            if (b.bookId != null && keepNumericIds.contains(b.bookId)) continue;
            if (b.bookId != null && localAdded != null && localAdded.contains(b.bookId)) continue;
            it.remove(); changed = true; removed++;
        }
        if (changed) save();
        return removed;
    }

    List<OnlineBook> books() {
        List<OnlineBook> copy = new ArrayList<OnlineBook>(books);
        Collections.sort(copy, new Comparator<OnlineBook>() {
            @Override public int compare(OnlineBook a, OnlineBook b) {
                long x = a.updatedAt > 0 ? a.updatedAt : a.addedAt;
                long y = b.updatedAt > 0 ? b.updatedAt : b.addedAt;
                return y > x ? 1 : (y < x ? -1 : a.title.compareTo(b.title));
            }
        });
        return copy;
    }

    OnlineBook get(String id) {
        if (id == null) return null;
        for (OnlineBook b : books) if (b.id.equals(id)) return b;
        return null;
    }

    /** 从磁盘重新载入在线书（详情页/书城/同步服务在别的实例落盘后，书架即时可见）。 */
    void reload() { load(); }

    private void load() {
        String json = sp.getString(KEY_BOOKS, "");
        if (json == null || json.length() == 0) return;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(json));
            if (arr == null) return;
            books.clear();
            for (Object o : arr) {
                OnlineBook b = fromJson(o);
                if (b != null && b.id.length() > 0) books.add(b);
            }
        } catch (Exception e) {
            Log.w(TAG, "load failed: " + e.getMessage());
        }
    }

    private void save() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < books.size(); i++) {
            if (i > 0) sb.append(',');
            OnlineBook b = books.get(i);
            sb.append('{')
              .append("\"id\":").append(q(b.id)).append(',')
              .append("\"bookId\":").append(q(b.bookId)).append(',')
              .append("\"title\":").append(q(b.title)).append(',')
              .append("\"author\":").append(q(b.author)).append(',')
              .append("\"source\":").append(q(b.source)).append(',')
              .append("\"description\":").append(q(b.description)).append(',')
              .append("\"cover\":").append(q(b.cover)).append(',')
              .append("\"chapterTotal\":").append(b.chapterTotal).append(',')
              .append("\"chapterIndex\":").append(b.chapterIndex).append(',')
              .append("\"pageIndex\":").append(b.pageIndex).append(',')
              .append("\"textOffset\":").append(b.textOffset).append(',')
              .append("\"currentChapterId\":").append(q(b.currentChapterId)).append(',')
              .append("\"currentChapterTitle\":").append(q(b.currentChapterTitle)).append(',')
              .append("\"positionVersion\":").append(b.positionVersion).append(',')
              .append("\"inShelf\":").append(b.inShelf ? "true" : "false").append(',')
              .append("\"addedAt\":").append(b.addedAt).append(',')
              .append("\"updatedAt\":").append(b.updatedAt)
              .append('}');
        }
        sb.append(']');
        sp.edit().putString(KEY_BOOKS, sb.toString()).commit();
    }

    private static OnlineBook fromJson(Object o) {
        Map<String, Object> m = LiteJson.asObject(o);
        if (m == null) return null;
        OnlineBook b = new OnlineBook();
        b.id = s(m.get("id"));
        b.bookId = s(m.get("bookId"));
        b.title = s(m.get("title"));
        b.author = s(m.get("author"));
        b.source = s(m.get("source"));
        b.description = s(m.get("description"));
        b.cover = s(m.get("cover"));
        b.chapterTotal = LiteJson.num(m.get("chapterTotal"), -1);
        b.chapterIndex = LiteJson.num(m.get("chapterIndex"), 0);
        b.pageIndex = LiteJson.num(m.get("pageIndex"), 0);
        b.textOffset = (long) LiteJson.dbl(m.get("textOffset"), -1);
        b.currentChapterId = s(m.get("currentChapterId"));
        b.currentChapterTitle = s(m.get("currentChapterTitle"));
        b.positionVersion = LiteJson.num(m.get("positionVersion"), 2);
        Object inShelf = m.get("inShelf");
        b.inShelf = !Boolean.FALSE.equals(inShelf); // 旧数据默认在书架
        b.addedAt = (long) LiteJson.dbl(m.get("addedAt"), 0);
        b.updatedAt = (long) LiteJson.dbl(m.get("updatedAt"), 0);
        return b;
    }

    /** 加入书架（已存在则更新元数据，不覆盖进度）。 */
    OnlineBook add(NetSource.BookInfo info, String source) {
        return add(info, source, true);
    }

    /** inShelf=false 表示仅打开阅读、不默认加入书架，等用户手动点「加书架」。 */
    OnlineBook add(NetSource.BookInfo info, String source, boolean inShelf) {
        String id = source + ":" + info.id;
        OnlineBook b = get(id);
        boolean isNew = b == null;
        if (isNew) {
            b = new OnlineBook();
            b.id = id;
            b.bookId = info.id;
            b.source = source;
            b.inShelf = inShelf;
            b.addedAt = System.currentTimeMillis();
            books.add(b);
        }
        if (info.title.length() > 0) b.title = info.title;
        if (info.author.length() > 0) b.author = info.author;
        if (info.description.length() > 0) b.description = info.description;
        if (info.cover.length() > 0) b.cover = FanqieApi.portableCover(info.cover);
        if (info.chapterTotal > 0) b.chapterTotal = info.chapterTotal;
        b.updatedAt = System.currentTimeMillis();
        if (b.inShelf && SOURCE_FANQIE.equals(source)) {
            new SyncService(ctx).markLocalAdded(info.id);
        }
        save();
        if (isNew && b.inShelf) syncShelf(b);
        return b;
    }

    /** 手动「加书架 / 移出书架」，返回状态是否变化。 */
    boolean setInShelf(String id, boolean inShelf) {
        OnlineBook b = get(id);
        if (b == null || b.inShelf == inShelf) return false;
        b.inShelf = inShelf;
        b.updatedAt = System.currentTimeMillis();
        save();
        if (inShelf) {
            if (SOURCE_FANQIE.equals(b.source)) {
                new SyncService(ctx).markLocalAdded(b.bookId);
            }
            syncShelf(b);
        } else {
            new LiteShelf(ctx).remove(id);
            String host = SyncService.toHostBookId(id);
            if (host != null) SyncService.markDeleted(ctx, host);
        }
        return true;
    }

    void remove(String id) {
        OnlineBook b = get(id);
        if (b == null) return;
        books.remove(b);
        save();
        new LiteShelf(ctx).remove(id);
        String host = SyncService.toHostBookId(id);
        if (host != null) SyncService.markDeleted(ctx, host);
        deleteTree(new File(cacheDir, safe(id)));
        File cf = chapterFile(id);
        if (cf.exists()) cf.delete();
    }

    /** 加入书架：开源阅读 JS 书源在线书。 */
    OnlineBook addLegado(LegadoService.Book info) {
        return addLegado(info, true);
    }

    OnlineBook addLegado(LegadoService.Book info, boolean inShelf) {
        String id = SOURCE_LEGADO + info.sourceKey + ":" + info.url;
        OnlineBook b = get(id);
        boolean isNew = b == null;
        if (isNew) {
            b = new OnlineBook();
            b.id = id;
            b.source = SOURCE_LEGADO + info.sourceKey;
            b.inShelf = inShelf;
            b.addedAt = System.currentTimeMillis();
            books.add(b);
        }
        b.bookId = info.url;
        if (!info.name.isEmpty()) b.title = info.name;
        if (!info.author.isEmpty()) b.author = info.author;
        if (!info.intro.isEmpty()) b.description = info.intro;
        if (!info.coverUrl.isEmpty()) b.cover = info.coverUrl;
        b.updatedAt = System.currentTimeMillis();
        save();
        if (isNew && b.inShelf) syncShelf(b);
        return b;
    }

    /** 设置总章数（目录拉取成功后写回）。 */
    void setChapterTotal(String id, int total) {
        OnlineBook b = get(id);
        if (b == null || total <= 0) return;
        b.chapterTotal = total;
        b.updatedAt = System.currentTimeMillis();
        save();
    }

    /**
     * 从 WebDAV 同步导入番茄书进度。bookId 为纯数字番茄书号；
     * 不存在则创建在线书条目（无封面/目录，联网打开时补拉）。
     * 返回是否写入成功。
     */
    boolean importFanqieProgress(String bookId, String title, String chapterTitle,
                                 int chapter, int chapterCount, double progress, long time) {
        return importFanqieProgress(bookId, title, chapterTitle, chapter, chapterCount,
                progress, time, -1, null, "", 2);
    }

    boolean importFanqieProgress(String bookId, String title, String chapterTitle,
                                 int chapter, int chapterCount, double progress, long time,
                                 long textOffset, String cover) {
        return importFanqieProgress(bookId, title, chapterTitle, chapter, chapterCount,
                progress, time, textOffset, cover, "", 2);
    }

    /**
     * 从 WebDAV 同步导入番茄书进度（带封面/章内定位锚点）。
     * deferShelfSync=true 时不逐本写 LiteShelf，改由 sync() 结束统一 flushShelfSync()，
     * 避免每本书都新建 LiteShelf + 全量序列化 commit（62 本 = 62 次全量写，同步慢主因）。
     */
    boolean importFanqieProgress(String bookId, String title, String chapterTitle,
                                 int chapter, int chapterCount, double progress, long time,
                                 long textOffset, String cover, String chapterId,
                                 int positionVersion) {
        if (bookId == null || bookId.length() == 0) return false;
        String id = SOURCE_FANQIE + ":" + bookId;
        OnlineBook b = get(id);
        if (b == null) {
            b = new OnlineBook();
            b.id = id;
            b.bookId = bookId;
            b.source = SOURCE_FANQIE;
            b.addedAt = time > 0 ? time : System.currentTimeMillis();
            books.add(b);
        }
        // 主程序权威书架里已有此书：把本机「仅阅读」状态提升为在书架
        if (!b.inShelf) { b.inShelf = true; dirtyShelfSync = true; }
        // 元数据（书名/封面）任何来源都可补充，不影响阅读进度。
        if (title != null && title.length() > 0) b.title = title;
        if (cover != null && cover.length() > 0) b.cover = cover;
        if (chapterCount > 0) b.chapterTotal = chapterCount;

        // 双向同步核心：以「读得最靠后 / 业务时间更晚」的设备为准（与主程序
        // multi_device_sync_service.dart 的 syncBusinessWall + LWW 语义一致）。
        // 只有云端记录比本地更新才覆盖进度，否则保留本地刚翻的新页，等第4步
        // 写回时把本地新进度推上云端。修复前这里无条件覆盖：lite版翻页后点同步
        // 会先被云端旧进度盖掉，再把自己改旧的进度写回，表现为「回退到前一页」。
        boolean remoteWins;
        if (b.updatedAt <= 0) {
            remoteWins = true;                       // 本地无有效进度时间
        } else if (time > b.updatedAt) {
            remoteWins = true;                       // 云端业务时间更晚
        } else if (time == b.updatedAt && chapter >= 0) {
            // 同一业务时刻：章更大、或同章文字偏移更靠后者胜出
            remoteWins = chapter > b.chapterIndex ||
                    (chapter == b.chapterIndex && textOffset > b.textOffset);
        } else {
            remoteWins = false;
        }
        if (remoteWins) {
            if (chapterTitle != null && chapterTitle.length() > 0) b.currentChapterTitle = chapterTitle;
            if (chapter >= 0) b.chapterIndex = chapter;
            if (textOffset >= 0) b.textOffset = textOffset;
            if (chapterId != null && chapterId.length() > 0) b.currentChapterId = chapterId;
            b.positionVersion = positionVersion > 0 ? positionVersion : 2;
            b.updatedAt = time > 0 ? time : System.currentTimeMillis();
            dirtyShelfSync = true;
            return true;
        }
        // 本地更新：进度不动，仅确保元数据变更落盘（书名/封面补全）。
        dirtyShelfSync = true;
        return true;
    }

    // 批量导入标记：true 表示 books 有变更尚未写回 LiteShelf / SP。
    private boolean dirtyShelfSync = false;

    /** 批量导入结束后一次性落盘：OnlineLibrary SP 写一次，LiteShelf 写一次。
     *  shelf 参数非空时直接用调用方传入的实例（保证 SyncService 后续写回读到最新 cover），
     *  为空则新建（普通本地调用）。 */
    void flushImport(LiteShelf shelf) {
        if (!dirtyShelfSync) return;
        save();                 // OnlineLibrary 全量 SP 只写一次
        syncAllToShelf(shelf);  // LiteShelf 全量 SP 只写一次
        dirtyShelfSync = false;
    }

    void flushImport() { flushImport(null); }

    /** 把所有在线书一次性同步进 LiteShelf（替代逐本 syncShelf）。 */
    private void syncAllToShelf(LiteShelf shelf) {
        try {
            boolean created = shelf == null;
            if (created) shelf = new LiteShelf(ctx);
            shelf.beginBatch();
            for (OnlineBook b : books) {
                double ratio = b.chapterTotal > 0
                        ? ((double) (b.chapterIndex + 1)) / b.chapterTotal : -1;
                shelf.upsertOnline(b.id, b.title, b.author, b.currentChapterTitle,
                        b.chapterIndex, b.chapterTotal, ratio,
                        b.updatedAt > 0 ? b.updatedAt : System.currentTimeMillis(),
                        b.textOffset, b.cover, b.currentChapterId, b.positionVersion);
            }
            shelf.endBatch(); // 一次 save，替代每本 commit
        } catch (Exception e) {
            Log.w(TAG, "syncAllToShelf failed: " + e.getMessage());
        }
    }

    /** 保存阅读进度，并同步进 LiteShelf 让 WebDAV 与主程序互通。 */
    void saveProgress(String id, int chapterIndex, int pageIndex,
                      String chapterId, String chapterTitle, int chapterCount, long textOffset) {
        OnlineBook b = get(id);
        if (b == null) return;
        b.chapterIndex = chapterIndex;
        b.pageIndex = pageIndex;
        b.textOffset = textOffset;
        b.currentChapterId = chapterId == null ? "" : chapterId;
        b.currentChapterTitle = chapterTitle == null ? "" : chapterTitle;
        if (chapterCount > 0) b.chapterTotal = chapterCount;
        b.updatedAt = System.currentTimeMillis();
        save();
        if (b.inShelf) syncShelf(b);
    }

    private void syncShelf(OnlineBook b) {
        if (!b.inShelf) return;
        try {
            LiteShelf shelf = new LiteShelf(ctx);
            double ratio = b.chapterTotal > 0
                    ? ((double) (b.chapterIndex + 1)) / b.chapterTotal : -1;
            shelf.upsertOnline(b.id, b.title, b.author,
                    b.currentChapterTitle, b.chapterIndex, b.chapterTotal, ratio,
                    b.updatedAt > 0 ? b.updatedAt : System.currentTimeMillis(),
                    b.textOffset, null, b.currentChapterId, b.positionVersion);
        } catch (Exception e) {
            Log.w(TAG, "sync shelf failed: " + e.getMessage());
        }
    }

    File chapterFile(String id) {
        return new File(chapterDir, safe(id) + ".json");
    }

    private File cacheBookDir(String id) {
        File d = new File(cacheDir, safe(id));
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File cacheFile(String id, String chapterId) {
        return new File(cacheBookDir(id), safe(chapterId) + ".txt");
    }

    boolean hasCache(String id, String chapterId) {
        if (id == null || chapterId == null) return false;
        return cacheFile(id, chapterId).exists();
    }

    /**
     * 主动缓存的章节数：只统计带 .pin 标记的章节。
     * 在线阅读 getContent 临时落盘的正文不算缓存（对齐用户规则：只有主动点缓存/下载整本才算）。
     */
    int cachedCount(String id) {
        File[] files = new File(cacheDir, safe(id)).listFiles();
        int n = 0;
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".pin")) n++;
            }
        }
        return n;
    }

    /** 标记某章为「主动缓存」（只有 cacheRange / 下载整本会调用）。 */
    private void markPinned(String id, String chapterId) {
        File pin = new File(cacheBookDir(id), safe(chapterId) + ".pin");
        try { if (!pin.exists()) pin.createNewFile(); } catch (Exception ignored) {}
    }

    /** 某本书缓存章节占用字节数。 */
    long cachedBytes(String id) {
        File[] files = new File(cacheDir, safe(id)).listFiles();
        long n = 0;
        if (files != null) for (File f : files) if (f.isFile()) n += f.length();
        return n;
    }

    void saveChapters(String id, List<NetSource.Chapter> chapters) {
        if (chapters == null) return;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < chapters.size(); i++) {
            NetSource.Chapter c = chapters.get(i);
            if (i > 0) sb.append(',');
            sb.append('{')
              .append("\"id\":").append(q(c.id)).append(',')
              .append("\"title\":").append(q(c.title)).append(',')
              .append("\"url\":").append(q(c.url)).append(',')
              .append("\"volume\":").append(q(c.volume)).append(',')
              .append("\"order\":").append(c.order).append(',')
              .append("\"locked\":").append(c.locked ? "true" : "false").append(',')
              .append("\"paid\":").append(c.paid ? "true" : "false")
              .append('}');
        }
        sb.append(']');
        writeUtf8(chapterFile(id), sb.toString());
    }

    List<NetSource.Chapter> loadChapters(String id) {
        List<NetSource.Chapter> out = new ArrayList<NetSource.Chapter>();
        File f = chapterFile(id);
        if (!f.exists()) return out;
        try {
            String text = readUtf8(f);
            List<Object> arr = LiteJson.asArray(LiteJson.parse(text));
            if (arr == null) return out;
            for (Object o : arr) {
                Map<String, Object> m = LiteJson.asObject(o);
                if (m == null) continue;
                NetSource.Chapter c = new NetSource.Chapter();
                c.id = s(m.get("id"));
                c.title = s(m.get("title"));
                c.url = s(m.get("url"));
                c.volume = s(m.get("volume"));
                c.order = LiteJson.num(m.get("order"), -1);
                c.locked = Boolean.TRUE.equals(m.get("locked"));
                c.paid = Boolean.TRUE.equals(m.get("paid"));
                if (c.id.length() > 0) out.add(c);
            }
            // 兼容 0.3.x 缓存的目录：当时 realChapterOrder 是字符串，读回为 -1。
            // 目录本身已按正序落盘，这里按位置补齐序号。
            boolean hasOrder = false;
            for (NetSource.Chapter c : out) if (c.order > 0) { hasOrder = true; break; }
            if (!hasOrder) {
                for (int i = 0; i < out.size(); i++) out.get(i).order = i + 1;
            }
        } catch (Exception e) {
            Log.w(TAG, "load chapters failed: " + e.getMessage());
        }
        return out;
    }

    /** 正文是否只是试读片段（锁定章节）。 */
    boolean isPreview(String bookId, String chapterId) {
        return new File(cacheBookDir(bookId), safe(chapterId) + ".preview").exists();
    }

    private void markPreview(String bookId, String chapterId, boolean preview) {
        File m = new File(cacheBookDir(bookId), safe(chapterId) + ".preview");
        try {
            if (preview) { if (!m.exists()) m.createNewFile(); }
            else if (m.exists()) m.delete();
        } catch (Exception ignored) {}
    }

    /** 记录本章正文的补全来源书源名（可视化用）；无补全返回空串。 */
    String getFillSource(String bookId, String chapterId) {
        File f = new File(cacheBookDir(bookId), safe(chapterId) + ".filled");
        if (!f.exists()) return "";
        try {
            String s = readUtf8(f).trim();
            return s;
        } catch (Exception e) { return ""; }
    }

    private void markFillSource(String bookId, String chapterId, String sourceName) {
        File f = new File(cacheBookDir(bookId), safe(chapterId) + ".filled");
        try {
            if (sourceName == null || sourceName.length() == 0) {
                if (f.exists()) f.delete();
            } else {
                writeUtf8(f, sourceName);
            }
        } catch (Exception ignored) {}
    }

    /** 取正文：缓存优先；但试读片段缓存会用签名引擎重试全文，成功后覆盖。 */
    String getContent(OnlineBook book, NetSource.Chapter ch) throws NetSource.NetException {
        File cached = cacheFile(book.id, ch.id);
        boolean wasPreview = isPreview(book.id, ch.id);
        if (cached.exists() && !wasPreview) {
            try {
                return readUtf8(cached);
            } catch (Exception ignored) {
                // 缓存损坏则重新抓
            }
        }
        if (book.source != null && book.source.startsWith(SOURCE_LEGADO)) {
            String text = fetchLegado(book, ch);
            writeUtf8(cached, text);
            markPreview(book.id, ch.id, false);
            return text;
        }
        NetSource.ContentResult r = fetchFanqie(ch);
        // 多免费源补全：番茄试读章节尝试用已导入的开源阅读书源补全全文。
        if (r.preview && new Prefs(ctx).fallbackSource()) {
            String filled = fallbackFill(book, ch);
            if (filled != null && filled.length() > r.content.length()) {
                r.content = filled;
                r.preview = false; // 已补全为全文
            }
        }
        writeUtf8(cached, r.content);
        markPreview(book.id, ch.id, r.preview);
        return r.content;
    }

    /** 懒加载补全引擎并尝试补全一章；失败返回 null。成功时记录来源书源名。 */
    private String fallbackFill(OnlineLibrary.OnlineBook book, NetSource.Chapter ch) {
        try {
            if (fallback == null) fallback = new FallbackSource(ctx);
            synchronized (fallback) {
                String text = fallback.tryFill(book, ch);
                if (text != null) markFillSource(book.id, ch.id, fallback.getLastSourceName());
                return text;
            }
        } catch (Throwable t) {
            Log.w(TAG, "fallback fill failed: " + t.getMessage());
            return null;
        }
    }

    private NetSource.ContentResult fetchFanqie(NetSource.Chapter ch) throws NetSource.NetException {
        String id = ch.id.length() > 0 ? ch.id : NetSource.bookIdFromUrl(ch.url);
        if (id.length() > 0) return NetSource.fanqieContentFull(id);
        NetSource.ContentResult r = new NetSource.ContentResult();
        r.content = NetSource.fanqieContent(ch.url);
        return r;
    }

    private String fetchLegado(OnlineBook book, NetSource.Chapter ch) throws NetSource.NetException {
        String key = book.source.substring(SOURCE_LEGADO.length());
        LegadoStore store = new LegadoStore(ctx);
        LegadoSource src = store.find(key);
        if (src == null) throw new NetSource.NetException("书源已被删除：" + key);
        LegadoService.Book b = new LegadoService.Book();
        b.sourceKey = key;
        b.sourceName = src.name;
        b.url = book.bookId;
        b.tocUrl = book.bookId;
        b.name = book.title;
        b.author = book.author;
        return new LegadoService(store).content(src, b, ch);
    }

    /** 缓存取消标志：置位后不再提交新章节，并中断正在等待的抓取线程。 */
    static final class CancelFlag {
        private volatile boolean cancelled = false;
        void cancel() { cancelled = true; }
        boolean isCancelled() { return cancelled; }
    }

    /** 批量缓存章节（并发 4 线程）；返回实际缓存成功数。 */
    int cacheRange(OnlineBook book, List<NetSource.Chapter> chapters,
                   int from, int count, ProgressCallback cb) {
        return cacheRange(book, chapters, from, count, cb, null);
    }

    /** 批量缓存章节（支持随时取消）；返回实际缓存成功数。 */
    int cacheRange(OnlineBook book, List<NetSource.Chapter> chapters,
                   int from, int count, ProgressCallback cb, CancelFlag cancel) {
        final int total = Math.min(count, chapters.size() - from);
        if (total <= 0 || from < 0) return 0;
        final java.util.concurrent.atomic.AtomicInteger done =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger progress =
                new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(4);
        for (int i = from; i < from + total; i++) {
            if (cancel != null && cancel.isCancelled()) break;
            final NetSource.Chapter ch = chapters.get(i);
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (cancel != null && cancel.isCancelled()) return;
                        File cf = cacheFile(book.id, ch.id);
                        if (!cf.exists()) {
                            if (book.source != null && book.source.startsWith(SOURCE_LEGADO)) {
                                writeUtf8(cf, fetchLegado(book, ch));
                            } else {
                                NetSource.ContentResult r = fetchFanqie(ch);
                                if (cancel != null && cancel.isCancelled()) return;
                                if (r.preview && new Prefs(ctx).fallbackSource()) {
                                    String filled = fallbackFill(book, ch);
                                    if (filled != null && filled.length() > r.content.length()) {
                                        r.content = filled;
                                        r.preview = false;
                                    }
                                }
                                writeUtf8(cf, r.content);
                                markPreview(book.id, ch.id, r.preview);
                            }
                        }
                        // 主动缓存：无论正文是否已因在线阅读落盘，都标记为「已缓存」
                        if (cf.exists()) markPinned(book.id, ch.id);
                        done.incrementAndGet();
                    } catch (Exception e) {
                        if (cancel == null || !cancel.isCancelled()) {
                            Log.w(TAG, "cache chapter failed: " + ch.title + " " + e.getMessage());
                        }
                    } finally {
                        int p = progress.incrementAndGet();
                        if (cb != null && (cancel == null || !cancel.isCancelled())) {
                            cb.onProgress(p, total);
                        }
                    }
                }
            });
        }
        pool.shutdown();
        if (cancel != null && cancel.isCancelled()) pool.shutdownNow();
        try {
            if (!pool.awaitTermination(10, java.util.concurrent.TimeUnit.MINUTES)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        return done.get();
    }

    /** 导出合并 TXT：兼容“下载 txt”的使用习惯，章节严格按正序。 */
    int exportTxt(String id, List<NetSource.Chapter> chapters, int from, int count, File out) {
        int total = Math.min(count, chapters.size() - from);
        if (total <= 0 || from < 0) return 0;
        OnlineBook b = get(id);
        StringBuilder sb = new StringBuilder();
        if (b != null) {
            sb.append(b.title).append('\n').append(b.author).append('\n').append('\n');
        }
        int written = 0;
        for (int i = from; i < from + total; i++) {
            NetSource.Chapter ch = chapters.get(i);
            sb.append(ch.title).append('\n');
            try {
                sb.append(getContent(b, ch)).append("\n\n");
                written++;
            } catch (Exception e) {
                sb.append("（本章抓取失败：").append(e.getMessage()).append("）\n\n");
            }
        }
        writeUtf8(out, sb.toString());
        return written;
    }

    void clearCache(String id) {
        deleteTree(new File(cacheDir, safe(id)));
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    private static void writeUtf8(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(Crdt.utf8(text));
            } finally {
                out.close();
            }
        } catch (Exception e) {
            throw new RuntimeException("写入失败：" + e.getMessage(), e);
        }
    }

    private static String readUtf8(File f) throws Exception {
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

    private static String s(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static String safe(String name) {
        if (name == null) return "0";
        return name.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static String q(String s) {
        if (s == null) s = "";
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

    private OnlineLibrary() { throw new AssertionError(); }
}
