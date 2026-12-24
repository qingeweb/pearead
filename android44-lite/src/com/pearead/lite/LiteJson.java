package com.pearead.lite;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 JSON 解析器，仅支持对象/数组/字符串/数字/布尔/null。
 * 只用 JDK 标准类，兼容 Android API 19，供 4.4 lite版导入书架使用。
 */
final class LiteJson {
    static class ParseException extends Exception {
        ParseException(String m) { super(m); }
    }

    private final String s;
    private final int end;
    private int i;

    private LiteJson(String s, int start, int end) {
        this.s = s;
        this.i = start;
        this.end = end;
    }

    static Object parse(String text) throws ParseException {
        return parse(text, 0, text.length());
    }

    /** 仅解析 [start, end) 区间：槽正文直接在外层 JSON 原文上解析，省掉 1.2MB body 子串复制。 */
    static Object parse(String text, int start, int end) throws ParseException {
        LiteJson p = new LiteJson(text, start, end);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i != end) throw new ParseException("尾部有多余内容 @" + p.i);
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asObject(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> asArray(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }

    static int num(Object o, int def) {
        if (o instanceof Number) return ((Number) o).intValue();
        return def;
    }

    static double dbl(Object o, double def) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        return def;
    }

    private void ws() {
        while (i < end) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') i++;
            else break;
        }
    }

    private Object value() throws ParseException {
        if (i >= end) throw new ParseException("意外的结尾");
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (c == 't' && s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
        if (c == 'f' && s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        if (c == 'n' && s.startsWith("null", i)) { i += 4; return null; }
        return number();
    }

    private Map<String, Object> object() throws ParseException {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        i++; // {
        ws();
        if (i < end && s.charAt(i) == '}') { i++; return m; }
        while (i < end) {
            ws();
            if (i >= end || s.charAt(i) != '"') throw new ParseException("对象键 @" + i);
            String key = string();
            ws();
            if (i >= end || s.charAt(i) != ':') throw new ParseException("缺少冒号 @" + i);
            i++;
            ws();
            m.put(key, value());
            ws();
            if (i >= end) throw new ParseException("对象未闭合");
            char c = s.charAt(i++);
            if (c == '}') break;
            if (c != ',') throw new ParseException("对象分隔符错误 @" + (i - 1));
        }
        return m;
    }

    private List<Object> array() throws ParseException {
        List<Object> a = new ArrayList<Object>();
        i++; // [
        ws();
        if (i < end && s.charAt(i) == ']') { i++; return a; }
        while (i < end) {
            ws();
            a.add(value());
            ws();
            if (i >= end) throw new ParseException("数组未闭合");
            char c = s.charAt(i++);
            if (c == ']') break;
            if (c != ',') throw new ParseException("数组分隔符错误 @" + (i - 1));
        }
        return a;
    }

    private String string() throws ParseException {
        // 快路径：绝大多数 JSON 字符串无转义，直接 substring 省掉逐字符 append 与 StringBuilder 分配
        int start = ++i; // opening quote
        while (i < end) {
            char c = s.charAt(i);
            if (c == '"') {
                String out = s.substring(start, i);
                i++;
                return out;
            }
            if (c == '\\') break;
            i++;
        }
        if (i >= end) throw new ParseException("字符串未闭合");
        StringBuilder b = new StringBuilder();
        b.append(s, start, i); // 到第一个反斜杠为止的原文
        while (i < end) {
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                if (i >= end) throw new ParseException("转义未结束");
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'u':
                        if (i + 4 > end) throw new ParseException("unicode 转义不完整");
                        try {
                            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw new ParseException("unicode 转义非法");
                        }
                        i += 4;
                        break;
                    default: throw new ParseException("未知转义 \\" + e);
                }
            } else {
                b.append(c);
            }
        }
        throw new ParseException("字符串未闭合");
    }

    private Number number() throws ParseException {
        int start = i;
        if (i < end && (s.charAt(i) == '-' || s.charAt(i) == '+')) i++;
        boolean decimal = false;
        while (i < end) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' ||
                    ((c == '-' || c == '+') && (s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E'))) {
                if (c == '.' || c == 'e' || c == 'E') decimal = true;
                i++;
            } else break;
        }
        if (start == i) throw new ParseException("期望数字 @" + i);
        String n = s.substring(start, i);
        try {
            // 注意：不能用 `decimal ? Double.valueOf(n) : Long.valueOf(n)`——
            // Java 三元运算符会把 Double/Long 统一提升为 double，再装箱回 Double，
            // 导致所有整数都变成 x.0（如 code:0 → 0.0、bookId → 科学记数法精度丢失），
            // 进而使 FanqieApi 的 "0".equals(code) 失败、签名通道回落试读。
            if (decimal) return Double.valueOf(n);
            return Long.valueOf(n);
        } catch (NumberFormatException ex) {
            // 超出 long 的整数（极少见）退回 Double，避免整体解析失败
            try { return Double.valueOf(n); }
            catch (NumberFormatException ex2) { throw new ParseException("数字非法: " + n); }
        }
    }

    private LiteJson() { throw new AssertionError(); }
}
