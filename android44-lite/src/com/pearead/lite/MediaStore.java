package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 漫画 / 听书统一书架与进度存储（Android 4.4 纯 Java）。
 *
 * 与主程序 lib/services/sync/sync_snapshot.dart 的 _kinds 对齐：
 *   s|manga|<id> / h|manga|<id>  漫画书架与阅读进度
 *   s|audio|<id> / h|audio|<id>  听书书架与播放进度
 * 与小说书架（OnlineLibrary / LiteShelf）完全隔离，避免 68 本基线被污染。
 */
public class MediaStore {
    static final String KIND_MANGA = "manga";
    static final String KIND_AUDIO = "audio";
    private static final String SP_NAME = "pearead_lite_media";
    private static final String KEY_ITEMS = "items_v1";
    private static final String KEY_LOCAL_ADDED = "media_local_added_v1";
    private static final String KEY_PENDING_DELETIONS = "media_pending_deletions_v1";

    static final class Item {
        String kind = KIND_MANGA;
        String id = "";
        String title = "";
        String cover = "";
        String author = "";
        String intro = "";
        String source = "";       // legado / fanqie / local
        String sourceKey = "";    // Legado 书源 key
        String url = "";          // 详情/目录 URL
        String chapterId = "";
        String chapterTitle = "";
        int chapterCount = 0;
        int chapterIndex = 0;
        double position = 0;      // 漫画页内位置 / 听书秒数
        double progress = 0;      // 0..1
        String positionUnit = "";
        long addedAt = 0;
        long updatedAt = 0;
        boolean inShelf = false;  // 默认不自动入架，须手动加入书架
    }

    private final SharedPreferences sp;
    private final List<Item> items = new ArrayList<Item>();

    MediaStore(Context c) {
        sp = c.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        items.clear();
        String raw = sp.getString(KEY_ITEMS, "");
        if (raw == null || raw.length() == 0) return;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(raw));
            if (arr == null) return;
            for (Object o : arr) {
                Map<String, Object> m = LiteJson.asObject(o);
                if (m == null) continue;
                Item it = fromMap(m);
                if (it.id.length() > 0) items.add(it);
            }
        } catch (Exception ignored) {
        }
    }

    private void save() {
        List<Object> out = new ArrayList<Object>();
        for (Item it : items) out.add(toMap(it));
        sp.edit().putString(KEY_ITEMS, Crdt.syncJson(out)).apply();
    }

    static Map<String, Object> toMap(Item it) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("kind", it.kind);
        m.put("id", it.id);
        m.put("title", it.title);
        m.put("cover", it.cover);
        m.put("author", it.author);
        m.put("intro", it.intro);
        m.put("source", it.source);
        m.put("sourceKey", it.sourceKey);
        m.put("url", it.url);
        m.put("chapterId", it.chapterId);
        m.put("chapterTitle", it.chapterTitle);
        m.put("chapterCount", it.chapterCount);
        m.put("chapterIndex", it.chapterIndex);
        m.put("position", it.position);
        m.put("progress", it.progress);
        m.put("positionUnit", it.positionUnit);
        m.put("addedAt", it.addedAt);
        m.put("updatedAt", it.updatedAt);
        m.put("inShelf", it.inShelf);
        return m;
    }

    static Item fromMap(Map<String, Object> m) {
        Item it = new Item();
        it.kind = str(m.get("kind"), KIND_MANGA);
        it.id = str(m.get("id"), "");
        it.title = str(m.get("title"), "");
        it.cover = str(m.get("cover"), "");
        it.author = str(m.get("author"), "");
        it.intro = str(m.get("intro"), "");
        it.source = str(m.get("source"), "");
        it.sourceKey = str(m.get("sourceKey"), "");
        it.url = str(m.get("url"), "");
        it.chapterId = str(m.get("chapterId"), "");
        it.chapterTitle = str(m.get("chapterTitle"), "");
        it.chapterCount = (int) LiteJson.dbl(m.get("chapterCount"), 0);
        it.chapterIndex = (int) LiteJson.dbl(m.get("chapterIndex"), 0);
        it.position = LiteJson.dbl(m.get("position"), 0);
        it.progress = LiteJson.dbl(m.get("progress"), 0);
        it.positionUnit = str(m.get("positionUnit"), "");
        it.addedAt = (long) LiteJson.dbl(m.get("addedAt"), 0);
        it.updatedAt = (long) LiteJson.dbl(m.get("updatedAt"), 0);
        it.inShelf = Boolean.TRUE.equals(m.get("inShelf"));
        return it;
    }

    private static String str(Object o, String def) {
        String s = LiteJson.str(o);
        return s == null ? def : s;
    }

    /** 为本机书源漫画/听书生成与主程序兼容的 18 位纯数字稳定 ID。 */
    static String safeMediaId(String kind, String key) {
        String h = Crdt.sha256Hex(Crdt.utf8(kind + "|" + key));
        try {
            return new java.math.BigInteger(h.substring(0, 16), 16)
                    .mod(java.math.BigInteger.valueOf(1000000000000000000L)).toString();
        } catch (Exception e) {
            return h.substring(0, 16);
        }
    }

    Item get(String kind, String id) {
        if (id == null || id.length() == 0) return null;
        for (Item it : items) {
            if (kind.equals(it.kind) && id.equals(it.id)) return it;
        }
        return null;
    }

    /** 取或建条目；新建默认 inShelf=false，绝不因打开阅读自动入架。 */
    Item ensure(String kind, String id) {
        Item it = get(kind, id);
        if (it == null) {
            it = new Item();
            it.kind = kind;
            it.id = id;
            it.addedAt = System.currentTimeMillis();
            items.add(it);
            save();
        }
        return it;
    }

    /** 更新元数据（不修改 inShelf / 进度）。 */
    Item putMeta(String kind, String id, String title, String cover, String author,
                 String intro, String source, String sourceKey, String url) {
        Item it = ensure(kind, id);
        if (title != null && title.length() > 0) it.title = title;
        if (cover != null && cover.length() > 0) it.cover = cover;
        if (author != null && author.length() > 0) it.author = author;
        if (intro != null && intro.length() > 0) it.intro = intro;
        if (source != null && source.length() > 0) it.source = source;
        if (sourceKey != null && sourceKey.length() > 0) it.sourceKey = sourceKey;
        if (url != null && url.length() > 0) it.url = url;
        save();
        return it;
    }

    void saveProgress(String kind, String id, int chapterIndex, String chapterId,
                      String chapterTitle, int chapterCount, double position,
                      double progress, String positionUnit) {
        Item it = ensure(kind, id);
        it.chapterIndex = chapterIndex;
        if (chapterId != null && chapterId.length() > 0) it.chapterId = chapterId;
        if (chapterTitle != null && chapterTitle.length() > 0) it.chapterTitle = chapterTitle;
        if (chapterCount > 0) it.chapterCount = chapterCount;
        it.position = position;
        if (progress >= 0 && progress <= 1) it.progress = progress;
        if (positionUnit != null && positionUnit.length() > 0) it.positionUnit = positionUnit;
        it.updatedAt = System.currentTimeMillis();
        save();
    }

    /** 手动加入/移出书架；同步墓碑由调用方或 SyncService 处理。 */
    boolean setInShelf(String kind, String id, boolean inShelf) {
        Item it = ensure(kind, id);
        it.inShelf = inShelf;
        it.updatedAt = System.currentTimeMillis();
        if (inShelf) {
            markLocalAdded(kind + "|" + id);
            markPendingDelete(kind + "|" + id, false);
        } else {
            unmarkLocalAdded(kind + "|" + id);
            markPendingDelete(kind + "|" + id, true);
        }
        save();
        return inShelf;
    }

    /** 删除条目并写墓碑（供本机删书调用）。 */
    void remove(String kind, String id) {
        if (id == null || id.length() == 0) return;
        boolean changed = false;
        for (int i = items.size() - 1; i >= 0; i--) {
            if (kind.equals(items.get(i).kind) && id.equals(items.get(i).id)) {
                items.remove(i);
                changed = true;
            }
        }
        unmarkLocalAdded(kind + "|" + id);
        markPendingDelete(kind + "|" + id, true);
        if (changed) save();
    }

    List<Item> list(String kind) {
        List<Item> out = new ArrayList<Item>();
        for (Item it : items) if (kind.equals(it.kind)) out.add(it);
        Collections.sort(out, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                long x = a.updatedAt > 0 ? a.updatedAt : a.addedAt;
                long y = b.updatedAt > 0 ? b.updatedAt : b.addedAt;
                return y > x ? 1 : (y < x ? -1 : a.title.compareTo(b.title));
            }
        });
        return out;
    }

    List<Item> shelf(String kind) {
        List<Item> out = new ArrayList<Item>();
        for (Item it : list(kind)) if (it.inShelf) out.add(it);
        return out;
    }

    List<Item> all() {
        return new ArrayList<Item>(items);
    }

    List<Item> allShelf() {
        List<Item> out = new ArrayList<Item>();
        for (Item it : items) if (it.inShelf) out.add(it);
        return out;
    }

    // ---- 本机新加白名单 / 待删墓碑（与 SyncService 的 local_added_v1 同口径） ----

    private Set<String> stringSet(String key) {
        Set<String> out = new HashSet<String>();
        String raw = sp.getString(key, "[]");
        if (raw == null || raw.length() < 2) return out;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(raw));
            if (arr == null) return out;
            for (Object o : arr) {
                String s = LiteJson.str(o);
                if (s != null && s.length() > 0) out.add(s);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void saveStringSet(String key, Set<String> set) {
        sp.edit().putString(key, Crdt.syncJson(new ArrayList<Object>(set))).apply();
    }

    void markLocalAdded(String key) {
        Set<String> s = stringSet(KEY_LOCAL_ADDED);
        if (s.add(key)) saveStringSet(KEY_LOCAL_ADDED, s);
    }

    void unmarkLocalAdded(String key) {
        Set<String> s = stringSet(KEY_LOCAL_ADDED);
        if (s.remove(key)) saveStringSet(KEY_LOCAL_ADDED, s);
    }

    Set<String> localAdded() {
        return stringSet(KEY_LOCAL_ADDED);
    }

    void markPendingDelete(String key, boolean on) {
        Set<String> s = stringSet(KEY_PENDING_DELETIONS);
        if (on ? s.add(key) : s.remove(key)) saveStringSet(KEY_PENDING_DELETIONS, s);
    }

    Set<String> pendingDeletions() {
        return stringSet(KEY_PENDING_DELETIONS);
    }

    void clearPendingDeletions() {
        sp.edit().putString(KEY_PENDING_DELETIONS, "[]").apply();
    }

    /** 从云端 CRDT visible 合并漫画/听书权威书架与进度。 */
    void applyCloud(Map<String, Map<String, Object>> visible,
                    Set<String> authoritative, Set<String> localAdded) {
        if (visible == null || visible.isEmpty()) return;
        boolean changed = false;
        for (Map.Entry<String, Map<String, Object>> e : visible.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("s|") && !key.startsWith("h|")) continue;
            String[] parts = key.split("\\|", 3);
            if (parts.length < 3) continue;
            String kind = parts[1];
            if (!KIND_MANGA.equals(kind) && !KIND_AUDIO.equals(kind)) continue;
            String id = parts[2];
            Map<String, Object> v = e.getValue();
            Item it = get(kind, id);
            if (it == null) {
                it = new Item();
                it.kind = kind;
                it.id = id;
                it.addedAt = (long) LiteJson.dbl(v.get("addedAt"), System.currentTimeMillis());
                items.add(it);
            }
            String title = str(v.get("title"), "");
            if (title.length() > 0) it.title = title;
            String cover = str(v.get("cover"), "");
            if (cover.length() > 0) it.cover = cover;
            String author = str(v.get("author"), "");
            if (author.length() > 0) it.author = author;
            String ep = str(v.get("ep"), "");
            if (ep.length() > 0) it.author = ep.length() > author.length() ? ep : it.author;
            if (key.startsWith("s|")) {
                if (authoritative.contains(kind + "|" + id)) it.inShelf = true;
                if (it.addedAt <= 0) it.addedAt = System.currentTimeMillis();
            } else {
                int episode = (int) LiteJson.dbl(v.get("episode"), -1);
                if (episode >= 0) it.chapterIndex = episode;
                String cid = str(v.get("chapterId"), "");
                if (cid.length() > 0) it.chapterId = cid;
                String ct = str(v.get("chapterTitle"), "");
                if (ct.length() > 0) it.chapterTitle = ct;
                int cc = (int) LiteJson.dbl(v.get("chapterCount"), 0);
                if (cc > 0) it.chapterCount = cc;
                double pos = LiteJson.dbl(v.get("position"), -1);
                if (pos >= 0) it.position = pos;
                double prog = LiteJson.dbl(v.get("progress"), -1);
                if (prog >= 0 && prog <= 1) it.progress = prog;
                String unit = str(v.get("positionUnit"), "");
                if (unit.length() > 0) it.positionUnit = unit;
                long t = (long) LiteJson.dbl(v.get("time"), 0);
                if (t > it.updatedAt) it.updatedAt = t;
            }
            changed = true;
        }
        // 权威集合收缩时清理非本机新加的媒体书架条目（与主程序删除同步）
        long freshCutoff = System.currentTimeMillis() - 2 * 60 * 60 * 1000L;
        for (int i = items.size() - 1; i >= 0; i--) {
            Item it = items.get(i);
            if (!it.inShelf) continue;
            String key = it.kind + "|" + it.id;
            if (authoritative.contains(key) || localAdded.contains(key)) continue;
            if (it.addedAt > freshCutoff && localAdded.contains(key)) continue;
            it.inShelf = false;
            changed = true;
        }
        if (changed) save();
    }

    /** 生成本机待写回的 CRDT 变更（书架 + 进度）。 */
    static Map<String, Object> shelfValue(Item it, long wall) {
        Map<String, Object> v = new LinkedHashMap<String, Object>();
        v.put("id", it.id);
        v.put("kind", it.kind);
        v.put("title", it.title);
        v.put("cover", it.cover);
        v.put("author", it.author.length() > 0 ? it.author : it.intro);
        v.put("badge", "");
        v.put("ep", "");
        v.put("addedAt", it.addedAt > 0 ? it.addedAt : wall);
        return v;
    }

    static Map<String, Object> historyValue(Item it, long wall) {
        Map<String, Object> v = new LinkedHashMap<String, Object>();
        v.put("id", it.id);
        v.put("bookId", it.id);
        v.put("kind", it.kind);
        v.put("title", it.title);
        v.put("cover", it.cover);
        v.put("author", it.author);
        v.put("badge", "");
        v.put("ep", "");
        v.put("time", it.updatedAt > 0 ? it.updatedAt : wall);
        if (it.progress >= 0 && it.progress <= 1) v.put("progress", it.progress);
        if (it.chapterIndex >= 0) v.put("episode", it.chapterIndex);
        if (it.chapterCount > 0) v.put("chapterCount", it.chapterCount);
        if (it.chapterId.length() > 0) v.put("chapterId", it.chapterId);
        if (it.chapterTitle.length() > 0) v.put("chapterTitle", it.chapterTitle);
        if (it.position >= 0) v.put("position", it.position);
        if (it.positionUnit.length() > 0) v.put("positionUnit", it.positionUnit);
        return v;
    }
}
