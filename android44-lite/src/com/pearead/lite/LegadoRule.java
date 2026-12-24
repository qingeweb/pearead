package com.pearead.lite;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Legado rule evaluator for Android 4.4.
 * Supports CSS/jsoup selectors and Legado shorthand, JSONPath, XPath subset,
 * regex post-processing, variables, combinators and JS segments via Rhino.
 */
final class LegadoRule {

    static final class Ctx {
        LegadoSource source;
        LegadoStore store;
        LegadoHttp http;
        LegadoJs js;
        String baseUrl = "";
        String key = "";
        int page = 1;
        String content = "";
        Object result = "";
        /** JSONPath 取出的对象/数组元素字符串；@js: 中需要当成 JS 对象而非原始字符串。 */
        final java.util.Set<String> jsonElements = new java.util.HashSet<String>();
        Map<String, String> vars = new LinkedHashMap<String, String>();
        Map<String, String> bookFields = new LinkedHashMap<String, String>();
        Map<String, String> chapterFields = new LinkedHashMap<String, String>();

        String get(String k) { return vars.get(k) == null ? "" : vars.get(k); }
    }

    private static final String[] TERMINALS = {
        "text", "textnodes", "owntext", "html", "all",
        "href", "src", "data-src", "data-original", "content", "title", "alt", "value"
    };

    // ---------------------------------------------------------------- public API

    List<String> evalElements(String raw, String content, Ctx ctx) {
        List<String> out = new ArrayList<String>();
        if (raw == null || raw.trim().isEmpty()) return out;
        Put put = extractPut(raw);
        for (Map.Entry<String, String> e : put.map.entrySet()) {
            ctx.vars.put(e.getKey(), evalString(e.getValue(), content, ctx, false));
        }
        if (put.body.isEmpty()) return out;
        ctx.jsonElements.clear();

        List<Segment> segs = splitSegments(put.body);
        Object current = content;
        for (int i = 0; i < segs.size(); i++) {
            Segment seg = segs.get(i);
            if (seg.isJs) {
                ctx.result = current;
                current = ctx.js.eval(seg.text, ctx);
            } else {
                List<String> items = evalElementsNoJs(seg.text, current, ctx);
                boolean nextJs = i + 1 < segs.size() && segs.get(i + 1).isJs;
                current = (i == segs.size() - 1 && !nextJs) ? items
                        : join(items, "\n");
            }
        }
        if (current instanceof List) {
            for (Object o : (List<?>) current) {
                String s = o == null ? "" : o.toString();
                if (!s.isEmpty()) out.add(s);
            }
        } else if (current != null && !current.toString().isEmpty()) {
            out.add(current.toString());
        }
        return out;
    }

    String evalString(String raw, String content, Ctx ctx, boolean isUrl) {
        if (raw == null || raw.trim().isEmpty()) return "";
        Put put = extractPut(raw);
        for (Map.Entry<String, String> e : put.map.entrySet()) {
            ctx.vars.put(e.getKey(), evalString(e.getValue(), content, ctx, false));
        }
        if (put.body.isEmpty()) return "";

        List<Segment> segs = splitSegments(put.body);
        Object current = content;
        for (int i = 0; i < segs.size(); i++) {
            Segment seg = segs.get(i);
            if (seg.isJs) {
                ctx.result = current;
                current = ctx.js.eval(seg.text, ctx);
            } else if (seg.text.contains("{{") && seg.text.contains("}}")) {
                current = resolveBraces(seg.text, current, ctx);
            } else {
                boolean last = i == segs.size() - 1;
                List<String> list = evalStringListNoJs(seg.text, current, ctx,
                        isUrl && last);
                current = join(list, "\n");
            }
        }
        String out = current == null ? "" : current.toString().trim();
        out = replaceGet(out, ctx);
        if (isUrl && !out.isEmpty()) out = LegadoHttp.resolve(ctx.baseUrl, out);
        return out;
    }

    /** 兼容社区书源直接写在 URL 里的 @get:{bid} / @get:bid 变量引用。 */
    private static String replaceGet(String s, Ctx ctx) {
        if (s == null || s.indexOf("@get:") < 0) return s == null ? "" : s;
        Pattern p = Pattern.compile("@get:\\{?([A-Za-z0-9_]+)\\}?");
        Matcher m = p.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String v = ctx.get(m.group(1));
            m.appendReplacement(b, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(b);
        return b.toString();
    }

    List<String> evalStringList(String raw, String content, Ctx ctx, boolean isUrl) {
        if (raw == null || raw.trim().isEmpty()) return new ArrayList<String>();
        Put put = extractPut(raw);
        for (Map.Entry<String, String> e : put.map.entrySet()) {
            ctx.vars.put(e.getKey(), evalString(e.getValue(), content, ctx, false));
        }
        if (put.body.isEmpty()) return new ArrayList<String>();

        List<Segment> segs = splitSegments(put.body);
        Object current = content;
        for (int i = 0; i < segs.size(); i++) {
            Segment seg = segs.get(i);
            if (seg.isJs) {
                ctx.result = current;
                current = ctx.js.eval(seg.text, ctx);
            } else {
                boolean last = i == segs.size() - 1;
                current = evalStringListNoJs(seg.text, current, ctx, isUrl && last);
            }
        }
        List<String> out = new ArrayList<String>();
        if (current instanceof List) {
            for (Object o : (List<?>) current) if (o != null && !o.toString().isEmpty()) out.add(replaceGet(o.toString(), ctx));
        } else if (current != null && !current.toString().isEmpty()) {
            out.add(replaceGet(current.toString(), ctx));
        }
        return out;
    }

    // ---------------------------------------------------------------- segments

    private static final class Put { String body; Map<String, String> map = new LinkedHashMap<String, String>(); }
    private static final class Segment { boolean isJs; String text; }

    private static Put extractPut(String rule) {
        Put p = new Put();
        String out = rule;
        int at = out.indexOf("@put:{");
        while (at >= 0) {
            int end = out.indexOf('}', at + 6);
            if (end < 0) break;
            String body = out.substring(at + 6, end);
            for (String part : body.split(",")) {
                int c = part.indexOf(':');
                if (c > 0) {
                    String k = part.substring(0, c).trim().replace("\"", "");
                    String v = part.substring(c + 1).trim().replace("\"", "");
                    if (!k.isEmpty()) p.map.put(k, v);
                }
            }
            out = out.substring(0, at) + out.substring(end + 1);
            at = out.indexOf("@put:{");
        }
        p.body = out.trim();
        return p;
    }

    private static List<Segment> splitSegments(String rule) {
        List<Segment> out = new ArrayList<Segment>();
        Pattern tag = Pattern.compile("<js>([\\s\\S]*?)</js>", Pattern.CASE_INSENSITIVE);
        Matcher m = tag.matcher(rule);
        int cursor = 0;
        boolean hadTag = false;
        while (m.find()) {
            hadTag = true;
            appendPlain(out, rule.substring(cursor, m.start()));
            String js = m.group(1).trim();
            if (!js.isEmpty()) { Segment s = new Segment(); s.isJs = true; s.text = js; out.add(s); }
            cursor = m.end();
        }
        if (hadTag) {
            appendPlain(out, rule.substring(cursor));
            return out;
        }
        appendPlain(out, rule);
        return out;
    }

    private static void appendPlain(List<Segment> out, String text) {
        String t = text.trim();
        if (t.isEmpty()) return;
        int idx = t.indexOf("@js:");
        if (idx < 0) { Segment s = new Segment(); s.text = t; out.add(s); return; }
        appendPlain(out, t.substring(0, idx));
        String js = t.substring(idx + 4).trim();
        if (!js.isEmpty()) { Segment s = new Segment(); s.isJs = true; s.text = js; out.add(s); }
    }

    private static String join(List<String> list, String sep) {
        StringBuilder b = new StringBuilder();
        for (String s : list) {
            if (b.length() > 0) b.append(sep);
            b.append(s);
        }
        return b.toString();
    }

    // ---------------------------------------------------------------- templates

    private String resolveBraces(String template, Object content, Ctx ctx) {
        Pattern p = Pattern.compile("\\{\\{([\\s\\S]*?)\\}\\}");
        Matcher m = p.matcher(template);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            b.append(template, last, m.start());
            String inner = m.group(1).trim();
            String val;
            if (inner.startsWith("@get:")) {
                val = ctx.get(inner.substring(5).trim().replace("{", "").replace("}", ""));
            } else if (inner.equals("key")) {
                val = ctx.key;
            } else if (inner.equals("page")) {
                val = String.valueOf(ctx.page);
            } else if (inner.equals("baseUrl")) {
                val = ctx.baseUrl;
            } else if (inner.startsWith("@@")) {
                val = evalString(inner.substring(2), content.toString(), ctx, false);
            } else if (ctx.vars.containsKey(inner)) {
                val = ctx.get(inner);
            } else if (inner.startsWith("$.") || inner.startsWith("//")
                    || inner.startsWith("@css:") || inner.startsWith("@Json:")) {
                val = evalString(inner, content.toString(), ctx, false);
            } else {
                ctx.result = content;
                Object r = ctx.js.eval(inner, ctx);
                val = r == null ? "" : r.toString();
            }
            b.append(val);
            last = m.end();
        }
        b.append(template.substring(last));
        return b.toString();
    }

    // ---------------------------------------------------------------- elements

    private List<String> evalElementsNoJs(String rule, Object content, Ctx ctx) {
        List<String> out = new ArrayList<String>();
        String r = rule.trim();
        if (r.isEmpty()) return out;
        boolean reverse = r.startsWith("-") && !r.startsWith("--");
        if (reverse) r = r.substring(1).trim();

        List<String> parts = splitTopLevel(r);
        String op = parts.size() > 1 ? parts.get(0) : "";
        if ("&&".equals(op)) {
            for (int i = 1; i < parts.size(); i++) out.addAll(evalElementsSingle(parts.get(i), content, ctx));
        } else if ("||".equals(op)) {
            for (int i = 1; i < parts.size(); i++) {
                List<String> c = evalElementsSingle(parts.get(i), content, ctx);
                if (!c.isEmpty()) { out.addAll(c); break; }
            }
        } else if ("%%".equals(op)) {
            List<List<String>> lists = new ArrayList<List<String>>();
            for (int i = 1; i < parts.size(); i++) lists.add(evalElementsSingle(parts.get(i), content, ctx));
            out.addAll(interleave(lists));
        } else {
            out.addAll(evalElementsSingle(r, content, ctx));
        }
        if (reverse) { List<String> rev = new ArrayList<String>(); for (int i = out.size() - 1; i >= 0; i--) rev.add(out.get(i)); return rev; }
        return out;
    }

    private List<String> evalElementsSingle(String rule, Object content, Ctx ctx) {
        List<String> out = new ArrayList<String>();
        String r = rule.trim();
        if (r.isEmpty()) return out;
        String raw = rawString(content);

        if (r.startsWith("$.") || r.startsWith("$[") || r.startsWith("@Json:")) {
            String expr = r.startsWith("@Json:") ? r.substring(6).trim() : r;
            return jsonPath(raw, expr, true, ctx);
        }
        if (r.startsWith("//") || r.startsWith("@XPath:")) {
            String expr = r.startsWith("@XPath:") ? r.substring(7).trim() : r;
            return xpath(raw, expr, true);
        }
        if (r.startsWith(":") && r.length() > 1) {
            try {
                Matcher m = Pattern.compile(r.substring(1), Pattern.DOTALL).matcher(raw);
                while (m.find()) out.add(m.group());
            } catch (Exception ignored) {}
            return out;
        }

        String css = r.startsWith("@css:") ? r.substring(5).trim() : r;
        RegexOp ro = splitRegex(css);
        List<Element> nodes = selectElements(raw, ro.main);
        for (Element e : nodes) {
            String v = e.outerHtml();
            if (ro.pattern != null && !ro.pattern.isEmpty()) v = applyRegex(v, ro);
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    // ---------------------------------------------------------------- strings

    private List<String> evalStringListNoJs(String rule, Object content, Ctx ctx, boolean isUrl) {
        List<String> out = new ArrayList<String>();
        String r = rule.trim();
        if (r.isEmpty()) return out;
        if (r.startsWith("@get:")) {
            String v = ctx.get(r.substring(5).trim().replace("{", "").replace("}", ""));
            if (!v.isEmpty()) out.add(v);
            return out;
        }
        List<String> parts = splitTopLevel(r);
        String op = parts.size() > 1 ? parts.get(0) : "";
        if ("&&".equals(op)) {
            for (int i = 1; i < parts.size(); i++) out.addAll(evalStringListSingle(parts.get(i), content, ctx, isUrl));
        } else if ("||".equals(op)) {
            for (int i = 1; i < parts.size(); i++) {
                List<String> c = evalStringListSingle(parts.get(i), content, ctx, isUrl);
                if (!c.isEmpty() && c.get(0).length() > 0) return c;
            }
        } else if ("%%".equals(op)) {
            List<List<String>> lists = new ArrayList<List<String>>();
            for (int i = 1; i < parts.size(); i++) lists.add(evalStringListSingle(parts.get(i), content, ctx, isUrl));
            out.addAll(interleave(lists));
        } else {
            out.addAll(evalStringListSingle(r, content, ctx, isUrl));
        }
        if (isUrl) {
            List<String> resolved = new ArrayList<String>();
            for (String u : out) {
                String v = LegadoHttp.resolve(ctx.baseUrl, u);
                if (!v.isEmpty()) resolved.add(v);
            }
            return resolved;
        }
        return out;
    }

    private List<String> evalStringListSingle(String rule, Object content, Ctx ctx, boolean isUrl) {
        List<String> out = new ArrayList<String>();
        String r = rule.trim();
        if (r.isEmpty()) return out;
        String raw = rawString(content);
        RegexOp ro = splitRegex(r);
        String main = ro.main;

        List<String> values = new ArrayList<String>();
        if (main.isEmpty()) {
            values.add(raw);
        } else if (main.startsWith("$.") || main.startsWith("$[") || main.startsWith("@Json:")) {
            String expr = main.startsWith("@Json:") ? main.substring(6).trim() : main;
            values = jsonPath(raw, expr, false, ctx);
        } else if (main.startsWith("//") || main.startsWith("@XPath:")) {
            String expr = main.startsWith("@XPath:") ? main.substring(7).trim() : main;
            values = xpath(raw, expr, false);
        } else if (looksLikeJsonKey(raw, main)) {
            values = jsonPath(raw, "$." + main, false, ctx);
        } else {
            String css = main.startsWith("@css:") ? main.substring(5).trim() : main;
            values = cssValue(raw, css);
        }

        if (ro.pattern != null && !ro.pattern.isEmpty()) {
            List<String> filtered = new ArrayList<String>();
            for (String v : values) {
                String a = applyRegex(v, ro);
                if (!a.isEmpty()) filtered.add(a);
            }
            values = filtered;
        }
        for (String v : values) out.add(v.trim());
        if (isUrl) {
            List<String> resolved = new ArrayList<String>();
            for (String u : out) {
                String v = LegadoHttp.resolve(ctx.baseUrl, u);
                if (!v.isEmpty()) resolved.add(v);
            }
            return resolved;
        }
        return out;
    }

    private static String rawString(Object content) {
        return content == null ? "" : (content instanceof String ? (String) content : LegadoSource.stringify(content));
    }

    private static boolean looksLikeJsonKey(String raw, String rule) {
        String t = raw.trim();
        if (!t.startsWith("{") && !t.startsWith("[")) return false;
        return rule.matches("[a-zA-Z0-9_.\\[\\]]+")
                && !rule.startsWith("class.") && !rule.startsWith("tag.") && !rule.startsWith("id.");
    }

    // ---------------------------------------------------------------- jsoup CSS

    private static List<Element> rootElements(Document doc) {
        List<Element> out = new ArrayList<Element>();
        Element body = doc.body();
        if (body == null) return out;
        if (body.children().size() == 1) out.add(body.child(0));
        else out.add(body);
        return out;
    }

    private static List<Element> selectElements(String html, String chain) {
        Document doc = Jsoup.parse(html);
        List<Element> current = rootElements(doc);
        if (chain.trim().isEmpty()) return current;
        String[] steps = chain.split("@");
        for (String rawStep : steps) {
            String step = rawStep.trim();
            if (step.isEmpty()) continue;
            int exclude = -1;
            int single = Integer.MIN_VALUE;
            int sliceFrom = Integer.MIN_VALUE, sliceTo = Integer.MIN_VALUE;
            Matcher slice = Pattern.compile("\\[(-?\\d*):(-?\\d*)\\]$").matcher(step);
            if (slice.find()) {
                step = step.substring(0, slice.start()).trim();
                try {
                    sliceFrom = slice.group(1).isEmpty() ? 0 : Integer.parseInt(slice.group(1));
                    sliceTo = slice.group(2).isEmpty() ? 999999 : Integer.parseInt(slice.group(2));
                } catch (Exception ignored) {}
            }
            Matcher excl = Pattern.compile("!([0-9:,-]+)$").matcher(step);
            if (excl.find()) {
                step = step.substring(0, excl.start()).trim();
                try { exclude = Integer.parseInt(excl.group(1).split("[-,:]")[0]); } catch (Exception ignored) {}
            }
            Matcher idx = Pattern.compile("^(.+?)\\.(-?\\d+)$").matcher(step);
            if (idx.find()) {
                step = idx.group(1).trim();
                try { single = Integer.parseInt(idx.group(2)); } catch (Exception ignored) {}
            }
            String selector = step;
            if (step.startsWith("class.")) selector = "." + step.substring(6).trim().replace(" ", ".");
            else if (step.startsWith("id.")) selector = "#" + step.substring(3).trim();
            else if (step.startsWith("tag.")) selector = step.substring(4).trim();
            else if (step.startsWith("text.")) {
                String needle = step.substring(5);
                List<Element> found = new ArrayList<Element>();
                for (Element r : current) {
                    Elements all = r.select("*");
                    for (int i = 0; i < all.size(); i++) if (all.get(i).text().contains(needle)) found.add(all.get(i));
                }
                current = found;
                continue;
            }

            List<Element> next = new ArrayList<Element>();
            for (Element r : current) {
                if (step.equals("children")) {
                    Elements kids = r.children();
                    for (int i = 0; i < kids.size(); i++) next.add(kids.get(i));
                    continue;
                }
                try {
                    Elements found = r.select(selector);
                    for (int i = 0; i < found.size(); i++) next.add(found.get(i));
                } catch (Exception ignored) {}
                if (selector.matches("[a-zA-Z][\\w-]*") && r.tagName().equalsIgnoreCase(selector)) next.add(r);
            }
            current = next;
            if (exclude >= 0 && exclude < current.size()) current.remove(exclude);
            if (sliceFrom != Integer.MIN_VALUE && !current.isEmpty()) {
                int len = current.size();
                int a = sliceFrom < 0 ? len + sliceFrom : sliceFrom;
                int b = sliceTo < 0 ? len + sliceTo : Math.min(len, sliceTo + 1);
                a = Math.max(0, Math.min(a, len));
                b = Math.max(a, Math.min(b, len));
                current = new ArrayList<Element>(current.subList(a, b));
            }
            if (single != Integer.MIN_VALUE) {
                int i = single < 0 ? current.size() + single : single;
                if (i >= 0 && i < current.size()) {
                    Element one = current.get(i);
                    current = new ArrayList<Element>();
                    current.add(one);
                } else current = new ArrayList<Element>();
            }
            if (current.isEmpty()) break;
        }
        return current;
    }

    private static List<String> cssValue(String html, String rule) {
        List<String> out = new ArrayList<String>();
        String[] parts = rule.split("@");
        List<String> steps = new ArrayList<String>();
        String extractor = "text";
        if (parts.length == 1 && isTerminal(parts[0])) {
            extractor = parts[0].trim();
        } else if (parts.length >= 2 && isTerminal(parts[parts.length - 1])) {
            extractor = parts[parts.length - 1].trim();
            for (int i = 0; i < parts.length - 1; i++) steps.add(parts[i]);
        } else {
            for (String p : parts) steps.add(p);
        }
        StringBuilder chain = new StringBuilder();
        for (String s : steps) { if (chain.length() > 0) chain.append('@'); chain.append(s.trim()); }
        List<Element> nodes = selectElements(html, chain.toString().trim());
        for (Element e : nodes) {
            String v = extract(e, extractor);
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private static boolean isTerminal(String s) {
        String t = s.trim().toLowerCase(Locale.US);
        for (String x : TERMINALS) if (x.equals(t)) return true;
        return false;
    }

    private static String extract(Element e, String key) {
        String k = key.trim().toLowerCase(Locale.US);
        if ("text".equals(k)) return e.text().trim();
        if ("owntext".equals(k)) return e.ownText().trim();
        if ("textnodes".equals(k)) {
            StringBuilder b = new StringBuilder();
            for (org.jsoup.nodes.Node n : e.childNodes()) {
                if (n instanceof org.jsoup.nodes.TextNode) {
                    String t = ((org.jsoup.nodes.TextNode) n).getWholeText().trim();
                    if (!t.isEmpty()) { if (b.length() > 0) b.append('\n'); b.append(t); }
                }
            }
            return b.toString();
        }
        if ("html".equals(k)) return e.html().trim();
        if ("all".equals(k)) return e.outerHtml().trim();
        return e.attr(key.trim());
    }

    // ---------------------------------------------------------------- JSONPath

    private static List<String> jsonPath(String raw, String expr, boolean asElements, Ctx ctx) {
        List<String> out = new ArrayList<String>();
        try {
            Object root = LiteJson.parse(raw);
            String path = expr.startsWith("@Json:") ? expr.substring(6).trim() : expr;
            if (path.startsWith("$")) path = path.substring(1);
            List<Object> tokens = new ArrayList<Object>();
            Matcher m = Pattern.compile("([^.\\[\\]]+|\\[[^\\]]*\\])").matcher(path);
            while (m.find()) tokens.add(m.group(1));
            List<Object> current = new ArrayList<Object>();
            current.add(root);
            for (Object tk : tokens) {
                String t = tk.toString();
                List<Object> next = new ArrayList<Object>();
                if (t.startsWith("[") && t.endsWith("]")) {
                    String inside = t.substring(1, t.length() - 1);
                    if (inside.startsWith("'") || inside.startsWith("\"")) inside = inside.substring(1, inside.length() - 1);
                    for (Object o : current) {
                        if (o instanceof Map) {
                            Object v = ((Map<?, ?>) o).get(inside);
                            if (v != null) next.add(v);
                        } else if (o instanceof List) {
                            if ("*".equals(inside)) next.addAll((List<?>) o);
                            else {
                                try {
                                    int i = Integer.parseInt(inside);
                                    List<?> l = (List<?>) o;
                                    if (i < 0) i += l.size();
                                    if (i >= 0 && i < l.size()) next.add(l.get(i));
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                } else if ("*".equals(t)) {
                    for (Object o : current) {
                        if (o instanceof Map) next.addAll(((Map<?, ?>) o).values());
                        else if (o instanceof List) next.addAll((List<?>) o);
                    }
                } else {
                    for (Object o : current) {
                        if (o instanceof Map) {
                            Object v = ((Map<?, ?>) o).get(t);
                            if (v != null) next.add(v);
                        }
                    }
                }
                current = next;
            }
            for (Object o : current) {
                if (o == null) continue;
                String v;
                if (o instanceof String) v = (String) o;
                else if (asElements) {
                    v = LegadoSource.stringify(o);
                    if (ctx != null) ctx.jsonElements.add(v);
                } else if (o instanceof Map || o instanceof List) v = LegadoSource.stringify(o);
                else v = o.toString();
                out.add(v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    // ---------------------------------------------------------------- XPath subset

    private static List<String> xpath(String html, String expr, boolean asElements) {
        List<String> out = new ArrayList<String>();
        String e = expr.trim();
        if (e.startsWith("@XPath:")) e = e.substring(7).trim();
        String extractor = "";
        Matcher attr = Pattern.compile("/@([A-Za-z_:][\\w:.-]*)\\s*$").matcher(e);
        if (attr.find()) { extractor = attr.group(1); e = e.substring(0, attr.start()); }
        else if (e.endsWith("/text()")) { extractor = "text"; e = e.substring(0, e.length() - 7); }

        StringBuilder css = new StringBuilder();
        String[] steps = e.split("/");
        for (String step : steps) {
            if (step.isEmpty() || step.equals(".") || step.equals("..")) continue;
            String s = step;
            Matcher pred = Pattern.compile("\\[@([^=]+)=['\"]([^'\"]+)['\"]\\]").matcher(s);
            if (pred.find()) {
                s = s.substring(0, pred.start()) + "[" + pred.group(1) + "=\"" + pred.group(2) + "\"]";
            }
            Matcher num = Pattern.compile("\\[(\\d+)\\]$").matcher(s);
            if (num.find()) s = s.substring(0, num.start()) + "." + (Integer.parseInt(num.group(1)) - 1);
            if (css.length() > 0) css.append(' ');
            css.append(s);
        }
        List<Element> nodes = selectElements(html, css.toString().trim());
        for (Element el : nodes) {
            String v = extractor.isEmpty() ? el.outerHtml() : extract(el, extractor);
            if (!v.isEmpty()) out.add(v);
        }
        if (out.isEmpty() && asElements && !html.trim().isEmpty()) out.add(html);
        return out;
    }

    // ---------------------------------------------------------------- combinators

    /** Returns [operator, operand, operand, ...] or [rule] when no top-level op. */
    private static List<String> splitTopLevel(String rule) {
        List<String> out = new ArrayList<String>();
        int depth = 0;
        boolean sq = false, dq = false, esc = false;
        int start = 0;
        String foundOp = "";
        List<String> pieces = new ArrayList<String>();
        for (int i = 0; i < rule.length(); i++) {
            char c = rule.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (c == '\'' && !dq) { sq = !sq; continue; }
            if (c == '"' && !sq) { dq = !dq; continue; }
            if (sq || dq) continue;
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (depth == 0 && i + 1 < rule.length() && c == '&' && rule.charAt(i + 1) == '&') {
                pieces.add(rule.substring(start, i)); foundOp = "&&"; start = i + 2; i++;
            } else if (depth == 0 && i + 1 < rule.length() && c == '|' && rule.charAt(i + 1) == '|') {
                pieces.add(rule.substring(start, i)); foundOp = "||"; start = i + 2; i++;
            } else if (depth == 0 && i + 1 < rule.length() && c == '%' && rule.charAt(i + 1) == '%') {
                pieces.add(rule.substring(start, i)); foundOp = "%%"; start = i + 2; i++;
            }
        }
        if (foundOp.isEmpty()) { out.add(rule); return out; }
        pieces.add(rule.substring(start));
        out.add(foundOp);
        for (String p : pieces) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }

    private static List<String> interleave(List<List<String>> lists) {
        List<String> out = new ArrayList<String>();
        int max = 0;
        for (List<String> l : lists) max = Math.max(max, l.size());
        for (int i = 0; i < max; i++) for (List<String> l : lists) if (i < l.size()) out.add(l.get(i));
        return out;
    }

    // ---------------------------------------------------------------- regex suffix

    private static final class RegexOp {
        String main = "";
        String pattern = "";
        String replacement = "";
        boolean firstOnly = false;
    }

    private static RegexOp splitRegex(String rule) {
        RegexOp op = new RegexOp();
        int i = rule.indexOf("##");
        if (i < 0) { op.main = rule; return op; }
        op.main = rule.substring(0, i).trim();
        String rest = rule.substring(i + 2);
        if (rest.endsWith("###")) { op.firstOnly = true; rest = rest.substring(0, rest.length() - 3); }
        int sep = rest.indexOf("##");
        if (sep < 0) op.pattern = rest;
        else { op.pattern = rest.substring(0, sep); op.replacement = rest.substring(sep + 2); }
        return op;
    }

    private static String applyRegex(String input, RegexOp op) {
        if (op.pattern.isEmpty()) return input;
        try {
            Pattern p = Pattern.compile(op.pattern, Pattern.DOTALL | Pattern.MULTILINE);
            Matcher m = p.matcher(input);
            if (op.firstOnly) {
                if (!m.find()) return "";
                return expand(m, op.replacement);
            }
            StringBuffer b = new StringBuffer();
            while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(expand(m, op.replacement)));
            m.appendTail(b);
            return b.toString();
        } catch (Exception e) { return input; }
    }

    private static String expand(Matcher m, String replacement) {
        Pattern ref = Pattern.compile("\\$(\\d+)");
        Matcher r = ref.matcher(replacement);
        StringBuffer b = new StringBuffer();
        while (r.find()) {
            int idx = 0;
            try { idx = Integer.parseInt(r.group(1)); } catch (Exception ignored) {}
            String v = idx <= m.groupCount() && m.group(idx) != null ? m.group(idx) : "";
            r.appendReplacement(b, Matcher.quoteReplacement(v));
        }
        r.appendTail(b);
        return b.toString();
    }

    static String applyReplaceRegex(String text, String rule) {
        RegexOp op = splitRegex(rule);
        if (op.main.isEmpty()) op.main = text;
        return applyRegex(text, op);
    }

    static List<String> htmlToParagraphs(String html) {
        List<String> out = new ArrayList<String>();
        if (html == null) return out;
        Document doc = Jsoup.parse(html);
        String text = doc.text();
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }
}
