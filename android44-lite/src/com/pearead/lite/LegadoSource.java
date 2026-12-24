package com.pearead.lite;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Legado 3.0 book source model (mirrors main app's LegadoBookSource).
 * Unknown top-level fields are preserved in [raw] so exported sources
 * round-trip community metadata without loss.
 */
final class LegadoSource {
    String url = "";
    String name = "";
    String group = "";
    int type = 0;
    boolean enabled = true;
    boolean enabledExplore = true;
    String header = "";
    String jsLib = "";
    String loginUrl = "";
    String loginUi = "";
    String loginCheckJs = "";
    String exploreUrl = "";
    String searchUrl = "";
    String bookUrlPattern = "";
    int respondTime = 180000;
    int weight = 0;
    String comment = "";

    String ruleExplore = "";
    String ruleSearch = "";
    String ruleBookInfo = "";
    String ruleToc = "";
    String ruleContent = "";

    /** Original JSON text, used for lossless export. */
    String raw = "";

    String key() {
        String h = Crdt.sha256Hex(Crdt.utf8(url.trim()));
        return "legado_" + (h.length() >= 16 ? h.substring(0, 16) : h);
    }

    /** 改名并同步写回 raw，否则 LegadoStore.save() 仍会保存旧名字。 */
    void rename(String newName) {
        name = newName;
        try {
            Map<String, Object> m = LiteJson.asObject(LiteJson.parse(raw));
            if (m != null) {
                m.put("bookSourceName", newName);
                raw = stringify(m);
            }
        } catch (Exception ignored) {}
    }

    boolean supportsSearch() {
        if (!enabled || searchUrl.trim().isEmpty()) return false;
        Map<String, Object> r = LiteJson.asObject(parseObject(ruleSearch));
        return r != null && s(r.get("bookList")).length() > 0;
    }

    boolean supportsExplore() {
        return enabled && enabledExplore && exploreUrl.trim().length() > 0;
    }

    boolean supportsToc() {
        Map<String, Object> r = LiteJson.asObject(parseObject(ruleToc));
        return r != null && s(r.get("chapterList")).length() > 0;
    }

    static LegadoSource fromJson(Map<String, Object> j) {
        if (j == null) return null;
        LegadoSource s = new LegadoSource();
        s.url = str(j.get("bookSourceUrl"));
        s.name = str(j.get("bookSourceName"));
        if (s.url.trim().isEmpty() || s.name.trim().isEmpty()) return null;
        s.group = str(j.get("bookSourceGroup"));
        s.type = num(j.get("bookSourceType"), 0);
        s.enabled = bool(j.get("enabled"), true);
        s.enabledExplore = bool(j.get("enabledExplore"), true);
        s.header = str(j.get("header"));
        s.jsLib = str(j.get("jsLib"));
        s.loginUrl = str(j.get("loginUrl"));
        s.loginUi = str(j.get("loginUi"));
        s.loginCheckJs = str(j.get("loginCheckJs"));
        s.exploreUrl = str(j.get("exploreUrl"));
        s.searchUrl = str(j.get("searchUrl"));
        s.bookUrlPattern = str(j.get("bookUrlPattern"));
        s.respondTime = num(j.get("respondTime"), 180000);
        s.weight = num(j.get("weight"), 0);
        s.comment = str(j.get("bookSourceComment"));
        s.ruleExplore = ruleText(j.get("ruleExplore"));
        s.ruleSearch = ruleText(j.get("ruleSearch"));
        s.ruleBookInfo = ruleText(j.get("ruleBookInfo"));
        s.ruleToc = ruleText(j.get("ruleToc"));
        s.ruleContent = ruleText(j.get("ruleContent"));
        return s;
    }

    static List<LegadoSource> parseList(String text) throws LiteJson.ParseException {
        List<LegadoSource> out = new ArrayList<LegadoSource>();
        if (text == null) return out;
        String raw = text.trim();
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        Object parsed = LiteJson.parse(raw);
        List<Object> arr = LiteJson.asArray(parsed);
        if (arr == null) {
            Map<String, Object> one = LiteJson.asObject(parsed);
            arr = new ArrayList<Object>();
            if (one != null) arr.add(one);
        }
        for (Object o : arr) {
            Map<String, Object> m = LiteJson.asObject(o);
            LegadoSource src = fromJson(m);
            if (src == null) continue;
            src.raw = stringify(m);
            out.add(src);
        }
        return out;
    }

    /** Parse a rule JSON object back to compact text for the rule engine. */
    static Object parseObject(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        try { return LiteJson.parse(text); }
        catch (Exception e) { return null; }
    }

    private static String ruleText(Object o) {
        return o == null ? "" : stringify(o);
    }

    static String stringify(Object o) {
        StringBuilder b = new StringBuilder();
        write(o, b);
        return b.toString();
    }

    private static void write(Object o, StringBuilder b) {
        if (o == null) { b.append("null"); return; }
        if (o instanceof String) { quote((String) o, b); return; }
        if (o instanceof Number || o instanceof Boolean) { b.append(o.toString()); return; }
        if (o instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(String.valueOf(e.getKey()), b);
                b.append(':');
                write(e.getValue(), b);
            }
            b.append('}');
            return;
        }
        if (o instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object v : (List<?>) o) {
                if (!first) b.append(',');
                first = false;
                write(v, b);
            }
            b.append(']');
            return;
        }
        quote(o.toString(), b);
    }

    static void quote(String v, StringBuilder b) {
        b.append('"');
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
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
        b.append('"');
    }

    static String str(Object o) { return o instanceof String ? (String) o : ""; }
    static int num(Object o, int def) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o instanceof String) {
            try { return Integer.parseInt(((String) o).trim()); } catch (Exception ignored) {}
        }
        return def;
    }
    static boolean bool(Object o, boolean def) {
        if (o instanceof Boolean) return (Boolean) o;
        if (o instanceof Number) return ((Number) o).intValue() != 0;
        if (o instanceof String) {
            String v = ((String) o).trim().toLowerCase(Locale.US);
            if (v.equals("true") || v.equals("1")) return true;
            if (v.equals("false") || v.equals("0")) return false;
        }
        return def;
    }
    static String s(Object o) { return o instanceof String ? (String) o : ""; }

    /** Deep copy via JSON so callers can safely mutate rule objects. */
    static Map<String, Object> rules(String json) {
        Object o = parseObject(json);
        Map<String, Object> m = LiteJson.asObject(o);
        return m == null ? new LinkedHashMap<String, Object>() : m;
    }
}
