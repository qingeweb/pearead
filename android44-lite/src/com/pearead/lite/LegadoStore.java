package com.pearead.lite;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistent Legado source list, per-source cookies and variables. */
final class LegadoStore {
    private static final String SP = "pearead_lite_legado";
    private final SharedPreferences sp;
    private final Context appContext;
    private final List<LegadoSource> sources = new ArrayList<LegadoSource>();

    LegadoStore(Context c) {
        appContext = c.getApplicationContext();
        sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        load();
        // 一次性清理开发期测试书源（如「Local JS Test」），避免出现在正式书源列表里。
        cleanupTestSources();
        // 首次安装自动导入内置书源种子（已有用户数据则跳过，不覆盖）。
        BuiltinSources.ensureSeeded(c, this);
    }

    Context context() { return appContext; }

    /** 书源登录信息（如番茄小说2的「密钥」），按源 key 存一份 name→value。 */
    Map<String, String> loginInfo(String key) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        String json = sp.getString("login_v1_" + key, "");
        if (json != null && !json.isEmpty()) {
            try {
                Map<String, Object> m = LiteJson.asObject(LiteJson.parse(json));
                if (m != null) {
                    for (Map.Entry<String, Object> e : m.entrySet()) {
                        out.put(e.getKey(), LegadoSource.str(e.getValue()));
                    }
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    void saveLoginInfo(String key, Map<String, String> info) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        if (info != null) {
            for (Map.Entry<String, String> e : info.entrySet()) {
                if (!first) b.append(',');
                first = false;
                LegadoSource.quote(e.getKey(), b);
                b.append(':');
                LegadoSource.quote(e.getValue() == null ? "" : e.getValue(), b);
            }
        }
        sp.edit().putString("login_v1_" + key, b.append('}').toString()).commit();
    }

    private void load() {
        sources.clear();
        String json = sp.getString("sources_v1", "");
        if (json == null || json.length() == 0) return;
        try {
            List<Object> arr = LiteJson.asArray(LiteJson.parse(json));
            if (arr == null) return;
            for (Object o : arr) {
                String raw;
                if (o instanceof String) {
                    raw = (String) o;
                } else {
                    Map<String, Object> m = LiteJson.asObject(o);
                    if (m == null) continue;
                    raw = LegadoSource.str(m.get("raw"));
                }
                if (raw == null || raw.trim().isEmpty()) continue;
                try {
                    List<LegadoSource> parsed = LegadoSource.parseList(raw);
                    for (LegadoSource s : parsed) {
                        s.raw = raw;
                        sources.add(s);
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    /** 清理开发期测试书源（Local JS Test / 192.168.1.33 / JS Test 等），只清一次。 */
    private void cleanupTestSources() {
        if (sp.getBoolean("cleanup_test_sources_v1", false)) return;
        boolean changed = false;
        Iterator<LegadoSource> it = sources.iterator();
        while (it.hasNext()) {
            LegadoSource s = it.next();
            String name = s.name == null ? "" : s.name;
            String url = s.url == null ? "" : s.url;
            if (name.contains("Local JS Test") || name.contains("JS Test")
                    || url.contains("192.168.1.33") || url.contains("localhost")) {
                it.remove();
                changed = true;
            }
        }
        if (changed) save();
        sp.edit().putBoolean("cleanup_test_sources_v1", true).commit();
    }

    private void save() {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < sources.size(); i++) {
            if (i > 0) b.append(',');
            b.append("\"").append(escape(sources.get(i).raw)).append("\"");
        }
        b.append(']');
        sp.edit().putString("sources_v1", b.toString()).commit();
    }

    private static String escape(String v) {
        StringBuilder b = new StringBuilder();
        LegadoSource.quote(v == null ? "" : v, b);
        return b.toString().substring(1, b.length() - 1);
    }

    List<LegadoSource> all() { return new ArrayList<LegadoSource>(sources); }

    List<LegadoSource> enabled() {
        List<LegadoSource> out = new ArrayList<LegadoSource>();
        for (LegadoSource s : sources) if (s.enabled) out.add(s);
        return out;
    }

    LegadoSource find(String key) {
        if (key == null) return null;
        for (LegadoSource s : sources) if (s.key().equals(key)) return s;
        return null;
    }

    LegadoSource findByUrl(String url) {
        if (url == null) return null;
        for (LegadoSource s : sources) if (s.url.equals(url.trim())) return s;
        return null;
    }

    /** Import sources; returns number added plus number updated. */
    int[] addAll(List<LegadoSource> incoming) {
        int added = 0, updated = 0;
        for (LegadoSource s : incoming) {
            LegadoSource old = findByUrl(s.url);
            if (old == null) {
                sources.add(s);
                added++;
            } else {
                int idx = sources.indexOf(old);
                sources.set(idx, s);
                updated++;
            }
        }
        save();
        return new int[]{added, updated};
    }

    void setEnabled(String key, boolean value) {
        LegadoSource s = find(key);
        if (s == null) return;
        s.enabled = value;
        save();
    }

    void remove(String key) {
        LegadoSource s = find(key);
        if (s == null) return;
        sources.remove(s);
        sp.edit().remove("cookie_" + key).remove("var_" + key)
                .remove("login_v1_" + key).commit();
        save();
    }

    String exportJson() {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < sources.size(); i++) {
            if (i > 0) b.append(',');
            String raw = sources.get(i).raw;
            b.append(raw == null || raw.trim().isEmpty()
                    ? LegadoSource.stringify(toMap(sources.get(i))) : raw);
        }
        return b.append(']').toString();
    }

    private Map<String, Object> toMap(LegadoSource s) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("bookSourceUrl", s.url);
        m.put("bookSourceName", s.name);
        m.put("bookSourceGroup", s.group);
        m.put("bookSourceType", s.type);
        m.put("enabled", s.enabled);
        m.put("enabledExplore", s.enabledExplore);
        m.put("header", s.header);
        m.put("jsLib", s.jsLib);
        m.put("exploreUrl", s.exploreUrl);
        m.put("searchUrl", s.searchUrl);
        if (!s.ruleSearch.isEmpty()) m.put("ruleSearch", LegadoSource.parseObject(s.ruleSearch));
        if (!s.ruleExplore.isEmpty()) m.put("ruleExplore", LegadoSource.parseObject(s.ruleExplore));
        if (!s.ruleBookInfo.isEmpty()) m.put("ruleBookInfo", LegadoSource.parseObject(s.ruleBookInfo));
        if (!s.ruleToc.isEmpty()) m.put("ruleToc", LegadoSource.parseObject(s.ruleToc));
        if (!s.ruleContent.isEmpty()) m.put("ruleContent", LegadoSource.parseObject(s.ruleContent));
        return m;
    }

    String cookie(String key) {
        String v = sp.getString("cookie_" + key, "");
        return v == null ? "" : v;
    }

    void mergeCookies(String key, String header) {
        if (header == null || header.trim().isEmpty()) return;
        String current = cookie(key);
        Map<String, String> merged = new LinkedHashMap<String, String>();
        parseCookiePairs(current, merged);
        parseCookiePairs(header, merged);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : merged.entrySet()) {
            if (b.length() > 0) b.append("; ");
            b.append(e.getKey()).append('=').append(e.getValue());
        }
        sp.edit().putString("cookie_" + key, b.toString()).commit();
    }

    void setCookie(String key, String value) {
        sp.edit().putString("cookie_" + key, value == null ? "" : value).commit();
    }

    private static void parseCookiePairs(String header, Map<String, String> out) {
        if (header == null) return;
        for (String part : header.split(";")) {
            int i = part.indexOf('=');
            if (i <= 0) continue;
            String k = part.substring(0, i).trim();
            if (k.toLowerCase().equals("path") || k.toLowerCase().equals("domain")
                    || k.toLowerCase().equals("expires") || k.toLowerCase().equals("secure")) continue;
            out.put(k, part.substring(i + 1).trim());
        }
    }

    String variable(String key, String name) {
        return sp.getString("var_" + key + "_" + name, "");
    }

    void setVariable(String key, String name, String value) {
        sp.edit().putString("var_" + key + "_" + name, value == null ? "" : value).commit();
    }

    /** 返回自动落盘的活变量表：书源规则里的 @put:{...} 才能跨 search/toc/content 生效。 */
    Map<String, String> variables(final String key) {
        final boolean[] ready = {false};
        final Map<String, String> out = new LinkedHashMap<String, String>() {
            @Override public String put(String k, String v) {
                String old = super.put(k, v);
                if (ready[0]) saveVariables(key, this);
                return old;
            }
        };
        String json = sp.getString("vars_v1_" + key, "");
        if (json != null && !json.isEmpty()) {
            try {
                Map<String, Object> m = LiteJson.asObject(LiteJson.parse(json));
                if (m != null) for (Map.Entry<String, Object> e : m.entrySet())
                    out.put(e.getKey(), LegadoSource.str(e.getValue()));
            } catch (Exception ignored) {}
        }
        ready[0] = true;
        return out;
    }

    /** 写入规则引擎实际读取的 vars_v1 变量表。 */
    void setVariableV1(String key, String name, String value) {
        variables(key).put(name, value);
    }

    void saveVariables(String key, Map<String, String> vars) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            if (!first) b.append(',');
            first = false;
            LegadoSource.quote(e.getKey(), b);
            b.append(':');
            LegadoSource.quote(e.getValue() == null ? "" : e.getValue(), b);
        }
        sp.edit().putString("vars_v1_" + key, b.append('}').toString()).commit();
    }
}
