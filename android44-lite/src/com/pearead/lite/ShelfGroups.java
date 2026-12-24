package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 书架分类/分组（参考主程序 ShelfGroupStore + ShelfCategory 的精简实现）。
 *
 * 内置分类：全部(_all) / 未分类(_unfiled) / 已看完(_finished) / 按作者(_author)；
 * 具名分组：用户新建（g 开头 id）。每本书的归属按 contentKey（Entry.key）记录。
 * 纯 SharedPreferences + LiteJson，API19 兼容，无第三方依赖。
 */
final class ShelfGroups {
    static final String ALL = "_all";
    static final String UNFILED = "_unfiled";
    static final String FINISHED = "_finished";
    static final String AUTHOR = "_author";
    static final String AUTHOR_PREFIX = "_author:";
    // 内容类型分类（书架按小说/漫画/听书/文学筛选）
    static final String TYPE_PREFIX = "_type:";
    static final String TYPE_NOVEL = "novel";
    static final String TYPE_COMIC = "comic";
    static final String TYPE_AUDIO = "audio";
    static final String TYPE_LITERATURE = "literature";
    static final String[] TYPE_IDS = {
            TYPE_PREFIX + TYPE_NOVEL, TYPE_PREFIX + TYPE_COMIC,
            TYPE_PREFIX + TYPE_AUDIO, TYPE_PREFIX + TYPE_LITERATURE
    };
    static final String[] TYPE_NAMES = {"小说", "漫画", "听书", "出版"};

    private static final String SP = "pearead_shelf_groups";
    private static final String K_GROUPS = "groups_json";   // [{"id","name"}]
    private static final String K_ASSIGN = "assign_json";   // {"contentKey":"groupId"}
    private static final String K_TYPES = "types_json";     // {"contentKey":"novel|comic|audio|literature"}

    private final SharedPreferences sp;
    private final List<Group> groups = new ArrayList<Group>();
    private final Map<String, String> assign = new LinkedHashMap<String, String>();
    private final Map<String, String> types = new LinkedHashMap<String, String>();

    static final class Group {
        String id = "";
        String name = "";
        Group(String id, String name) { this.id = id; this.name = name; }
    }

    ShelfGroups(Context c) {
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        groups.clear();
        assign.clear();
        types.clear();
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(sp.getString(K_GROUPS, "[]")));
            if (arr != null) {
                for (Object o : arr) {
                    Map<String, Object> m = LiteJson.asObject(o);
                    if (m == null) continue;
                    String id = LiteJson.str(m.get("id"));
                    String name = LiteJson.str(m.get("name"));
                    if (id != null && id.length() > 0 && name != null && name.length() > 0)
                        groups.add(new Group(id, name));
                }
            }
        } catch (Exception ignored) {}
        try {
            Map<String, Object> m = LiteJson.asObject(LiteJson.parse(sp.getString(K_ASSIGN, "{}")));
            if (m != null) {
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    String v = LiteJson.str(e.getValue());
                    if (v != null && v.length() > 0) assign.put(e.getKey(), v);
                }
            }
        } catch (Exception ignored) {}
        try {
            Map<String, Object> m = LiteJson.asObject(LiteJson.parse(sp.getString(K_TYPES, "{}")));
            if (m != null) {
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    String v = LiteJson.str(e.getValue());
                    if (v != null && v.length() > 0) types.put(e.getKey(), v);
                }
            }
        } catch (Exception ignored) {}
    }

    private void saveTypes() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : types.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(q(e.getKey())).append(':').append(q(e.getValue()));
        }
        sb.append('}');
        sp.edit().putString(K_TYPES, sb.toString()).commit();
    }

    private void saveGroups() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < groups.size(); i++) {
            if (i > 0) sb.append(',');
            Group g = groups.get(i);
            sb.append("{\"id\":").append(q(g.id)).append(",\"name\":").append(q(g.name)).append('}');
        }
        sb.append(']');
        sp.edit().putString(K_GROUPS, sb.toString()).commit();
    }

    private void saveAssign() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : assign.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(q(e.getKey())).append(':').append(q(e.getValue()));
        }
        sb.append('}');
        sp.edit().putString(K_ASSIGN, sb.toString()).commit();
    }

    List<Group> groups() { return groups; }

    /** 新建具名分组，返回其 id；同名分组直接复用，避免重复（对齐主程序 ShelfGroupStore.addGroup）。 */
    String addGroup(String name) {
        for (Group g : groups) if (name.equals(g.name)) return g.id; // 已有同名分类：直接复用
        String id = "g" + Long.toString(System.currentTimeMillis(), 36)
                + Integer.toString((int) (Math.random() * 1296), 36);
        groups.add(new Group(id, name));
        saveGroups();
        return id;
    }

    void renameGroup(String id, String name) {
        for (Group g : groups) if (g.id.equals(id)) { g.name = name; saveGroups(); return; }
    }

    void removeGroup(String id) {
        java.util.Iterator<Group> it = groups.iterator();
        while (it.hasNext()) if (it.next().id.equals(id)) it.remove();
        java.util.Iterator<Map.Entry<String, String>> ai = assign.entrySet().iterator();
        while (ai.hasNext()) if (id.equals(ai.next().getValue())) ai.remove();
        saveGroups();
        saveAssign();
    }

    String groupName(String id) {
        for (Group g : groups) if (g.id.equals(id)) return g.name;
        return "";
    }

    /** 设置某本书的归属分类 id。 */
    void assign(String contentKey, String groupId) {
        assign.put(contentKey, groupId);
        saveAssign();
    }

    /**
     * 从主程序 CRDT gp|/ga| 记录导入分组（参考 ShelfGroupStore.portableOrganization）。
     * groupId -> {name, deleted}；未删除的具名分组写入本地。返回是否有变更。
     */
    boolean importGroups(java.util.Map<String, String> defs,
                         java.util.Map<String, String> assignments) {
        boolean changed = false;
        if (defs != null) {
            for (java.util.Map.Entry<String, String> e : defs.entrySet()) {
                String gid = e.getKey();
                String name = e.getValue();
                if (gid == null || gid.length() == 0 || gid.startsWith("_")) continue;
                if (name == null || name.length() == 0) continue; // deleted 的已过滤
                Group existing = null;
                for (Group g : groups) if (g.id.equals(gid)) { existing = g; break; }
                // 对齐主程序 mergeBackup：同名分组合并到本地已有 id，不重复建组
                if (existing == null) {
                    for (Group g : groups) if (name.equals(g.name)) { existing = g; break; }
                    if (existing != null && !gid.equals(existing.id)) {
                        // 把导入的 groupId 在使用中的归属重定向到本地同名分组 id
                        for (Map.Entry<String, String> ae : assign.entrySet()) {
                            if (gid.equals(ae.getValue())) ae.setValue(existing.id);
                        }
                    }
                }
                if (existing == null) {
                    groups.add(new Group(gid, name));
                    changed = true;
                } else if (!name.equals(existing.name)) {
                    existing.name = name;
                    changed = true;
                }
            }
        }
        if (assignments != null) {
            for (java.util.Map.Entry<String, String> e : assignments.entrySet()) {
                String key = e.getKey();
                String gid = e.getValue();
                if (key == null || gid == null || key.length() == 0 || gid.length() == 0) continue;
                String localKey = toLocalContentKey(key);
                if (!gid.equals(assign.get(localKey))) {
                    assign.put(localKey, gid);
                    changed = true;
                }
            }
        }
        if (changed) { saveGroups(); saveAssign(); }
        return changed;
    }

    /** 主程序 contentKey（book:数字）→ lite版内部 key（fanqie:数字）。 */
    private static String toLocalContentKey(String hostKey) {
        if (hostKey.startsWith("book:")) {
            String num = hostKey.substring(5);
            boolean digits = num.length() > 0;
            for (int i = 0; i < num.length(); i++) {
                if (num.charAt(i) < '0' || num.charAt(i) > '9') { digits = false; break; }
            }
            if (digits) return "fanqie:" + num;
        }
        return hostKey;
    }

    /** 取某本书的归属；无记录返回 UNFILED。 */
    String categoryOf(String contentKey) {
        String v = assign.get(contentKey);
        return v == null || v.length() == 0 ? UNFILED : v;
    }

    /** 取某本书的内容类型；未标注默认「小说」。 */
    String typeOf(String contentKey) {
        String v = types.get(contentKey);
        return v == null || v.length() == 0 ? TYPE_NOVEL : v;
    }

    /** 设置某本书的内容类型（novel/comic/audio/literature）。 */
    void setType(String contentKey, String type) {
        if (TYPE_NOVEL.equals(type)) types.remove(contentKey); // 小说为默认，不落库
        else types.put(contentKey, type);
        saveTypes();
    }

    /** 判断一本书是否属于某个分类（含内置的动态分类）。 */
    boolean matches(String category, String contentKey, String author, int progress) {
        if (ALL.equals(category)) return true;
        if (FINISHED.equals(category)) return progress >= 100;
        if (AUTHOR.equals(category)) return true; // 按作者分类在视图层分组展示
        if (category.startsWith(AUTHOR_PREFIX)) {
            String name = category.substring(AUTHOR_PREFIX.length());
            return authorName(author).equals(name);
        }
        if (category.startsWith(TYPE_PREFIX)) {
            String type = category.substring(TYPE_PREFIX.length());
            if (contentKey != null && contentKey.startsWith("media:manga:")) {
                return type.equals(TYPE_COMIC);
            }
            if (contentKey != null && contentKey.startsWith("media:audio:")) {
                return type.equals(TYPE_AUDIO);
            }
            return type.equals(typeOf(contentKey));
        }
        return category.equals(categoryOf(contentKey));
    }

    static String authorName(String author) {
        if (author == null || author.trim().length() == 0) return "未知作者";
        String n = author.trim().replaceAll("\\s+", " ");
        return "本地书籍".equals(n) ? "未知作者" : n;
    }

    static String authorCategory(String author) {
        return AUTHOR_PREFIX + authorName(author);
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
                default:
                    if (c < 0x20) b.append(String.format(java.util.Locale.US, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
