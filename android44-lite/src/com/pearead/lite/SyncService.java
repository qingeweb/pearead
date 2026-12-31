package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * lite版 ⇄ 主程序 的完整 CRDT 同步（与主程序同协议、同目录、同规则）。
 *
 * 流程：PROPFIND 列出所有 {actor}.a/b.json → 逐个 GET+sha256 校验+解码 →
 * merge 成一台设备的 SyncDocument → 用 change() 写入本机书架/进度 →
 * PUT 自己的 slot。同时读主程序可能放入的 pearead-lite-shelf-v1.json 作为
 * 书名/文件名匹配的补充来源。
 *
 * 配置、actor、sequence 全部持久化到 SharedPreferences，兼容 API19。
 */
final class SyncService {
    private static final String TAG = "SyncService";
    private static final String SP = "pearead_lite_sync";
    private static final String K_ENDPOINT = "endpoint";
    private static final String K_USER = "user";
    private static final String K_PASSWORD = "password";
    private static final String K_INSECURE = "insecure";
    private static final String K_ACTOR = "actor";
    private static final String K_SEQUENCE = "sequence";
    private static final String K_LABEL = "label";
    private static final String K_LAST_SYNC = "last_sync";
    private static final String K_MODE = "mode"; // 0=单向导入, 1=双向同步(默认)
    private static final String K_LOCAL_ADDED = "local_added_v1"; // 本机主动加入书架的书（放行写回主程序）
    private static final String K_ETAGS = "crdt_etags_v1"; // 文件名 -> ETag，增量同步跳过未变 slot
    private static final String K_PUBLISHED = "crdt_published_v2"; // 上次写回的文档指纹，幂等跳过重复 PUT
    private static final String K_LAST_STATS_PUBLISH = "crdt_last_stats_publish_v1"; // 统计写回节流时间戳
    private static final String K_LAST_FULL_PUBLISH = "crdt_last_full_publish_v1"; // 上次整份写回时间（后台低频节流）
    private static final String K_PUBLISHED_SHELF_SIZE = "crdt_published_shelf_size_v1"; // 上次写回时的书架数量
    private static final String K_INDEX_HASH = "crdt_index_hash_v1"; // 可读清单指纹
    private static final String K_LAST_PRUNE = "crdt_last_prune_v1"; // 历史槽清理节流时间戳
    private static final String K_BAD_SLOT = "crdt_bad_slot_v1_"; // 格式长期不兼容槽的连续失败次数
    private static final String MERGED_CACHE = "crdt_merged_cache.bin"; // 合并后 CRDT 文档二进制缓存
    private static final String LEGACY_CACHE = "crdt_merged_cache.json"; // 旧 JSON 缓存（迁移用）
    // 缓存落盘（~1.2MB 序列化 + eMMC 写入，单核上 2s+）与同步主线程解耦：
    // 同步结果已导入且云端已一致，缓存只影响下次同步是否增量，放后台单线程顺序写。
    private static final Object CACHE_LOCK = new Object();
    // 低配机上云盘后台同步与局域网同步若同时执行，会互相抢占 CPU 与内存导致耗时翻倍；
    // 所有同步入口统一串行，避免缓存/文档并发读写与重复写回。
    private static final Object SYNC_LOCK = new Object();
    private static final java.util.concurrent.ExecutorService CACHE_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    new java.util.concurrent.ThreadFactory() {
                        @Override public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "crdt-cache-write");
                            t.setDaemon(true);
                            return t;
                        }
                    });
    // 历史槽删除与网络往返放到后台，不让 DELETE 阻塞用户感知的同步耗时。
    private static final java.util.concurrent.ExecutorService PRUNE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    new java.util.concurrent.ThreadFactory() {
                        @Override public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "crdt-slot-prune");
                            t.setDaemon(true);
                            return t;
                        }
                    });

    // 本机 WebDAV 凭据由构建脚本从 local_sync_config.properties（不入库）注入；
    // 克隆源码且未配置时为空，需在设置页填写。
    private static final String DEFAULT_ENDPOINT =
            SyncSecrets.ENDPOINT.length() > 0 ? SyncSecrets.ENDPOINT
                    : "https://dav.jianguoyun.com/dav/pearead/";
    private static final String DEFAULT_USER = SyncSecrets.USER;
    private static final String DEFAULT_PASSWORD = SyncSecrets.PASSWORD;

    /**
     * 同步模式：默认双向（统计与进度均以同构记录写回，per-(book,day) max 不污染）。
     * 可切回单向导入（只读主程序，不写回）。
     */
    boolean importOnly() { return sp.getInt(K_MODE, 1) == 0; }
    void setImportOnly(boolean yes) { sp.edit().putInt(K_MODE, yes ? 0 : 1).commit(); }

    private final SharedPreferences sp;
    private final Context context;
    private final SyncBackend backend;
    // 后台自动同步才启用统计写回节流；用户手动点同步时立即写回，不丢数据。
    private boolean backgroundSync = false;

    SyncService(Context context) {
        this.context = context;
        this.sp = context.getSharedPreferences(SP, Context.MODE_PRIVATE);
        this.backend = new SyncBackend(context);
    }

    void setBackgroundSync(boolean yes) { this.backgroundSync = yes; }

    SyncBackend backend() { return backend; }

    boolean configured() {
        return endpoint().length() > 0 && user().length() > 0 && password().length() > 0;
    }

    String endpoint() {
        String v = sp.getString(K_ENDPOINT, "");
        return v.length() > 0 ? v : DEFAULT_ENDPOINT;
    }
    String user() {
        String v = sp.getString(K_USER, "");
        return v.length() > 0 ? v : DEFAULT_USER;
    }
    String password() {
        String v = sp.getString(K_PASSWORD, "");
        return v.length() > 0 ? v : DEFAULT_PASSWORD;
    }
    boolean insecure() { return sp.getBoolean(K_INSECURE, false); }
    long lastSync() { return sp.getLong(K_LAST_SYNC, 0); }

    /** 仅比较影响合并文档的文件（slot + lite 导出），忽略可读清单等无关 ETag 抖动。 */
    private static boolean etagsRelevantUnchanged(Map<String, String> a, Map<String, String> b) {
        if (a == null || b == null) return false;
        for (Map.Entry<String, String> e : a.entrySet()) {
            String k = e.getKey();
            if (!Crdt.isSlot(k) && !LiteShelf.EXPORT_NAME.equals(k)) continue;
            if (!e.getValue().equals(b.get(k))) return false;
        }
        for (Map.Entry<String, String> e : b.entrySet()) {
            String k = e.getKey();
            if (!Crdt.isSlot(k) && !LiteShelf.EXPORT_NAME.equals(k)) continue;
            if (!e.getValue().equals(a.get(k))) return false;
        }
        return true;
    }

    /** 读取上次同步时各云端文件的 ETag。 */
    private Map<String, String> loadEtags() {
        Map<String, String> out = new java.util.HashMap<String, String>();
        String raw = sp.getString(K_ETAGS, "");
        if (raw.length() == 0) return out;
        try {
            Object parsed = LiteJson.parse(raw);
            Map<String, Object> m = LiteJson.asObject(parsed);
            if (m != null) {
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    String v = LiteJson.str(e.getValue());
                    if (v != null && v.length() > 0) out.put(e.getKey(), v);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** 读取上次合并后的 CRDT 文档缓存；二进制优先，兼容旧 JSON 缓存，缺失/损坏返回 null。 */
    private Crdt.Document loadMergedCache() {
        synchronized (CACHE_LOCK) {
            long t0 = System.currentTimeMillis();
            java.io.File f = context.getFileStreamPath(MERGED_CACHE);
            if (f != null && f.exists()) {
                try {
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    Crdt.Document doc;
                    try { doc = Crdt.Document.readBinary(in); }
                    finally { in.close(); }
                    Log.i(TAG, "缓存载入明细(二进制) 大小=" + f.length()
                            + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
                    return doc;
                } catch (Exception e) {
                    Log.w(TAG, "二进制合并缓存不可用，尝试旧 JSON: " + e.getMessage());
                }
            }
            java.io.File legacy = context.getFileStreamPath(LEGACY_CACHE);
            if (legacy == null || !legacy.exists()) return null;
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(legacy);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream((int) legacy.length());
                try {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                } finally { in.close(); }
                Crdt.Document doc = Crdt.Document.fromJson(
                        LiteJson.asObject(LiteJson.parse(new String(bos.toByteArray(), "UTF-8"))));
                Log.i(TAG, "缓存载入明细(旧JSON) 大小=" + legacy.length()
                        + " 耗时=" + (System.currentTimeMillis() - t0) + "ms");
                final Crdt.Document migrated = doc;
                CACHE_WRITER.execute(new Runnable() {
                    @Override public void run() { saveMergedCache(migrated, loadEtags()); }
                });
                return doc;
            } catch (Exception e) {
                Log.w(TAG, "合并缓存不可用，退回全量读取: " + e.getMessage());
                return null;
            }
        }
    }

    private void saveMergedCache(Crdt.Document doc, Map<String, String> etags) {
        synchronized (CACHE_LOCK) {
            try {
                // 临时文件写完后同目录 rename 原子替换，避免进程被杀留下半截缓存导致下次全量重读
                java.io.File tmp = context.getFileStreamPath(MERGED_CACHE + ".tmp");
                java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                try { doc.writeBinary(out); } finally { out.close(); }
                if (!tmp.renameTo(context.getFileStreamPath(MERGED_CACHE))) {
                    Log.w(TAG, "合并缓存替换失败");
                    return;
                }
                java.io.File legacy = context.getFileStreamPath(LEGACY_CACHE);
                if (legacy.exists()) legacy.delete();
                Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
                for (Map.Entry<String, String> e : etags.entrySet()) {
                    if (e.getValue() != null && e.getValue().length() > 0) m.put(e.getKey(), e.getValue());
                }
                sp.edit().putString(K_ETAGS, Crdt.syncJson(m)).commit();
            } catch (Exception e) {
                Log.w(TAG, "保存合并缓存失败: " + e.getMessage());
            }
        }
    }

    String label() {
        String l = sp.getString(K_LABEL, "");
        if (l.length() == 0) {
            l = Build.MODEL == null ? "梨子阅读设备" : Build.MODEL;
        }
        return l;
    }

    void configure(String endpoint, String user, String password, boolean insecure) {
        SharedPreferences.Editor e = sp.edit();
        e.putString(K_ENDPOINT, endpoint == null ? "" : endpoint.trim());
        e.putString(K_USER, user == null ? "" : user.trim());
        e.putString(K_PASSWORD, password == null ? "" : password);
        e.putBoolean(K_INSECURE, insecure);
        e.commit();
    }

    void clear() {
        sp.edit().clear().commit();
    }

    private String actor() {
        String a = sp.getString(K_ACTOR, "");
        if (!Crdt.isActor(a)) {
            a = Crdt.newActor();
            sp.edit().putString(K_ACTOR, a).commit();
        }
        return a;
    }

    /** 本机 8 位同步设备码，用于局域网区分不同安装（不展示设备型号）。 */
    static String deviceCode(android.content.Context ctx) {
        try {
            String a = new SyncService(ctx).actor();
            return a.length() >= 8 ? a.substring(0, 8) : "";
        } catch (Exception ignored) { return ""; }
    }

    private long sequence() {
        return sp.getLong(K_SEQUENCE, 0);
    }

    /** 本机 user 主动加入书架的番茄书纯数字 id；同步写回与常驻清理都放行。 */
    java.util.Set<String> localAddedIds() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        String raw = sp.getString(K_LOCAL_ADDED, "[]");
        if (raw == null || raw.length() == 0) return out;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(raw));
            if (arr != null) for (Object o : arr) {
                String s = LiteJson.str(o);
                if (s != null && isNumeric(s)) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** 用户从书城/出版频道把书加入书架时调用；只记纯数字番茄书 id。 */
    void markLocalAdded(String internalId) {
        String host = toHostBookId(internalId);
        if (host == null || !isNumeric(host)) return;
        java.util.Set<String> ids = localAddedIds();
        if (ids.add(host)) {
            sp.edit().putString(K_LOCAL_ADDED, jsonStringArray(ids)).apply();
        }
    }

    private static String jsonStringArray(java.util.Collection<String> ids) {
        StringBuilder sb = new StringBuilder("[");
        int i = 0;
        for (String id : ids) {
            if (i++ > 0) sb.append(',');
            sb.append('"').append(id).append('"');
        }
        return sb.append(']').toString();
    }

    /** 本机删除（移出书架）待写回云端的墓碑 id，下次同步发 s|book| 删除并清空。 */
    private static final String K_PENDING_DELETIONS = "pending_deletions_v1";

    static void markDeleted(Context context, String internalId) {
        String host = toHostBookId(internalId);
        if (host == null || safeId(host) == null) return;
        SyncService s = new SyncService(context);
        java.util.Set<String> ids = s.pendingDeletions();
        if (ids.add(host)) s.sp.edit().putString(K_PENDING_DELETIONS, jsonStringArray(ids)).apply();
        // 同步移出本地新增白名单，否则常驻清理/写回闸门会把它再加回来
        java.util.Set<String> local = s.localAddedIds();
        if (local.remove(host)) s.sp.edit().putString(K_LOCAL_ADDED, jsonStringArray(local)).apply();
    }

    private java.util.Set<String> pendingDeletions() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        String raw = sp.getString(K_PENDING_DELETIONS, "[]");
        if (raw == null || raw.length() == 0) return out;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(raw));
            if (arr != null) for (Object o : arr) {
                String v = LiteJson.str(o);
                if (v != null && safeId(v) != null) out.add(v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void clearPendingDeletions() {
        sp.edit().putString(K_PENDING_DELETIONS, "[]").apply();
    }

    static final class SyncResult {
        int slotsRead = 0;
        int booksImported = 0;
        int remoteStatsUpdated = 0;
        int statsWritten = 0;
        int shelfAutoCleaned = 0;   // 常驻自动清理删掉的非权威番茄书数量
        int localChanges = 0;       // 本次真正写进 CRDT 的本地变更数
        boolean published = false;
        String message = "";
    }

    /** 执行一次完整同步（不含在线书库）；保留给旧调用。 */
    SyncResult sync(LiteShelf shelf) throws Exception {
        return sync(shelf, null);
    }

    /**
     * 阅读统计同构导入（与主程序 ReadingStatsBackup 同模型）：读取所有设备的 rt| 记录，
     * 按 (bookId, day) 取 max 写入lite版 rrt_ 基线。与主程序 mergeReadTimeBackup 的
     * per-(book,day) max 语义完全一致，重复同步幂等。
     *
     * 注意：直接读每个 slot 的原始 records（含各设备并发版本），不用 merged.visible()——
     * 后者按 LWW 只保留一台设备对该书的版本，会丢失其它设备记录的更早天数。
     * 这里对同一 (book,day) 跨所有设备取 max，正好复刻主程序逐天 max 的结果。
     */
    /** 从单个已解码 slot 抽取阅读统计（逐本逐天取 max），解完即丢弃文档，避免 1G 机堆爆。 */
    private static void collectReadingStats(Crdt.Document doc,
            java.util.Map<String, java.util.Map<String, Integer>> byBook) {
        for (java.util.Map.Entry<String, java.util.List<Crdt.Version>> e
                : doc.records.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("rt|")) continue;
            String bookId = key.substring(3);
            if (!Prefs.portableId(bookId)) continue;
            java.util.List<Crdt.Version> versions = e.getValue();
            if (versions == null) continue;
            for (Crdt.Version v : versions) {
                java.util.Map<String, Object> vmap = v.value();
                if (vmap == null) continue; // tombstone
                java.util.Map<String, Object> days = LiteJson.asObject(vmap.get("days"));
                if (days == null) continue;
                java.util.Map<String, Integer> acc = byBook.get(bookId);
                if (acc == null) { acc = new java.util.HashMap<String, Integer>(); byBook.put(bookId, acc); }
                for (java.util.Map.Entry<String, Object> d : days.entrySet()) {
                    String day = d.getKey();
                    if (!isDayKey(day)) continue;
                    long sec = Crdt.longOf(d.getValue(), -1);
                    if (sec < 0) sec = (long) LiteJson.dbl(d.getValue(), -1);
                    if (sec < 0 || sec > 86400L * 366) continue;
                    int val = sec > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sec;
                    Integer prev = acc.get(day);
                    if (prev == null || val > prev) acc.put(day, val);
                }
            }
        }
    }

    /** 与 [0-9]{4}-[0-9]{1,2}-[0-9]{1,2} 等价，避免 Dalvik 上每条日期重复编译正则。 */
    private static boolean isDayKey(String s) {
        int len = s.length();
        if (len < 8 || len > 10) return false;
        int i = 0, parts = 0;
        while (i < len) {
            int start = i;
            while (i < len && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            int digits = i - start;
            if (digits == 0 || digits > 2 || (parts == 0 && digits != 4)) return false;
            parts++;
            if (i < len) {
                if (s.charAt(i) != '-') return false;
                i++;
            }
        }
        return parts == 3;
    }

    /** 把累计的统计写入本机基线，per-(book,day) 取 max。 */
    private int applyReadingStats(
            java.util.Map<String, java.util.Map<String, Integer>> byBook, Prefs prefs) {
        int updated = prefs.importRemoteBookSeconds(byBook);
        Log.i(TAG, "同构统计导入：书 " + byBook.size() + " 本，更新 " + updated + " 条");
        return updated;
    }

    /**
     * 把合并后的统计写成主程序同构的 rt|bookId 记录（双向写回）。
     * 关键：写回的 value 必须包含「远端已有 days + 本地 days」的逐天 max，
     * 否则 CRDT 的 LWW 整条替换会丢掉主程序/其它设备记录过的天数（污染）。
     * 只写 portable id 且未删除的书；与本地书架/进度写入同一个 slot。
     */
    /** 统计待写回条数（不修改文档），供写回节流判定。 */
    private static int countPendingReadingStats(Crdt.Document doc, String actor,
            java.util.Map<String, java.util.Map<String, Integer>> merged) {
        int count = 0;
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> e
                : merged.entrySet()) {
            String bookId = e.getKey();
            if (!Prefs.portableId(bookId)) continue;
            java.util.Map<String, Object> value = new java.util.LinkedHashMap<String, Object>();
            java.util.Map<String, Object> days = new java.util.LinkedHashMap<String, Object>();
            for (java.util.Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                if (d.getValue() > 0) days.put(d.getKey(), Double.valueOf(d.getValue()));
            }
            if (days.isEmpty()) continue;
            value.put("days", days);
            value.put("kind", "book");
            if (!alreadyWritten(doc, "rt|" + bookId, actor, value)) count++;
        }
        return count;
    }

    private int writeReadingStats(Crdt.Document doc, String actor, long wall,
            java.util.Map<String, java.util.Map<String, Integer>> merged) {
        int written = 0;
        for (java.util.Map.Entry<String, java.util.Map<String, Integer>> e : merged.entrySet()) {
            String bookId = e.getKey();
            if (!Prefs.portableId(bookId)) continue;
            java.util.Map<String, Object> days = new java.util.LinkedHashMap<String, Object>();
            for (java.util.Map.Entry<String, Integer> d : e.getValue().entrySet()) {
                if (d.getValue() > 0) days.put(d.getKey(), Double.valueOf(d.getValue()));
            }
            if (days.isEmpty()) continue;
            java.util.Map<String, Object> value = new java.util.LinkedHashMap<String, Object>();
            value.put("days", days);
            value.put("kind", "book");
            if (alreadyWritten(doc, "rt|" + bookId, actor, value)) continue;
            try {
                doc.change("rt|" + bookId, value, actor, wall);
                written++;
            } catch (IllegalStateException ex) {
                Log.w(TAG, "统计写回跳过（vector 满）: " + bookId);
                break;
            }
        }
        return written;
    }

    /** 本机已在某 key 上写过完全相同的值时不再重复 change，保证同步文档幂等。 */
    private static boolean alreadyWritten(Crdt.Document doc, String key, String actor,
                                          Map<String, Object> value) {
        List<Crdt.Version> vs = doc.records.get(key);
        if (vs == null) return false;
        for (Crdt.Version v : vs) {
            if (actor.equals(v.actor) && sameValue(v.value(), value)) return true;
        }
        return false;
    }

    private static boolean sameValue(Map<String, Object> a, Map<String, Object> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (Map.Entry<String, Object> e : a.entrySet()) {
            Object x = e.getValue(), y = b.get(e.getKey());
            if (x instanceof Number && y instanceof Number) {
                if (((Number) x).doubleValue() != ((Number) y).doubleValue()) return false;
            } else if (x == null ? y != null : !x.equals(y)) {
                return false;
            }
        }
        return true;
    }

    /** 执行一次完整同步；online 非空时双向同步番茄书进度。 */
    SyncResult sync(LiteShelf shelf, OnlineLibrary online) throws Exception {
        return sync(backend.open(), shelf, online);
    }

    /** 使用指定传输执行一次完整同步（局域网本机目录合并，不改云盘配置）。 */
    SyncResult sync(SyncTransport transport, LiteShelf shelf, OnlineLibrary online) throws Exception {
        synchronized (SYNC_LOCK) {
            return doSync(transport, shelf, online);
        }
    }

    private SyncResult doSync(SyncTransport transport, LiteShelf shelf, OnlineLibrary online)
            throws Exception {
        SyncResult result = new SyncResult();
        SyncTransport dav = transport;
        // 不再单独发 MKCOL：目录已存在时坚果云返回 405/400，白白多一次往返。
        // 后续 PROPFIND(list) 已能验证目录可用，省一次请求加快同步。

        long t0 = System.currentTimeMillis();
        long tCacheStart = t0;
        // 合并缓存载入（~1.2MB 本地 JSON 解析，2~5s）与 PROPFIND 网络往返并行重叠。
        final java.util.concurrent.FutureTask<Crdt.Document> cacheTask =
                new java.util.concurrent.FutureTask<Crdt.Document>(
                        new java.util.concurrent.Callable<Crdt.Document>() {
                            @Override public Crdt.Document call() { return loadMergedCache(); }
                        });
        Thread cacheThread = new Thread(cacheTask, "crdt-cache-load");
        cacheThread.setDaemon(true);
        cacheThread.start();
        // 1. 增量同步：PROPFIND 一次拿到全部 slot 名 + ETag。
        //    ETag 与上次一致 → 该 slot 的 CRDT 记录已包含在本地 merged 缓存里，
        //    跳过 GET、sha256 与 JSON 解析；只有真正变化的 slot 才下载解码。
        //    首次运行（无缓存）自动退回全量逐槽读取，仍然保持低内存不 OOM。
        Map<String, String> etagMap;
        try {
            etagMap = dav.listWithEtags();
        } catch (Exception e) {
            cacheTask.cancel(true);
            throw e;
        }
        long tList = System.currentTimeMillis();
        List<String> names = new ArrayList<String>();
        for (String name : etagMap.keySet()) if (Crdt.isSlot(name)) names.add(name);
        Map<String, String> cachedEtags = loadEtags();
        Crdt.Document merged;
        try {
            merged = cacheTask.get(60, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.w(TAG, "合并缓存线程异常，退回全量: " + e.getMessage());
            merged = null;
        }
        boolean incremental = merged != null;
        long tCache = System.currentTimeMillis();
        if (!incremental) merged = new Crdt.Document();
        final String myActor = actor();
        final java.util.Map<String, java.util.Map<String, Integer>> statsByBook =
                new java.util.LinkedHashMap<String, java.util.Map<String, Integer>>();
        final java.util.Set<String> authoritative = new java.util.HashSet<String>();
        final java.util.Set<String> authoritativeMedia = new java.util.HashSet<String>();
        final java.util.Map<String, String> coverMap = new java.util.HashMap<String, String>();
        int changedSlots = 0;
        Map<String, String> nextEtags = new java.util.HashMap<String, String>(etagMap);
        // 收集 ETag 变化的槽，先并行下载（最多 3 路，各用独立连接），再按序串行解码合并：
        // 串行逐槽 GET 时 7 个 ~1MB slot 要 20+ 秒；并发解码曾造成 JDRead OOM，
        // 所以只并行网络 IO，合并始终在主线程单线程执行，内存峰值可控。
        List<String> changedNames = new ArrayList<String>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            String etag = etagMap.get(name);
            if (incremental && etag != null && etag.length() > 0
                    && etag.equals(cachedEtags.get(name))) {
                continue; // 未变化：直接复用 merged 缓存
            }
            changedNames.add(name);
        }
        // 只下载最近活跃设备的最新槽：每台设备写出的都是完整合并文档，
        // 历史安装残留的旧槽无需重复下载解码，随后由 pruneStaleSlots 清理。
        // 与主程序一致的 2 台口径（本机 + 最近 1 台，最多 2 槽）。
        Map<String, Long> slotTimes = null;
        if (changedNames.size() > 2) {
            try { slotTimes = dav.updatedAt(); } catch (Exception ignored) {}
        }
        if (slotTimes != null && !slotTimes.isEmpty()) {
            changedNames = recentSlots(changedNames, slotTimes, myActor);
        }
        final int workers = dav.parallel() ? Math.min(3, changedNames.size()) : 0;
        java.util.concurrent.ExecutorService pool = workers > 1
                ? java.util.concurrent.Executors.newFixedThreadPool(workers) : null;
        Map<String, java.util.concurrent.Future<byte[]>> futures =
                new java.util.HashMap<String, java.util.concurrent.Future<byte[]>>();
        if (pool != null) {
            for (int i = 0; i < changedNames.size(); i++) {
                final String name = changedNames.get(i);
                futures.put(name, pool.submit(new java.util.concurrent.Callable<byte[]>() {
                    @Override public byte[] call() throws Exception {
                        SyncTransport d = dav.fork();
                        try { return d.readBytes(name); } finally { d.close(); }
                    }
                }));
            }
        }
        long tDownloadStart = System.currentTimeMillis();
        for (int i = 0; i < changedNames.size(); i++) {
            String name = changedNames.get(i);
            byte[] raw = null;
            long tSlot = System.currentTimeMillis();
            long tGot = tSlot, tDecoded = tSlot;
            try {
                raw = pool == null ? dav.readBytes(name)
                        : futures.get(name).get(75, java.util.concurrent.TimeUnit.SECONDS);
                tGot = System.currentTimeMillis();
                if (raw == null) continue;
                Crdt.Slot slot = Crdt.Slot.decode(raw, name);
                tDecoded = System.currentTimeMillis();
                if (!incremental) {
                    collectReadingStats(slot.document, statsByBook);
                    if (name.length() >= 32 && !name.substring(0, 32).equals(myActor)) {
                        collectAuthoritativeAndCovers(slot.document, authoritative, coverMap);
                    }
                }
                merged.mergeLenient(slot.document);
                long tMerged = System.currentTimeMillis();
                Log.i(TAG, "槽明细 " + name.substring(0, Math.min(8, name.length()))
                        + " GET=" + (tGot - tSlot) + "ms 解码="
                        + (tDecoded - tGot) + "ms 合并=" + (tMerged - tDecoded) + "ms");
                result.slotsRead++;
                changedSlots++;
                String badKey = K_BAD_SLOT + name;
                if (sp.contains(badKey)) sp.edit().remove(badKey).commit();
            } catch (Exception e) {
                Log.w(TAG, "skip slot " + name + ": " + e.getMessage()
                        + " GET=" + (tGot - tSlot) + "ms 解码=" + (tDecoded - tGot) + "ms");
                Throwable cause = (e instanceof java.util.concurrent.ExecutionException)
                        ? e.getCause() : e;
                if (cause instanceof LiteJson.ParseException) {
                    // 首次格式失败下次重读；连续两次失败说明该槽长期不兼容，
                    // 缓存其 ETag 跳过，避免每次同步都白下 1MB+ 再解码十几秒。
                    String badKey = K_BAD_SLOT + name;
                    int fails = sp.getInt(badKey, 0) + 1;
                    sp.edit().putInt(badKey, fails).commit();
                    if (fails < 2) nextEtags.remove(name);
                }
            } finally {
                raw = null;
            }
        }
        if (pool != null) pool.shutdownNow();
        // 与主程序一致：合并后清理不再被任何记录引用的历史设备向量，
        // 避免 vector 持续膨胀拖慢缓存载入、指纹序列化与下次合并。
        merged.pruneStaleActors(myActor);
        long tRead = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 槽下载+合并=" + (tRead - tDownloadStart)
                + "ms（变化槽 " + changedNames.size() + "，并发 " + workers + "）");
        // 增量模式下缓存文档里已含未变 slot 的统计/权威/封面，这里补采全量摘要。
        // visible() 只算一次，权威/封面/书架导入全部复用同一份结果。
        final java.util.Map<String, Map<String, Object>> cloudVisible = merged.visible();
        collectMediaAuthoritative(cloudVisible, authoritativeMedia);
        if (incremental) {
            collectReadingStats(merged, statsByBook);
            long tStatsScan = System.currentTimeMillis();
            collectAuthoritativeAndCoversFromVisible(cloudVisible, authoritative, coverMap);
            long tAuthScan = System.currentTimeMillis();
            Log.i(TAG, "阶段耗时 统计扫描=" + (tStatsScan - tRead)
                    + "ms 权威扫描=" + (tAuthScan - tStatsScan) + "ms");
        }
        long tCollect = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 PROPFIND=" + (tList - t0) + "ms 缓存载入=" + (tCache - tCacheStart)
                + "ms 槽读取+合并=" + (tRead - tCache) + "ms 累计=" + (tCollect - t0) + "ms");
        Log.i(TAG, "读取完成 " + (incremental ? "增量" : "全量") + "：共 " + names.size()
                + " 槽，变化 " + changedSlots + " 槽，GET+合并 " + (System.currentTimeMillis() - tCache)
                + "ms，累计 " + (System.currentTimeMillis() - t0) + "ms");

        // 1b. 阅读统计 G-Counter 单向导入
        result.remoteStatsUpdated = applyReadingStats(statsByBook, new Prefs(context));
        long tStats = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 统计导入=" + (tStats - tCollect) + "ms 累计=" + (tStats - t0) + "ms");

        // 2. 读取 lite shelf 导出文件（若有），作为书名/文件名补充
        // lite版书架导出文件同样按 ETag 跳过未变 GET（省一次往返）
        String exportEtag = etagMap.get(LiteShelf.EXPORT_NAME);
        boolean exportUnchanged = incremental && exportEtag != null
                && exportEtag.length() > 0 && exportEtag.equals(cachedEtags.get(LiteShelf.EXPORT_NAME));
        String liteJson = exportUnchanged ? null : safeReadText(dav, LiteShelf.EXPORT_NAME);
        List<LiteShelf.Book> remoteBooks = LiteShelf.parseExportText(liteJson);
        if (remoteBooks != null && !remoteBooks.isEmpty()) {
            result.booksImported = shelf.mergeIncoming(remoteBooks,
                    LiteShelf.exportedAtOf(liteJson));
        }

        // 3. 从 CRDT visible 记录里抽取书架与进度，合并到 LiteShelf。
        //    纯数字 id = 番茄在线书：跳过，交由 3b 统一以 fanqie: 前缀导入一次，
        //    否则同一本书会以「纯数字」和「fanqie:数字」两条记录重复入库（400+ 本重复的根因）。
        // cloudVisible 已在读槽结束时算好，此处直接复用
        List<LiteShelf.Book> fromCrdt = booksFromVisible(cloudVisible);
        List<LiteShelf.Book> localBooks = new ArrayList<LiteShelf.Book>();
        for (LiteShelf.Book b : fromCrdt) {
            if (isNumeric(b.id)) continue; // 番茄书走 3b，避免重复
            localBooks.add(b);
        }
        if (!localBooks.isEmpty()) {
            int n = shelf.mergeIncoming(localBooks, System.currentTimeMillis());
            result.booksImported += n;
        }

        // 3b. 番茄书进度双向同步：主程序用纯数字 bookId（s|book|<数字>），
        //     lite版内部用 fanqie:<数字>。把主程序番茄进度映射回在线书库。
        //     importFanqieProgress 内部已调用 syncShelf() 写入 LiteShelf 的 fanqie: 记录，
        //     因此这里不再重复 mergeIncoming（否则同一本书两条）。
        // 关键：CRDT 里 h|book|（阅读历史）远多于 s|book|（书架）——真实数据
        // s|book|=62、h|book|=186（其中124本只是读过、从未加入书架）。
        // booksFromVisible 把二者合并，若对每条历史都 syncShelf，62本的书架会被
        // 灌成186+本。故只同步「书架里真实存在的书」的进度；纯历史进度不入库，
        // 也不能写回（否则会把历史书以 s|book| 污染主程序书架）。
        // 权威基准：非本机设备的 s|book| 并集。本机 slot 的 s|book| 不参与，
        // 否则旧版写回的污染会「自证」。同时用它做书架导入过滤 + 写回闸门。
        boolean hasAuthority = authoritative.size() >= 50 && authoritative.size() <= 800;
        java.util.Set<String> shelfIds = shelfBookIds(cloudVisible);

        int fanqieImported = 0;
        int historySkipped = 0;
        for (LiteShelf.Book b : fromCrdt) {
            if (!isNumeric(b.id)) continue; // 纯数字 = 番茄书
            // 有权威基准时只信权威书架；无基准时退回云端合并可见集合（兼容全新账号）
            boolean inShelf = hasAuthority ? authoritative.contains(b.id) : shelfIds.contains(b.id);
            if (!inShelf) { historySkipped++; continue; } // 仅历史或污染，不进书架
            String cover = coverMap.get(b.id);
            if (cover == null) cover = b.cover; // 主程序无记录时退回 merged 值
            cover = FanqieApi.portableCover(cover); // 统一免签小图，避免签名过期/大图超限
            if (online != null && online.importFanqieProgress(b.id, b.title, b.chapterTitle,
                    b.chapter, b.chapterCount, b.progress, b.time, b.textOffset, cover,
                    b.chapterId, b.positionVersion)) {
                fanqieImported++;
            }
        }
        // 批量落盘：OnlineLibrary / LiteShelf 各只做一次全量写（原逐本写是同步慢的主因）
        // 传入 shelf 实例，使后续第4步写回能读到刚导入的 cover/进度（否则写回空 cover）
        if (online != null) online.flushImport(shelf);
        result.booksImported += fanqieImported;
        long tImport = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 导入落盘=" + (tImport - tStats) + "ms 累计=" + (tImport - t0) + "ms");
        Log.i(TAG, "权威书架 " + authoritative.size() + " 本，番茄书架书 " + fanqieImported
                + " 本，跳过纯历史/污染 " + historySkipped + " 条");

        // 3c/3d. 常驻自动清理（取代 v0.21/v0.22 的一次性 SP 标记逻辑）：
        //   每次同步都把本机书架/在线书对齐到权威集合——凡 fanqie:<数字> 不在权威
        //   s|book| 里的，一律从本机移除（含旧版误导入的历史书、以及本机曾经写回
        //   又被云端洗掉的污染书）。这样无论云端还是本机再次被污染，下一次同步都会
        //   自动收敛回主程序权威书架，无需离线修复快照。
        //   守卫：权威数量须在合理区间，避免云端异常（空/被清）时误删用户书架。
        final java.util.Set<String> localAdded = localAddedIds();
        if (hasAuthority && online != null) {
            int cleaned = shelf.pruneToAuthoritative(authoritative, localAdded)
                    + online.pruneToAuthoritative(authoritative, localAdded);
            result.shelfAutoCleaned = cleaned;
            if (cleaned > 0) Log.i(TAG, "常驻自动清理：移除 " + cleaned + " 本非权威番茄书");
        } else {
            Log.w(TAG, "跳过常驻清理：权威 s|book| 数量异常 " + authoritative.size());
        }

        // 3e. 漫画 / 听书书架与进度导入（与主程序 s|manga| / s|audio| 对齐）
        MediaStore mediaStore = new MediaStore(context);
        mediaStore.applyCloud(cloudVisible, authoritativeMedia, mediaStore.localAdded());

        // 3f. 导入主程序分组文件夹（gp|/ga|）：含「已看完」等具名分组及其归属。
        importShelfGroups(context, cloudVisible);

        // 4. 把本机有进度的书写成 CRDT change（wall=业务时间），更新自己 slot
        //    单向导入模式下整段跳过：只读主程序，不写回任何 slot，绝不影响主程序记录。
        long wall = System.currentTimeMillis();
        if (importOnly()) {
            dav.close();
            saveMergedCache(merged, nextEtags);
            sp.edit().putLong(K_LAST_SYNC, System.currentTimeMillis()).commit();
            result.slotsRead = names.size();
            result.published = false;
            result.message = String.format(Locale.CHINA,
                    "单向导入完成：%d 个设备快照，导入 %d 本，统计更新 %d 条（未写回主程序）",
                    names.size(), result.booksImported, result.remoteStatsUpdated);
            return result;
        }
        for (LiteShelf.Book b : shelf.books()) {
            if (b.id == null || b.id.length() == 0) continue;
            // 番茄书 fanqie:<数字> → 主程序兼容的纯数字 id（s|book|<数字>）
            if (b.id.startsWith("legado:")) continue; // JS 书源书不进主程序 CRDT
            String exportId = toHostBookId(b.id);
            if (exportId == null) continue;
            String id = safeId(exportId);
            if (id == null) continue;
            long bw = b.time > 0 ? b.time : wall;
            // 写回闸门：有权威基准时，番茄书只有在主程序 s|book| 里存在才写书架；
            // 非权威书一律不写 s|book|（否则旧漏洞会把本地历史/污染书再次推上云端）。
            // 进度 h|book| 也只对权威书写，避免污染主程序阅读历史。
            boolean fanqie = isNumeric(exportId);
            boolean allowed = !fanqie || !hasAuthority
                    || authoritative.contains(exportId) || localAdded.contains(exportId);
            if (allowed) {
                Map<String, Object> shelfVal = shelfValue(b, id, bw);
                if (!alreadyWritten(merged, "s|book|" + id, myActor, shelfVal)) {
                    merged.change("s|book|" + id, shelfVal, myActor, bw);
                    result.localChanges++;
                }
                if (b.progress >= 0 || b.chapter >= 0 || b.chapterTitle.length() > 0) {
                    // 写回的 chapterId 必须与本次 episode/textOffset/chapterTitle 同章：
                    // 之前优先沿用云端旧 chapterId，会把旧章锚点和新章偏移拼成矛盾记录，
                    // 主程序按 chapterId 优先恢复时跳错章节甚至回到第一章。
                    String cid = (b.chapterId == null ? "" : b.chapterId);
                    if (cid.length() == 0) cid = cloudChapterId(cloudVisible, id, b.chapter);
                    Map<String, Object> histVal = historyValue(b, id, bw, cid, b.positionVersion);
                    if (!alreadyWritten(merged, "h|book|" + id, myActor, histVal)) {
                        merged.change("h|book|" + id, histVal, myActor, bw);
                        result.localChanges++;
                    }
                }
            }
        }
        // 在线书库进度也一并导出（覆盖刚从 LiteShelf 写入的，取更准的 chapterTotal）
        if (online != null) {
            for (OnlineLibrary.OnlineBook ob : online.books()) {
                if (!ob.inShelf) continue; // 仅阅读未手动入架：不写回书架/历史，不污染主程序
                if (!OnlineLibrary.SOURCE_FANQIE.equals(ob.source)) continue;
                if (!isNumeric(ob.bookId)) continue;
                String id = safeId(ob.bookId);
                if (id == null) continue;
                long bw = ob.updatedAt > 0 ? ob.updatedAt : wall;
                LiteShelf.Book proxy = new LiteShelf.Book();
                proxy.id = id;
                proxy.title = ob.title;
                proxy.author = ob.author;
                proxy.cover = ob.cover;
                proxy.chapter = ob.chapterIndex;
                proxy.chapterCount = ob.chapterTotal;
                proxy.chapterTitle = ob.currentChapterTitle;
                proxy.progress = ob.chapterTotal > 0
                        ? (double) (ob.chapterIndex + 1) / ob.chapterTotal : -1;
                proxy.textOffset = ob.textOffset;
                proxy.chapterId = ob.currentChapterId;
                proxy.positionVersion = ob.positionVersion;
                proxy.time = bw;
                // 同一写回闸门：权威书架 + 本机主动加入的新书才写回
                if (!hasAuthority || authoritative.contains(ob.bookId)
                        || localAdded.contains(ob.bookId)) {
                    String cid = (proxy.chapterId == null ? "" : proxy.chapterId);
                    if (cid.length() == 0) cid = cloudChapterId(cloudVisible, id, proxy.chapter);
                    Map<String, Object> sv = shelfValue(proxy, id, bw);
                    if (!alreadyWritten(merged, "s|book|" + id, myActor, sv)) {
                        merged.change("s|book|" + id, sv, myActor, bw);
                        result.localChanges++;
                    }
                    Map<String, Object> hv = historyValue(proxy, id, bw, cid, proxy.positionVersion);
                    if (!alreadyWritten(merged, "h|book|" + id, myActor, hv)) {
                        merged.change("h|book|" + id, hv, myActor, bw);
                        result.localChanges++;
                    }
                }
            }
        }

        // 4a. 本机删书墓碑写回：与主程序删除时发 s|book| value=null 同口径，
        //     保证任一端删除后下一次同步在另一端一并移除（并发删除优先）。
        java.util.Set<String> deletions = pendingDeletions();
        for (String id : deletions) {
            merged.change("s|book|" + id, null, myActor, wall);
            result.localChanges++;
        }
        if (!deletions.isEmpty()) Log.i(TAG, "写回删书墓碑 " + deletions.size() + " 条");

        // 4a2. 漫画 / 听书书架与进度写回（与主程序 s|manga| / s|audio| 双向同步）
        writeMediaChanges(merged, mediaStore, authoritativeMedia, myActor, wall, result);

        // 4b. 统计同构写回：把「远端基线 + 本地」逐天 max 后的全量统计写成 rt|bookId，
        //     wall 用当前时间确保覆盖旧版本；因写入的是全量 max，主程序再按 per-day max
        //     合并后结果不变（幂等、不污染、不丢任何设备记录的天数）。
        // 复用一次 stats 扫描，避免 low-end 机上重复遍历全部 SharedPreferences。
        final java.util.Map<String, java.util.Map<String, Integer>> mergedStats =
                new Prefs(context).mergedStatsByBook();
        final int pendingStats = countPendingReadingStats(merged, myActor, mergedStats);
        final long lastStatsPublish = sp.getLong(K_LAST_STATS_PUBLISH, 0);
        // 后台自动同步不再为翻页产生的阅读记录做整份写回：
        // JDRead 上每轮指纹序列化 ~8.8s + 写回序列化 ~1.8s + PUT ~1.3s，占单轮 ~12s。
        // 只有结构性变更（加书/删书/漫画听书）或距上次写回 ≥ 10 分钟时才放行一次整份写回；
        // 本机阅读进度/统计已落地 Prefs，手动点同步仍即时写回，不丢数据，多端同步也照常补齐。
        boolean pendingDeletesNow = !deletions.isEmpty() || !mediaStore.pendingDeletions().isEmpty();
        int shelfSizeNow = shelf.books() == null ? 0 : shelf.books().size();
        int publishedShelfSize = sp.getInt(K_PUBLISHED_SHELF_SIZE, -1);
        boolean shelfStructureChanged = pendingDeletesNow
                || (publishedShelfSize >= 0 && shelfSizeNow != publishedShelfSize);
        long lastFullPublish = sp.getLong(K_LAST_FULL_PUBLISH, 0);
        boolean skipBackgroundPublish = backgroundSync && !shelfStructureChanged
                && lastFullPublish > 0 && wall - lastFullPublish < 600000L;
        if (skipBackgroundPublish || (backgroundSync && result.localChanges == 0
                && pendingStats > 0 && pendingStats <= 2
                && lastStatsPublish > 0 && wall - lastStatsPublish < 600000L)) {
            result.statsWritten = 0;
            Log.i(TAG, "后台写回节流：跳过 " + pendingStats + " 条统计与整份写回（距上次写回 "
                    + ((wall - lastFullPublish) / 1000L) + "s）");
        } else {
            result.statsWritten = writeReadingStats(merged, myActor, wall, mergedStats);
            if (result.localChanges == 0 && result.statsWritten > 0) {
                sp.edit().putLong(K_LAST_STATS_PUBLISH, wall).commit();
            }
        }
        long tChanges = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 本地写回集=" + (tChanges - tImport) + "ms 累计=" + (tChanges - t0) + "ms");

        // 与主程序同口径：文档指纹未变则不重复 PUT（省一次 ~700KB 上行 + 服务端处理）。
        // 后台节流期间连指纹序列化一并跳过，省 JDRead 上 ~8.8s 的整份 JSON 序列化。
        boolean needPublish = !skipBackgroundPublish
                && (result.localChanges > 0 || result.statsWritten > 0);
        String mergedDocJson = needPublish ? Crdt.syncJson(merged) : null;
        String fingerprint = needPublish
                ? Crdt.sha256HexOfUtf8(mergedDocJson)
                : sp.getString(K_PUBLISHED, "");
        long tFingerprint = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 指纹序列化=" + (tFingerprint - tChanges) + "ms 累计=" + (tFingerprint - t0) + "ms");
        Log.i(TAG, "本地变更 " + result.localChanges + " 条，统计写回 " + result.statsWritten
                + " 条，指纹" + (needPublish ? "需写回" : "未变"));
        boolean didPublish = false;
        String filename = "";
        if (needPublish) {
            long seq = sequence() + 1;
            Crdt.Slot outgoing = new Crdt.Slot(myActor, seq, merged);
            filename = outgoing.filename();
            // 读阶段结束后闲置连接可能已被坚果云关闭，写回前强制重建。
            dav.close();
            byte[] payload = outgoing.encodeBytes(mergedDocJson);
            Log.i(TAG, "阶段耗时 写回序列化=" + (System.currentTimeMillis() - tFingerprint)
                    + "ms 累计=" + (System.currentTimeMillis() - t0) + "ms");
            Log.i(TAG, "写回开始 slot=" + filename + " 字节=" + payload.length);
            long tWrite = System.currentTimeMillis();
            dav.writeBytes(filename, payload);
            didPublish = true;
            if (!deletions.isEmpty()) clearPendingDeletions();
            if (!mediaStore.pendingDeletions().isEmpty()) mediaStore.clearPendingDeletions();
            Log.i(TAG, "写回slot完成 耗时=" + (System.currentTimeMillis() - tWrite) + "ms");
            // 新 ETag 只用一个 HEAD 请求取回，下次同步就能跳过自己刚写的整份 slot。
            try {
                String newEtag = dav.etag(filename);
                if (newEtag != null && newEtag.length() > 0) nextEtags.put(filename, newEtag);
            } catch (Exception ignored) {}
            sp.edit().putLong(K_SEQUENCE, seq).putString(K_PUBLISHED, fingerprint)
                    .putLong(K_LAST_FULL_PUBLISH, wall)
                    .putInt(K_PUBLISHED_SHELF_SIZE, shelfSizeNow).commit();
        } else {
            Log.i(TAG, "后台节流或文档指纹未变，跳过整份写回（总耗时 "
                    + (System.currentTimeMillis() - t0) + "ms）");
        }
        long tAfterWrite = System.currentTimeMillis();
        // 可读清单（设备标识+备份时间）只在真正写回时更新一次，稳态同步省一次 PUT
        if (didPublish) writeReadableIndex(dav, merged, names, filename);
        long tAfterIndex = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 清单=" + (tAfterIndex - tAfterWrite) + "ms 累计=" + (tAfterIndex - t0) + "ms");

        // 历史槽清理（含 DELETE 网络往返）移到后台，不阻塞本次同步返回；
        // dav 的关闭也一并放到该后台任务末尾，避免连接被提前关掉。
        schedulePrune(dav);
        // 写回成功后才把 ETag 与合并缓存落盘；失败下次全量重读，绝不丢数据
        // 稳态无变化时不重写 ~700KB 合并缓存与 ETag 表，省一次全量 JSON 序列化 + 落盘
        boolean cacheUnchanged = !didPublish && incremental && changedSlots == 0
                && etagsRelevantUnchanged(cachedEtags, nextEtags)
                && (skipBackgroundPublish
                    || (result.localChanges == 0 && result.statsWritten == 0));
        if (!cacheUnchanged) {
            final Crdt.Document cacheDoc = merged;
            final Map<String, String> cacheEtags = nextEtags;
            CACHE_WRITER.execute(new Runnable() {
                @Override public void run() {
                    saveMergedCache(cacheDoc, cacheEtags);
                }
            });
        }
        // 合并两次 SharedPreferences commit（低配 eMMC 上每次同步写盘约 0.8s）
        SharedPreferences.Editor lastEditor = sp.edit();
        if (!didPublish) lastEditor.putString(K_PUBLISHED, fingerprint);
        lastEditor.putLong(K_LAST_SYNC, System.currentTimeMillis()).commit();
        long tCacheSave = System.currentTimeMillis();
        Log.i(TAG, "阶段耗时 缓存落盘=" + (tCacheSave - tAfterIndex) + "ms"
                + (cacheUnchanged ? "（跳过）" : "（异步）") + " 累计=" + (tCacheSave - t0) + "ms");
        result.published = didPublish;
        result.slotsRead = names.size();
        Log.i(TAG, "同步完成 总耗时=" + (System.currentTimeMillis() - t0) + "ms"
                + " 变化槽=" + changedSlots + " 写回=" + didPublish);
        result.message = String.format(Locale.CHINA,
                "双向同步完成：%d 快照，导入 %d 本，统计导入 %d 条 / 写回 %d 本",
                names.size(), result.booksImported, result.remoteStatsUpdated, result.statsWritten);
        return result;
    }

    /** 后台清理历史槽（保留 2 台设备的最新槽），60 秒内不重复执行；失败不影响同步。 */
    private void schedulePrune(final SyncTransport dav) {
        long now = System.currentTimeMillis();
        if (now - sp.getLong(K_LAST_PRUNE, 0) < 60000L) {
            dav.close();
            return;
        }
        PRUNE_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                try {
                    pruneStaleSlots(dav);
                    sp.edit().putLong(K_LAST_PRUNE, System.currentTimeMillis()).commit();
                } finally {
                    dav.close();
                }
            }
        });
    }

    /** 同步成功后清理长期不用的历史槽，保留本机 + 最近 1 台的最新槽；失败不影响同步。 */
    private void pruneStaleSlots(SyncTransport dav) {
        try {
            Map<String, Long> updated = dav.updatedAt();
            if (updated == null || updated.isEmpty()) return;
            List<String> victims = staleSlots(updated, actor());
            int deleted = 0;
            for (String name : victims) {
                try { dav.delete(name); deleted++; }
                catch (Exception e) { Log.w(TAG, "清理槽失败 " + name + ": " + e.getMessage()); }
            }
            if (deleted > 0) {
                Log.i(TAG, "清理历史设备槽 " + deleted + " 个（剩余 " + updated.size() + " 槽）");
            }
        } catch (Exception e) {
            Log.w(TAG, "清理历史槽异常: " + e.getMessage());
        }
    }

    /**
     * 与主程序同口径：只读取最近活跃 2 台设备（本机 + 最近 1 台）的最新槽，最多 2 个。
     * 同设备 .a/.b 交替写出的旧槽无需下载解码（每台设备写出的都是完整合并文档）。
     */
    static List<String> recentSlots(final List<String> names,
                                    final Map<String, Long> times,
                                    String selfActor) {
        Map<String, Long> byActor = new LinkedHashMap<String, Long>();
        Map<String, String> latestByActor = new LinkedHashMap<String, String>();
        for (String name : names) {
            if (name.length() < 32) continue;
            String act = name.substring(0, 32);
            long t = times.containsKey(name) ? times.get(name) : 0L;
            Long prev = byActor.get(act);
            if (prev == null || t > prev) {
                byActor.put(act, t);
                latestByActor.put(act, name);
            }
        }
        final Map<String, Long> order = byActor;
        List<String> actors = new ArrayList<String>(byActor.keySet());
        Collections.sort(actors, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int cmp = order.get(b).compareTo(order.get(a));
                return cmp != 0 ? cmp : b.compareTo(a);
            }
        });
        List<String> keep = new ArrayList<String>();
        String selfSlot = latestByActor.get(selfActor);
        if (selfSlot != null) keep.add(selfSlot);
        for (String act : actors) {
            if (act.equals(selfActor)) continue;
            if (keep.size() >= 2) break;
            String slot = latestByActor.get(act);
            if (slot != null) keep.add(slot);
        }
        return keep;
    }

    /**
     * 与主程序同口径：只保留本机 + 最近活跃 1 台设备各自的最新 1 个槽（共 2 槽），
     * 其余全部清理——包括同设备 .a/.b 交替写出的旧槽，这是远端槽越积越多的主因。
     * 单次最多清理 16 个，下次同步继续收敛；只在同步成功后调用，不会丢数据。
     */
    static List<String> staleSlots(final Map<String, Long> updated, String selfActor) {
        Map<String, Long> byActor = new LinkedHashMap<String, Long>();
        Map<String, String> latestByActor = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Long> e : updated.entrySet()) {
            String name = e.getKey();
            if (!Crdt.isSlot(name) || e.getValue() == null) continue;
            String actor = name.substring(0, 32);
            Long prev = byActor.get(actor);
            if (prev == null || e.getValue() > prev) {
                byActor.put(actor, e.getValue());
                latestByActor.put(actor, name);
            }
        }
        List<String> actors = new ArrayList<String>(byActor.keySet());
        final Map<String, Long> order = byActor;
        Collections.sort(actors, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int cmp = order.get(b).compareTo(order.get(a));
                return cmp != 0 ? cmp : b.compareTo(a);
            }
        });
        Set<String> keep = new HashSet<String>();
        String selfLatest = latestByActor.get(selfActor);
        if (selfLatest != null) keep.add(selfLatest);
        for (String act : actors) {
            if (act.equals(selfActor)) continue;
            if (keep.size() >= 2) break;
            keep.add(latestByActor.get(act));
        }
        List<String> out = new ArrayList<String>();
        for (String name : updated.keySet()) {
            if (Crdt.isSlot(name) && !keep.contains(name)) out.add(name);
            if (out.size() >= 16) break;
        }
        Collections.sort(out);
        return out;
    }

    private void writeReadableIndex(SyncTransport dav, Crdt.Document merged,
                                    List<String> existing, String mySlot) {
        try {
            StringBuilder b = new StringBuilder();
            b.append("梨子阅读 · 多端同步目录\n");
            b.append("========================\n\n");
            b.append("这些 {设备码}.a/b.json 是加密同步快照（多端合并协议文件），\n");
            b.append("下面的清单列出每台设备与最近备份时间，方便查看。\n\n");
            List<String> actors = new ArrayList<String>();
            for (String n : existing) {
                String a = n.substring(0, 32);
                if (!actors.contains(a)) actors.add(a);
            }
            String myActor = actor();
            if (!actors.contains(myActor)) actors.add(myActor);
            for (String a : actors) {
                String label = myActor.equals(a) ? label() : "设备 " + a.substring(0, 8);
                Long counter = merged.vector.get(a);
                b.append("设备：").append(label).append("\n");
                b.append("标识：").append(a).append("\n");
                b.append("快照版本：").append(counter == null ? 0 : counter).append("\n");
                if (myActor.equals(a)) {
                    b.append("最近备份：").append(new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                            .format(new java.util.Date(lastSync() > 0 ? lastSync() : System.currentTimeMillis())))
                            .append("\n");
                }
                b.append("\n");
            }
            dav.writeText("梨子阅读-设备与备份时间.txt", b.toString());
        } catch (Exception e) {
            Log.w(TAG, "write index failed: " + e.getMessage());
        }
    }

    private String safeReadText(SyncTransport dav, String name) {
        try {
            return dav.read(name);
        } catch (Exception e) {
            return null;
        }
    }

    /** 提取真正加入书架的书 id（仅 s|book|*，不含 h|book|* 阅读历史）。 */
    static java.util.Set<String> shelfBookIds(Map<String, Map<String, Object>> visible) {
        java.util.Set<String> ids = new java.util.HashSet<String>();
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            Map<String, Object> v = e.getValue();
            if (v == null) continue;
            if (key.startsWith("s|book|")) {
                String id = key.substring(7);
                if (id.length() > 0) ids.add(id);
            }
        }
        return ids;
    }

    /**
     * 权威书架基准（防污染核心）：只取「非本机设备」写入的 s|book| 纯数字 id 并集。
     * 本机 slot 曾被旧版把 h|book| 历史误当书架写回（204 条），若把它计入权威
     * 等于让污染「自证清白」，故一律排除本机 actor。主程序 3 台设备的干净 slot
     * 才是权威来源。返回集合为空表示云端暂无主程序书架数据（如全新账号），
     * 调用方须据此放弃写回 s|book|，宁可不写也不污染。
     */
    /**
     * 从单个「非本机」slot 提取权威书架 id 与封面权威源。
     * 逐 slot 抽取并释放文档，避免 20 份 slot 同时留在 1G 设备的 Dalvik 堆里。
     */
    private static void collectAuthoritativeAndCovers(Crdt.Document doc,
            java.util.Set<String> ids, java.util.Map<String, String> covers) {
        collectAuthoritativeAndCoversFromVisible(doc.visible(), ids, covers);
    }

    private static void collectAuthoritativeAndCoversFromVisible(
            Map<String, Map<String, Object>> vis,
            java.util.Set<String> ids, java.util.Map<String, String> covers) {
        for (Map.Entry<String, Map<String, Object>> r : vis.entrySet()) {
            String key = r.getKey();
            if (!key.startsWith("s|book|") && !key.startsWith("h|book|")) continue;
            String id = key.substring(7);
            if (id.length() == 0) continue;
            if (key.startsWith("s|book|")) ids.add(id);
            if (!covers.containsKey(id)) {
                String cover = LiteJson.str(r.getValue().get("cover"));
                if (cover != null && cover.length() > 0) covers.put(id, cover);
            }
        }
    }

    /**
     * 从主程序 CRDT 的 gp|（分组定义）/ ga|（分组归属）记录还原分组文件夹。
     * 参考主程序 SyncSnapshot.toBackup()：gp|id={name,deleted}，ga|contentKey={group}。
     * 只取未删除的分组；ga 指向已删除分组的归属忽略。contentKey 由 ShelfGroups 负责映射。
     */
    static void importShelfGroups(Context context, Map<String, Map<String, Object>> visible) {
        java.util.Map<String, String> defs = new java.util.LinkedHashMap<String, String>();
        java.util.Map<String, String> assigns = new java.util.LinkedHashMap<String, String>();
        java.util.Set<String> deleted = new java.util.HashSet<String>();
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            Map<String, Object> v = e.getValue();
            if (v == null) continue;
            if (key.startsWith("gp|")) {
                String gid = key.substring(3);
                boolean del = Boolean.TRUE.equals(v.get("deleted"));
                if (del) { deleted.add(gid); continue; }
                String name = LiteJson.str(v.get("name"));
                if (name != null && name.length() > 0) defs.put(gid, name);
            } else if (key.startsWith("ga|")) {
                String ck = key.substring(3);
                String gid = LiteJson.str(v.get("group"));
                if (gid != null && gid.length() > 0) assigns.put(ck, gid);
            }
        }
        for (java.util.Iterator<Map.Entry<String, String>> it = assigns.entrySet().iterator(); it.hasNext();) {
            if (deleted.contains(it.next().getValue())) it.remove();
        }
        if (defs.isEmpty() && assigns.isEmpty()) return;
        new ShelfGroups(context).importGroups(defs, assigns);
        Log.i(TAG, "导入主程序分组：定义 " + defs.size() + " 个，归属 " + assigns.size() + " 条");
    }

    /** 只在阅读历史里、从未加入书架的番茄书 id（h|book| 有、s|book| 无）。
     *  这些是旧版误导入的元凶，清理只针对它们，不碰用户在lite版本地加的书。 */
    static java.util.Set<String> historyOnlyIds(Map<String, Map<String, Object>> visible) {
        java.util.Set<String> shelf = shelfBookIds(visible);
        java.util.Set<String> hist = new java.util.HashSet<String>();
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("h|book|")) continue;
            String id = key.substring(7);
            if (id.length() > 0 && !shelf.contains(id)) hist.add(id);
        }
        return hist;
    }

    /** 从 CRDT visible 记录抽取书架条目（s|book|* 与 h|book|* 合并）。 */
    static List<LiteShelf.Book> booksFromVisible(Map<String, Map<String, Object>> visible) {
        List<LiteShelf.Book> out = new ArrayList<LiteShelf.Book>();
        Map<String, LiteShelf.Book> byId = new java.util.LinkedHashMap<String, LiteShelf.Book>();
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            Map<String, Object> v = e.getValue();
            if (v == null) continue;
            String id;
            if (key.startsWith("s|book|")) id = key.substring(7);
            else if (key.startsWith("h|book|")) id = key.substring(7);
            else if (key.startsWith("s|manga|")) id = key.substring(8);
            else if (key.startsWith("h|manga|")) id = key.substring(8);
            else continue;
            LiteShelf.Book b = byId.get(id);
            if (b == null) {
                b = new LiteShelf.Book();
                b.id = id;
                b.kind = key.contains("|manga|") ? "manga" : "book";
                byId.put(id, b);
            }
            String title = LiteJson.str(v.get("title"));
            if (title != null && title.length() > 0) b.title = title;
            String author = LiteJson.str(v.get("author"));
            if (author != null && author.length() > 0) b.author = author;
            String file = LiteJson.str(v.get("file"));
            if (file != null && file.length() > 0) b.file = file;
            String cover = LiteJson.str(v.get("cover"));
            if (cover != null && cover.length() > 0) b.cover = cover;
            String chapterTitle = LiteJson.str(v.get("chapterTitle"));
            if (chapterTitle != null && chapterTitle.length() > 0) b.chapterTitle = chapterTitle;
            long t = Crdt.longOf(v.get("time"), -1);
            if (t > 0) b.time = t;
            // 主程序历史记录用 episode 字段（与 historyValue 写回一致），兼容 chapter
            long chapterRaw = v.get("episode") != null
                    ? Crdt.longOf(v.get("episode"), -1)
                    : Crdt.longOf(v.get("chapter"), -1);
            int chapter = chapterRaw > Integer.MAX_VALUE ? -1 : (int) chapterRaw;
            if (chapter >= 0) b.chapter = chapter;
            int cc = Crdt.longOf(v.get("chapterCount"), -1) > Integer.MAX_VALUE
                    ? -1 : (int) Crdt.longOf(v.get("chapterCount"), -1);
            if (cc >= 0) b.chapterCount = cc;
            if (v.get("progress") instanceof Number) b.progress = ((Number) v.get("progress")).doubleValue();
            // 章内文字偏移：主程序 history 的 textOffset，用于跨设备精确定位。
            long off = Crdt.longOf(v.get("textOffset"), -1);
            if (off >= 0) b.textOffset = off;
            String cid = LiteJson.str(v.get("chapterId"));
            if (cid != null && cid.length() > 0) b.chapterId = cid;
            int pv = Crdt.longOf(v.get("positionVersion"), -1) > Integer.MAX_VALUE
                    ? -1 : (int) Crdt.longOf(v.get("positionVersion"), -1);
            if (pv > 0) b.positionVersion = pv;
        }
        out.addAll(byId.values());
        return out;
    }

    /**
     * lite版内部 id → 主程序 CRDT 用的宿主 bookId。
     * fanqie:<数字> → 纯数字；普通 id 原样；legado: 返回 null（不同步）。
     */
    static String toHostBookId(String internalId) {
        if (internalId == null || internalId.length() == 0) return null;
        if (internalId.startsWith("legado:")) return null;
        if (internalId.startsWith("fanqie:")) {
            String num = internalId.substring(7);
            return isNumeric(num) ? num : null;
        }
        return internalId;
    }

    /** 纯数字 id（主程序番茄书 bookId 形态）。 */
    private static boolean isNumeric(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static String safeId(String raw) {
        if (raw == null || raw.length() == 0 || raw.length() > 128) return null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                    (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) return null;
        }
        return raw;
    }

    private static Map<String, Object> shelfValue(LiteShelf.Book b, String id, long wall) {
        Map<String, Object> v = new java.util.LinkedHashMap<String, Object>();
        v.put("id", id);
        v.put("kind", "book");
        v.put("title", b.title);
        v.put("cover", b.cover == null ? "" : b.cover);
        v.put("author", b.author == null ? "" : b.author);
        v.put("badge", "");
        v.put("ep", "");
        v.put("addedAt", b.time > 0 ? b.time : wall);
        if (b.file != null && b.file.length() > 0) v.put("file", b.file);
        return v;
    }

    /** 仅当本机没有 chapterId 时从云端同章记录继承，避免产生跨章锚点。 */
    private static String cloudChapterId(Map<String, Map<String, Object>> visible, String id,
                                         int episode) {
        if (visible == null) return "";
        Map<String, Object> h = visible.get("h|book|" + id);
        if (h == null) h = visible.get("s|book|" + id);
        if (h == null) return "";
        long cloudEp = Crdt.longOf(h.get("episode"), -1);
        if (episode >= 0 && cloudEp >= 0 && cloudEp != episode) return "";
        String cid = LiteJson.str(h.get("chapterId"));
        return cid == null ? "" : cid;
    }

    private static Map<String, Object> historyValue(LiteShelf.Book b, String id, long wall) {
        return historyValue(b, id, wall, b.chapterId, b.positionVersion);
    }

    private static Map<String, Object> historyValue(LiteShelf.Book b, String id, long wall,
                                                     String chapterId, int positionVersion) {
        Map<String, Object> v = new java.util.LinkedHashMap<String, Object>();
        v.put("id", id);
        v.put("bookId", id);
        v.put("kind", "book");
        v.put("title", b.title);
        v.put("cover", b.cover == null ? "" : b.cover);
        v.put("author", b.author == null ? "" : b.author);
        v.put("badge", "");
        v.put("ep", "");
        v.put("time", b.time > 0 ? b.time : wall);
        if (b.progress >= 0 && b.progress <= 1) v.put("progress", b.progress);
        if (b.chapter >= 0) v.put("episode", b.chapter);
        if (b.chapterCount > 0) v.put("chapterCount", b.chapterCount);
        if (b.chapterTitle != null && b.chapterTitle.length() > 0) v.put("chapterTitle", b.chapterTitle);
        if (b.textOffset >= 0) v.put("textOffset", b.textOffset);
        // 主程序 ReaderChapterLayout.restore() 强依赖 chapterId 匹配 + positionVersion，
        // 缺失时无论 textOffset 是多少都会强制回到本章第一页。
        if (chapterId != null && chapterId.length() > 0) v.put("chapterId", chapterId);
        if (positionVersion > 0) v.put("positionVersion", positionVersion);
        if (b.file != null && b.file.length() > 0) v.put("file", b.file);
        return v;
    }

    /** 从云端 visible 提取漫画/听书权威书架（非本机 s|manga| / s|audio| 并集）。 */
    private static void collectMediaAuthoritative(
            Map<String, Map<String, Object>> visible, java.util.Set<String> out) {
        if (visible == null) return;
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("s|manga|") && !key.startsWith("s|audio|")) continue;
            String[] parts = key.split("\\|", 3);
            if (parts.length < 3) continue;
            String id = parts[2];
            if (id == null || id.length() == 0 || !safeIdCheck(id)) continue;
            out.add(parts[1] + "|" + id);
        }
    }

    private static boolean safeIdCheck(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                    (c >= '0' && c <= '9') || c == '_' || c == '-')) return false;
        }
        return true;
    }

    /** 漫画/听书书架与进度写回；删除墓碑同 s|book| 口径。 */
    private static void writeMediaChanges(Crdt.Document merged, MediaStore media,
                                          java.util.Set<String> authoritative,
                                          String myActor, long wall, SyncResult result) {
        java.util.Set<String> localAdded = media.localAdded();
        for (MediaStore.Item it : media.all()) {
            if (it == null || it.id.length() == 0) continue;
            String key = it.kind + "|" + it.id;
            boolean allowed = authoritative.contains(key) || localAdded.contains(key);
            if (!allowed) continue;
            String sKey = "s|" + key;
            String hKey = "h|" + key;
            if (it.inShelf) {
                Map<String, Object> sv = MediaStore.shelfValue(it, wall);
                if (!alreadyWritten(merged, sKey, myActor, sv)) {
                    merged.change(sKey, sv, myActor, wall);
                    result.localChanges++;
                }
            }
            if (it.chapterIndex > 0 || it.progress > 0 || it.position > 0
                    || (it.chapterId != null && it.chapterId.length() > 0)) {
                Map<String, Object> hv = MediaStore.historyValue(it, wall);
                if (!alreadyWritten(merged, hKey, myActor, hv)) {
                    merged.change(hKey, hv, myActor, wall);
                    result.localChanges++;
                }
            }
        }
        java.util.Set<String> deletions = media.pendingDeletions();
        for (String k : deletions) {
            String[] p = k.split("\\|", 2);
            if (p.length != 2) continue;
            if (!MediaStore.KIND_MANGA.equals(p[0]) && !MediaStore.KIND_AUDIO.equals(p[0])) continue;
            merged.change("s|" + p[0] + "|" + p[1], null, myActor, wall);
            result.localChanges++;
        }
        if (!deletions.isEmpty()) Log.i(TAG, "写回漫画/听书墓碑 " + deletions.size() + " 条");
    }
}
