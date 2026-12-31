package com.pearead.lite;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与主程序 lib/services/sync/sync_document.dart 逐字段兼容的 CRDT 核心。
 *
 * - 确定性 JSON（键递归排序）与 sha256 校验和主程序 syncJson() 一致。
 * - SyncDocument.vector/records、SyncVersion(actor,counter,wall,seen,value)、
 *   change() / merge() / visible() 语义完全一致（多值寄存器：并发删除优先，
 *   按业务时间 wall 再按 dot 取最新可见值）。
 * - SyncSlot 文件名 {actor}.{a|b}.json，sequence 奇偶决定槽位。
 *
 * 只用 JDK 标准类，兼容 Android API 19。
 */
final class Crdt {

    static final String ACTOR_PATTERN = "[a-f0-9]{32}";
    static final String SLOT_PATTERN = "[a-f0-9]{32}\\.[ab]\\.json";
    /** 与主程序 sync_document.dart 的 _vector 上限一致（512），避免主程序历史设备槽被 64 上限误拒。 */
    static final int MAX_VECTOR = 512;
    /** 与主程序 sync_document.dart 的 frontier 上限一致（256），避免主程序快照被 64 上限拒收。 */
    static final int MAX_FRONTIER = 256;
    static final long MAX_COUNTER = 9007199254740991L;
    static final long MAX_WALL = 8640000000000000L;

    /** 与 Dart jsonEncode(_sorted(value)) 字节一致的确定性序列化。
     *  直接边排序键边写，不再递归复制整棵 Map/List 树（1.2MB 文档省约一半 CPU 与临时对象）。 */
    static String syncJson(Object value) {
        StringBuilder b = new StringBuilder(4096);
        writeSorted(b, value);
        return b.toString();
    }

    /** 与 syncJson(document.toJson()) 字节一致的专用序列化：
     *  直接写 Document，避免构造整棵临时 Map/List 树与每个 Version.seen 的排序数组。 */
    static String syncJson(Document doc) {
        String[] recKeys = doc.records.keySet().toArray(new String[doc.records.size()]);
        java.util.Arrays.sort(recKeys);
        String[] actorKeys = doc.vector.keySet().toArray(new String[doc.vector.size()]);
        java.util.Arrays.sort(actorKeys);
        long versions = 0;
        for (String k : recKeys) {
            List<Version> vs = doc.records.get(k);
            if (vs != null) versions += vs.size();
        }
        int capacity = (int) Math.min(1 << 24, Math.max(4096, versions * 160L + recKeys.length * 96L + actorKeys.length * 48L));
        StringBuilder b = new StringBuilder(capacity);
        // seen 通常只有 1~2 个键，预计算带引号的 actor 键，按 seen 自身排序输出，
        // 替代每个版本遍历全部 67 个 actorKey 做 HashMap.get（2 万版本省 130 万次查找）。
        String[] quotedActors = new String[actorKeys.length];
        for (int a = 0; a < actorKeys.length; a++) {
            StringBuilder q = new StringBuilder(actorKeys[a].length() + 2);
            quote(q, actorKeys[a]);
            quotedActors[a] = q.toString();
        }
        b.append("{\"records\":{");
        for (int r = 0; r < recKeys.length; r++) {
            if (r > 0) b.append(',');
            quote(b, recKeys[r]);
            b.append(":[");
            List<Version> vs = doc.records.get(recKeys[r]);
            for (int i = 0; i < vs.size(); i++) {
                if (i > 0) b.append(',');
                Version v = vs.get(i);
                b.append("{\"actor\":");
                quote(b, v.actor);
                b.append(",\"counter\":").append(v.counter).append(",\"seen\":");
                String[] seenKeys = v.seen.keySet().toArray(new String[v.seen.size()]);
                int[] seenIdx = new int[seenKeys.length];
                boolean seenInVector = true;
                for (int k = 0; k < seenKeys.length; k++) {
                    seenIdx[k] = java.util.Arrays.binarySearch(actorKeys, seenKeys[k]);
                    if (seenIdx[k] < 0) seenInVector = false;
                }
                if (seenInVector) {
                    java.util.Arrays.sort(seenIdx);
                    b.append('{');
                    for (int k = 0; k < seenIdx.length; k++) {
                        if (k > 0) b.append(',');
                        b.append(quotedActors[seenIdx[k]]).append(':')
                                .append(v.seen.get(actorKeys[seenIdx[k]]).longValue());
                    }
                    b.append('}');
                } else {
                    // 云端残留 seen 含 vector 之外的键时退回通用有序序列化，保证字节一致
                    writeSorted(b, v.seen);
                }
                b.append("},\"value\":");
                if (v.valueJson != null) b.append(strOf(v.valueJson));
                else writeSorted(b, v.value);
                b.append(",\"wall\":").append(v.wall).append('}');
            }
            b.append(']');
        }
        b.append("},\"vector\":{");
        for (int a = 0; a < actorKeys.length; a++) {
            if (a > 0) b.append(',');
            quote(b, actorKeys[a]);
            b.append(':').append(doc.vector.get(actorKeys[a]).longValue());
        }
        b.append("}}");
        return b.toString();
    }

    private static void writeSorted(StringBuilder b, Object v) {
        if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            String[] keys = new String[m.size()];
            int i = 0;
            for (Object k : m.keySet()) keys[i++] = String.valueOf(k);
            java.util.Arrays.sort(keys);
            b.append('{');
            for (int j = 0; j < keys.length; j++) {
                if (j > 0) b.append(',');
                quote(b, keys[j]);
                b.append(':');
                writeSorted(b, m.get(keys[j]));
            }
            b.append('}');
        } else if (v instanceof List) {
            List<?> l = (List<?>) v;
            b.append('[');
            for (int j = 0; j < l.size(); j++) {
                if (j > 0) b.append(',');
                writeSorted(b, l.get(j));
            }
            b.append(']');
        } else {
            write(b, v);
        }
    }

    private static void write(StringBuilder b, Object v) {
        if (v == null) {
            b.append("null");
        } else if (v instanceof String) {
            quote(b, (String) v);
        } else if (v instanceof Boolean) {
            b.append(((Boolean) v) ? "true" : "false");
        } else if (v instanceof Double || v instanceof Float) {
            b.append(dartDouble(((Number) v).doubleValue()));
        } else if (v instanceof Number) {
            b.append(v.toString());
        } else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) b.append(',');
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            boolean first = true;
            for (Object e : (List<?>) v) {
                if (!first) b.append(',');
                first = false;
                write(b, e);
            }
            b.append(']');
        } else {
            quote(b, String.valueOf(v));
        }
    }

    /**
     * Dart double.toString()：永远输出定点小数（不用科学计数法），整数值保留 .0。
     *
     * 关键：主程序用 Dart jsonEncode(double) 生成 body 再算 sha256；Dart 对任意
     * double 都输出十进制定点（如 2.271178741766977e-4 → 0.0002271178741766977）。
     * Java Double.toString() 却对 |x|<1e-3 用指数形式，导致两边 body 字节不同、
     * sha256 校验失败——主程序因此报「有设备的两个快照均不可读」。
     * 这里用 BigDecimal(Double.toString(d)).toPlainString() 精确转成定点，保证字节一致。
     */
    private static String dartDouble(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return "0";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) d) + ".0";
        }
        // 整数值（|d|>=1e15 的大整数也当作 double）保留 .0
        if (d == Math.rint(d)) {
            return new java.math.BigDecimal(Double.toString(d)).toPlainString() + ".0";
        }
        // 非整数：BigDecimal 基于 Double.toString 的最短十进制表示，toPlainString 去掉指数。
        // 例如 "2.271178741766977E-4" -> "0.0002271178741766977"，与 Dart 完全一致。
        return new java.math.BigDecimal(Double.toString(d)).toPlainString();
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        b.append("\\u");
                        String h = Integer.toHexString((int) c);
                        for (int p = h.length(); p < 4; p++) b.append('0');
                        b.append(h);
                    } else {
                        b.append(c); // 非 ASCII 直接输出，交由 UTF-8 编码，与 Dart 一致
                    }
            }
        }
        b.append('"');
    }

    static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s.getBytes();
        }
    }

    private static String strOf(byte[] b) {
        try {
            return new String(b, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return new String(b);
        }
    }

    /** 流式 SHA-256：避免为 700KB 的 slot 正文再分配一份完整 UTF-8 byte[]（1G 运存低配机 OOM 根因之一）。 */
    static String sha256HexOfUtf8(String s) {
        return sha256HexOfUtf8(s, 0, s.length());
    }

    /** 只计算 [start, end) 的 UTF-8 SHA-256，配合槽正文范围解析消除 1.2MB 子串复制。 */
    static String sha256HexOfUtf8(String s, int start, int end) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n = 0;
            for (int i = start; i < end; i++) {
                char c = s.charAt(i);
                if (c < 0x80) {
                    if (n + 1 > buf.length) { md.update(buf, 0, n); n = 0; }
                    buf[n++] = (byte) c;
                } else if (c < 0x800) {
                    if (n + 2 > buf.length) { md.update(buf, 0, n); n = 0; }
                    buf[n++] = (byte) (0xC0 | (c >> 6));
                    buf[n++] = (byte) (0x80 | (c & 0x3F));
                } else if (Character.isHighSurrogate(c) && i + 1 < end
                        && Character.isLowSurrogate(s.charAt(i + 1))) {
                    int cp = Character.toCodePoint(c, s.charAt(++i));
                    if (n + 4 > buf.length) { md.update(buf, 0, n); n = 0; }
                    buf[n++] = (byte) (0xF0 | (cp >> 18));
                    buf[n++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                    buf[n++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                    buf[n++] = (byte) (0x80 | (cp & 0x3F));
                } else {
                    if (n + 3 > buf.length) { md.update(buf, 0, n); n = 0; }
                    buf[n++] = (byte) (0xE0 | (c >> 12));
                    buf[n++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                    buf[n++] = (byte) (0x80 | (c & 0x3F));
                }
            }
            if (n > 0) md.update(buf, 0, n);
            return hexOf(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hexOf(byte[] d) {
        char[] hex = new char[d.length * 2];
        final char[] H = "0123456789abcdef".toCharArray();
        for (int i = 0; i < d.length; i++) {
            int v = d[i] & 0xff;
            hex[i * 2] = H[v >>> 4];
            hex[i * 2 + 1] = H[v & 0xf];
        }
        return new String(hex);
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            char[] hex = new char[d.length * 2];
            final char[] H = "0123456789abcdef".toCharArray();
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xff;
                hex[i * 2] = H[v >>> 4];
                hex[i * 2 + 1] = H[v & 0xf];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 流式按 UTF-8 写入 OutputStream，返回原始 UTF-8 字节数，不额外复制整份 byte[]。 */
    static long writeUtf8(OutputStream out, String s) throws IOException {
        return writeUtf8(out, null, s);
    }

    /** 边编码边可选地喂给 SHA-256，供槽位流式生成使用（out/md 可为空）。 */
    private static long writeUtf8(OutputStream out, MessageDigest md, String s)
            throws IOException {
        byte[] buf = new byte[8192];
        int n = 0;
        long total = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                if (n + 1 > buf.length) { flushUtf8(out, md, buf, n); total += n; n = 0; }
                buf[n++] = (byte) c;
            } else if (c < 0x800) {
                if (n + 2 > buf.length) { flushUtf8(out, md, buf, n); total += n; n = 0; }
                buf[n++] = (byte) (0xC0 | (c >> 6));
                buf[n++] = (byte) (0x80 | (c & 0x3F));
            } else if (Character.isHighSurrogate(c) && i + 1 < s.length()
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                int cp = Character.toCodePoint(c, s.charAt(++i));
                if (n + 4 > buf.length) { flushUtf8(out, md, buf, n); total += n; n = 0; }
                buf[n++] = (byte) (0xF0 | (cp >> 18));
                buf[n++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                buf[n++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                buf[n++] = (byte) (0x80 | (cp & 0x3F));
            } else {
                if (n + 3 > buf.length) { flushUtf8(out, md, buf, n); total += n; n = 0; }
                buf[n++] = (byte) (0xE0 | (c >> 12));
                buf[n++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                buf[n++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        if (n > 0) { flushUtf8(out, md, buf, n); total += n; }
        return total;
    }

    private static void flushUtf8(OutputStream out, MessageDigest md, byte[] buf, int n)
            throws IOException {
        if (out != null) out.write(buf, 0, n);
        if (md != null) md.update(buf, 0, n);
    }

    /** gzip 流式压缩字符串；只有确实变小才返回压缩结果，否则返回 null。 */
    static byte[] gzipIfSmaller(String s) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(65536, s.length() / 8 + 128));
        GZIPOutputStream gz = new GZIPOutputStream(bos, 8192);
        long rawLen;
        try { rawLen = writeUtf8(gz, s); } finally { gz.close(); }
        byte[] out = bos.toByteArray();
        return out.length < rawLen ? out : null;
    }

    /** 可直接读取内部缓冲区的 ByteArrayOutputStream，避免 toByteArray() 再复制一份大快照。 */
    private static final class ByteBuf extends ByteArrayOutputStream {
        ByteBuf(int size) { super(size); }
        byte[] buffer() { return buf; }
        int length() { return count; }
    }

    /** 检测 gzip 头 1f 8b 并流式解压为 UTF-8 文本；非压缩内容直接解码。 */
    static String inflateSlotText(byte[] raw, int max) throws IOException {
        if (raw.length < 2 || raw[0] != 0x1f || raw[1] != (byte) 0x8b) {
            return new String(raw, "UTF-8");
        }
        GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw), 8192);
        ByteBuf bos = new ByteBuf(Math.min(65536, raw.length * 4));
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = gz.read(buf)) != -1) {
                if (bos.size() + n > max) throw new IOException("快照解压后超过大小限制");
                bos.write(buf, 0, n);
            }
        } finally {
            gz.close();
        }
        return new String(bos.buffer(), 0, bos.length(), "UTF-8");
    }

    static String newActor() {
        SecureRandom r = new SecureRandom();
        byte[] b = new byte[16];
        r.nextBytes(b);
        char[] hex = new char[32];
        final char[] H = "0123456789abcdef".toCharArray();
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xff;
            hex[i * 2] = H[v >>> 4];
            hex[i * 2 + 1] = H[v & 0xf];
        }
        return new String(hex);
    }

    /** 定长十六进制校验：String.matches 每次都会重新编译正则，1.2MB 文档含上千个版本时是隐藏 CPU 大头。 */
    static boolean isActor(String s) {
        if (s == null || s.length() != 32) return false;
        for (int i = 0; i < 32; i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    static boolean isSlot(String name) {
        if (name == null || name.length() != 39) return false;
        for (int i = 0; i < 32; i++) {
            char c = name.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return name.charAt(32) == '.' && (name.charAt(33) == 'a' || name.charAt(33) == 'b')
                && name.charAt(34) == '.' && name.charAt(35) == 'j'
                && name.charAt(36) == 's' && name.charAt(37) == 'o' && name.charAt(38) == 'n';
    }

    /** 从 slot 文件原文中取出 "body" 的原始 JSON 片段（即 Dart syncJson(body) 的字节）。 */
    static String rawBody(String text) throws LiteJson.ParseException {
        int[] range = rawBodyRange(text);
        return text.substring(range[0], range[1]);
    }

    /** 返回 body 在原文中的 [start, end) 区间，避免为 1.2MB 正文再复制一份 char[]。 */
    static int[] rawBodyRange(String text) throws LiteJson.ParseException {
        int idx = -1;
        // 顶层键 "body"：从开头扫描字符串，跳过转义
        boolean inStr = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') {
                inStr = true;
                if (text.startsWith("\"body\"", i)) {
                    int p = i + 6;
                    while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
                    if (p < text.length() && text.charAt(p) == ':') { idx = p + 1; break; }
                }
            }
        }
        if (idx < 0) throw new LiteJson.ParseException("缺少 body");
        while (idx < text.length() && Character.isWhitespace(text.charAt(idx))) idx++;
        if (idx >= text.length()) throw new LiteJson.ParseException("body 为空");
        char open = text.charAt(idx);
        if (open != '{' && open != '[') throw new LiteJson.ParseException("body 类型错误");
        char close = open == '{' ? '}' : ']';
        int depth = 0;
        boolean str = false;
        for (int i = idx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (str) {
                if (c == '\\') { i++; continue; }
                if (c == '"') str = false;
                continue;
            }
            if (c == '"') { str = true; continue; }
            if (c == open) depth++;
            else if (c == close) {
                depth--;
                if (depth == 0) return new int[]{idx, i + 1};
            }
        }
        throw new LiteJson.ParseException("body 未闭合");
    }

    static final class Version {
        final String actor;
        final long counter;
        final long wall;
        final Map<String, Long> seen;
        Map<String, Object> value; // null 且 valueJson==null = tombstone
        /** 二进制缓存延迟解析的规范 value JSON；仅在 visible()/比较时按需解析。 */
        byte[] valueJson;

        Version(String actor, long counter, long wall, Map<String, Long> seen,
                Map<String, Object> value) {
            this.actor = actor;
            this.counter = counter;
            this.wall = wall;
            this.seen = seen;
            this.value = value;
        }

        boolean deleted() {
            return value == null && valueJson == null;
        }

        Map<String, Object> value() {
            if (valueJson != null) {
                try {
                    value = LiteJson.asObject(LiteJson.parse(strOf(valueJson)));
                } catch (LiteJson.ParseException ignored) {
                    value = null;
                }
                valueJson = null;
            }
            return value;
        }

        byte[] canonicalValue() {
            return valueJson != null ? valueJson : utf8(syncJson(value));
        }

        String dot() {
            return actor + ":" + counter;
        }

        boolean observes(Version other) {
            Long v = seen.get(other.actor);
            return v != null && v >= other.counter;
        }

        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("actor", actor);
            m.put("counter", counter);
            m.put("wall", wall);
            m.put("seen", new LinkedHashMap<String, Object>(seen));
            m.put("value", value());
            return m;
        }

        static Version fromJson(Object o) throws LiteJson.ParseException {
            Map<String, Object> m = LiteJson.asObject(o);
            if (m == null) throw new LiteJson.ParseException("版本格式错误");
            String actor = LiteJson.str(m.get("actor"));
            if (!isActor(actor)) throw new LiteJson.ParseException("actor 非法");
            long counter = longOf(m.get("counter"), -1);
            long wall = longOf(m.get("wall"), -1);
            if (counter < 1 || counter > MAX_COUNTER || wall < 0 || wall > MAX_WALL) {
                throw new LiteJson.ParseException("版本计数/时间非法");
            }
            Map<String, Long> seen = vectorOf(m.get("seen"));
            if (seen.containsKey(actor) && seen.get(actor) >= counter) {
                throw new LiteJson.ParseException("因果版本非法");
            }
            Object val = m.get("value");
            Map<String, Object> value = null;
            if (val != null) {
                value = LiteJson.asObject(val);
                if (value == null) throw new LiteJson.ParseException("value 非法");
            }
            return new Version(actor, counter, wall, seen, value);
        }
    }

    static long longOf(Object o, long def) {
        if (o instanceof Number) return ((Number) o).longValue();
        return def;
    }

    static Map<String, Long> vectorOf(Object o) throws LiteJson.ParseException {
        Map<String, Long> out = new HashMap<String, Long>();
        if (o == null) return out;
        Map<String, Object> m = LiteJson.asObject(o);
        if (m == null || m.size() > MAX_VECTOR) throw new LiteJson.ParseException("vector 非法");
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!isActor(e.getKey()) || !(e.getValue() instanceof Number)) {
                throw new LiteJson.ParseException("vector 条目非法");
            }
            long v = ((Number) e.getValue()).longValue();
            if (v < 0 || v > MAX_COUNTER) throw new LiteJson.ParseException("vector 值非法");
            out.put(e.getKey(), v);
        }
        return out;
    }

    static final class Document {
        final Map<String, Long> vector = new HashMap<String, Long>();
        final Map<String, List<Version>> records = new HashMap<String, List<Version>>();

        void change(String key, Map<String, Object> value, String actor, long wall) {
            if (!isActor(actor)) throw new IllegalArgumentException("actor");
            if ((!vector.containsKey(actor) && vector.size() >= MAX_VECTOR) ||
                    (counter(actor) >= MAX_COUNTER)) {
                throw new IllegalStateException("vector 满");
            }
            Map<String, Long> context = new HashMap<String, Long>(vector);
            long next = counter(actor) + 1;
            List<Version> one = new ArrayList<Version>();
            one.add(new Version(actor, next, wall, context, value));
            records.put(key, one);
            vector.put(actor, next);
        }

        long counter(String actor) {
            Long v = vector.get(actor);
            return v == null ? 0 : v;
        }

        void merge(Document other) throws LiteJson.ParseException {
            mergeInternal(other, false);
        }

        /**
         * 容错合并：云端历史可能残留同一 dot(actor:counter) 不同内容的两个槽位
         * （旧版本重复写序列造成）。严格 merge 会抛「同版本内容冲突」并丢弃整槽，
         * 导致每次同步都重下这几个 700KB 槽；这里按 wall 较大者确定性择一，
         * 不中断同步，也不反复重下。
         */
        void mergeLenient(Document other) throws LiteJson.ParseException {
            mergeInternal(other, true);
        }

        private void mergeInternal(Document other, boolean lenient) throws LiteJson.ParseException {
            Map<String, Long> nextVector = new HashMap<String, Long>(vector);
            for (Map.Entry<String, Long> e : other.vector.entrySet()) {
                if (e.getValue() > val(nextVector, e.getKey())) {
                    nextVector.put(e.getKey(), e.getValue());
                }
            }
            if (nextVector.size() > MAX_VECTOR) throw new LiteJson.ParseException("设备过多");
            for (Map.Entry<String, List<Version>> e : other.records.entrySet()) {
                List<Version> all = new ArrayList<Version>();
                List<Version> existing = records.get(e.getKey());
                if (existing != null) all.addAll(existing);
                all.addAll(e.getValue());
                // 同一 dot 不同内容 => 冲突
                Map<String, Version> byDot = new HashMap<String, Version>();
                for (Version v : all) {
                    Version prior = byDot.get(v.dot());
                    if (prior == null) { byDot.put(v.dot(), v); continue; }
                    // 大多数 dot 是同一版本被重复合并：先做廉价字段比较，
                    // 只有真正不同才序列化算字典序，避免每次同步对上千个版本做 syncJson。
                    if (sameVersion(prior, v)) continue;
                    if (!lenient) throw new LiteJson.ParseException("同版本内容冲突");
                    String a = syncJson(prior.toJson()), b = syncJson(v.toJson());
                    if (v.wall > prior.wall || (v.wall == prior.wall && b.compareTo(a) > 0)) {
                        byDot.put(v.dot(), v);
                    }
                }
                List<Version> uniq = new ArrayList<Version>(byDot.values());
                // 因果前沿：不被其它版本观测到的版本。
                // 原两两 observes 比较是 O(n²)（热 key 上几十个版本 × 十几个 actor 的 seen 比较），
                // 等价改为先聚合所有 seen 的每个 actor 最大 counter，再 O(n) 判定，逐字段结果一致。
                Map<String, Long> maxSeen = new HashMap<String, Long>();
                for (Version c : uniq) {
                    for (Map.Entry<String, Long> se : c.seen.entrySet()) {
                        Long prev = maxSeen.get(se.getKey());
                        if (prev == null || se.getValue() > prev) maxSeen.put(se.getKey(), se.getValue());
                    }
                }
                List<Version> frontier = new ArrayList<Version>();
                for (Version v : uniq) {
                    Long seen = maxSeen.get(v.actor);
                    // Version.fromJson 保证 seen[actor] < counter，故 maxSeen 命中必来自其它版本
                    if (seen == null || seen < v.counter) frontier.add(v);
                }
                if (frontier.size() > MAX_FRONTIER) throw new LiteJson.ParseException("并发版本过多");
                Collections.sort(frontier, new Comparator<Version>() {
                    @Override public int compare(Version a, Version b) {
                        return a.dot().compareTo(b.dot());
                    }
                });
                records.put(e.getKey(), frontier);
            }
            vector.clear();
            vector.putAll(nextVector);
        }

        static long val(Map<String, Long> m, String k) {
            Long v = m.get(k);
            return v == null ? 0 : v;
        }

        /** 廉价版本相等判断：wall + seen + value 逐字段比较，避免整包 JSON 序列化。 */
        private static boolean sameVersion(Version a, Version b) {
            if (a == b) return true;
            if (a.wall != b.wall || a.counter != b.counter
                    || !a.actor.equals(b.actor)) return false;
            return sameMap(a.seen, b.seen)
                    && Arrays.equals(a.canonicalValue(), b.canonicalValue());
        }

        private static boolean sameMap(Map<String, ?> a, Map<String, ?> b) {
            if (a == b) return true;
            if (a == null || b == null || a.size() != b.size()) return false;
            for (Map.Entry<String, ?> e : a.entrySet()) {
                Object x = e.getValue(), y = b.get(e.getKey());
                if (x instanceof Number && y instanceof Number) {
                    if (((Number) x).doubleValue() != ((Number) y).doubleValue()) return false;
                } else if (x instanceof Map && y instanceof Map) {
                    if (!sameMap((Map<String, ?>) x, (Map<String, ?>) y)) return false;
                } else if (x instanceof java.util.List && y instanceof java.util.List) {
                    if (!x.equals(y)) return false;
                } else if (x == null ? y != null : !x.equals(y)) {
                    return false;
                }
            }
            return true;
        }

        /** visible：并发删除优先；否则按 wall 再按 dot 取最新。 */
        Map<String, Map<String, Object>> visible() {
            Map<String, Map<String, Object>> out = new LinkedHashMap<String, Map<String, Object>>();
            for (Map.Entry<String, List<Version>> e : records.entrySet()) {
                List<Version> vs = e.getValue();
                if (vs == null || vs.isEmpty()) continue;
                boolean deleted = false;
                for (Version v : vs) if (v.deleted()) { deleted = true; break; }
                if (deleted) continue;
                Version best = vs.get(0);
                for (Version v : vs) {
                    if (v.wall > best.wall || (v.wall == best.wall && v.dot().compareTo(best.dot()) > 0)) {
                        best = v;
                    }
                }
                out.put(e.getKey(), best.value());
            }
            return out;
        }

        /** 与主程序 SyncDocument.pruneStaleActors 一致：清理不再被任何记录引用的历史设备计数，
         *  既防止 vector 撑爆，也缩小合并缓存与后续序列化体积。 */
        void pruneStaleActors(String keepActor) {
            java.util.Set<String> used = new java.util.HashSet<String>();
            if (keepActor != null) used.add(keepActor);
            for (List<Version> versions : records.values()) {
                for (Version v : versions) {
                    used.add(v.actor);
                    used.addAll(v.seen.keySet());
                }
            }
            vector.keySet().retainAll(used);
        }

        private static final byte[] CACHE_MAGIC = new byte[]{'P', 'R', 'C', 'D', 'T', '0', '1'};

        private static void writeStr(DataOutputStream out, String s) throws IOException {
            byte[] b = s == null ? new byte[0] : utf8(s);
            out.writeInt(b.length);
            out.write(b);
        }

        private static String readStr(DataInputStream in) throws IOException {
            int len = in.readInt();
            if (len < 0 || len > (1 << 24)) throw new IOException("字符串长度非法");
            byte[] b = new byte[len];
            in.readFully(b);
            return new String(b, "UTF-8");
        }

        /** 合并缓存二进制写盘：避免低配机上每次同步解析 9MB+ JSON（5s+）。 */
        void writeBinary(OutputStream os) throws IOException {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(os, 65536));
            out.write(CACHE_MAGIC);
            out.writeInt(vector.size());
            for (Map.Entry<String, Long> e : vector.entrySet()) {
                writeStr(out, e.getKey());
                out.writeLong(e.getValue());
            }
            out.writeInt(records.size());
            for (Map.Entry<String, List<Version>> e : records.entrySet()) {
                writeStr(out, e.getKey());
                List<Version> vs = e.getValue();
                out.writeInt(vs.size());
                for (Version v : vs) {
                    writeStr(out, v.actor);
                    out.writeLong(v.counter);
                    out.writeLong(v.wall);
                    out.writeInt(v.seen.size());
                    for (Map.Entry<String, Long> se : v.seen.entrySet()) {
                        writeStr(out, se.getKey());
                        out.writeLong(se.getValue());
                    }
                    if (v.deleted()) {
                        out.writeInt(-1);
                    } else {
                        byte[] vb = v.canonicalValue();
                        out.writeInt(vb.length);
                        out.write(vb);
                    }
                }
            }
            out.flush();
        }

        /** 与 writeBinary 对称的读盘；损坏/版本不符抛 IOException，由调用方回退旧 JSON 缓存。 */
        static Document readBinary(InputStream is) throws IOException {
            DataInputStream in = new DataInputStream(new BufferedInputStream(is, 65536));
            byte[] magic = new byte[CACHE_MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, CACHE_MAGIC)) throw new IOException("缓存格式不符");
            Document d = new Document();
            long versions = 0, seenEntries = 0, valueBytes = 0;
            int vn = in.readInt();
            if (vn < 0 || vn > MAX_VECTOR) throw new IOException("vector 数量非法");
            for (int i = 0; i < vn; i++) d.vector.put(readStr(in), in.readLong());
            int rn = in.readInt();
            if (rn < 0 || rn > (1 << 20)) throw new IOException("记录数量非法");
            for (int i = 0; i < rn; i++) {
                String key = readStr(in);
                int cnt = in.readInt();
                if (cnt < 1 || cnt > MAX_FRONTIER) throw new IOException("版本数量非法");
                List<Version> vs = new ArrayList<Version>(cnt);
                for (int j = 0; j < cnt; j++) {
                    String actor = readStr(in);
                    long counter = in.readLong();
                    long wall = in.readLong();
                    int sn = in.readInt();
                    if (sn < 0 || sn > MAX_VECTOR) throw new IOException("seen 数量非法");
                    Map<String, Long> seen = new HashMap<String, Long>();
                    for (int k = 0; k < sn; k++) seen.put(readStr(in), in.readLong());
                    int vl = in.readInt();
                    if (vl >= 0) {
                        if (vl > (1 << 22)) throw new IOException("value 过大");
                        byte[] vb = new byte[vl];
                        in.readFully(vb);
                        valueBytes += vl;
                        // 不在此处解析 2 万+ 条历史 value（6MB+），交由 visible() 只解析胜出的 ~400 条
                        Version lazy = new Version(actor, counter, wall, seen, null);
                        lazy.valueJson = vb;
                        vs.add(lazy);
                    } else {
                        vs.add(new Version(actor, counter, wall, seen, null));
                    }
                    versions++;
                    seenEntries += sn;
                }
                d.records.put(key, vs);
            }
            android.util.Log.i("SyncCache", "records=" + rn + " vector=" + vn
                    + " versions=" + versions + " seen=" + seenEntries + " valueBytes=" + valueBytes);
            return d;
        }

        Map<String, Object> toJson() {
            Map<String, Object> root = new LinkedHashMap<String, Object>();
            root.put("vector", new LinkedHashMap<String, Object>(vector));
            Map<String, Object> rec = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, List<Version>> e : records.entrySet()) {
                List<Object> arr = new ArrayList<Object>();
                for (Version v : e.getValue()) arr.add(v.toJson());
                rec.put(e.getKey(), arr);
            }
            root.put("records", rec);
            return root;
        }

        static Document fromJson(Map<String, Object> raw) throws LiteJson.ParseException {
            Document d = new Document();
            d.vector.putAll(vectorOf(raw.get("vector")));
            Map<String, Object> rec = LiteJson.asObject(raw.get("records"));
            if (rec == null) throw new LiteJson.ParseException("records 非法");
            for (Map.Entry<String, Object> e : rec.entrySet()) {
                List<Object> arr = LiteJson.asArray(e.getValue());
                if (arr == null || arr.isEmpty() || arr.size() > MAX_FRONTIER) {
                    throw new LiteJson.ParseException("记录数组非法");
                }
                List<Version> versions = new ArrayList<Version>();
                for (Object o : arr) versions.add(Version.fromJson(o));
                d.records.put(e.getKey(), versions);
            }
            return d;
        }
    }

    static final class Slot {
        final String device;
        final long sequence;
        final Document document;

        Slot(String device, long sequence, Document document) {
            this.device = device;
            this.sequence = sequence;
            this.document = document;
        }

        String filename() {
            return device + "." + (sequence % 2 == 0 ? "a" : "b") + ".json";
        }

        /** 生成完整 slot 文件正文：{"body":..., "sha256":...}，键顺序 body<sha256 与 Dart 一致。 */
        String encode() {
            return encode(syncJson(document.toJson()));
        }

        /** 复用已序列化的文档 JSON，避免整份 ~900KB 文档被重复序列化两三次。 */
        String encode(String documentJson) {
            StringBuilder body = new StringBuilder(documentJson.length() + 128);
            body.append("{\"device\":");
            quote(body, device);
            body.append(",\"document\":").append(documentJson);
            body.append(",\"format\":\"pearead.multi-device-sync\",\"sequence\":")
                    .append(sequence).append(",\"version\":1}");
            String bodyJson = body.toString();
            String hash = sha256Hex(utf8(bodyJson));
            StringBuilder outer = new StringBuilder(bodyJson.length() + 128);
            outer.append("{\"body\":").append(bodyJson).append(",\"sha256\":");
            quote(outer, hash);
            outer.append('}');
            return outer.toString();
        }

        /** 生成槽位文件原文：优先 gzip（magic 1f 8b），压缩无效时回落明文 JSON。
         *  全程流式写出，不生成整份 body/outer String，也不为整份快照分配 UTF-8 byte[]，
         *  避免低配机写回阶段连续申请 5MB 内存块触发 OOM。 */
        byte[] encodeBytes(String documentJson) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long bodyLen = writeBody(null, md, device, documentJson, sequence);
                if (bodyLen + 128L > CloudDrive.MAX) {
                    throw new IllegalStateException("同步快照超过32MB");
                }
                String hash = hexOf(md.digest());
                if (bodyLen < 2048) {
                    ByteArrayOutputStream plain = new ByteArrayOutputStream((int) bodyLen + 128);
                    writeOuter(plain, device, documentJson, sequence, hash);
                    return plain.toByteArray();
                }
                ByteArrayOutputStream bos =
                        new ByteArrayOutputStream(Math.min(65536, (int) (bodyLen / 8 + 128)));
                // 低配机用最快压缩级别：8MB 快照压缩从 ~1.9s 降到 ~0.6s，体积仅略增。
                GZIPOutputStream gz = new GZIPOutputStream(bos, 8192) {
                    { def.setLevel(java.util.zip.Deflater.BEST_SPEED); }
                };
                long plainLen;
                try {
                    plainLen = writeOuter(gz, device, documentJson, sequence, hash);
                } finally {
                    gz.close();
                }
                byte[] compressed = bos.toByteArray();
                if (compressed.length < plainLen) return compressed;
                ByteArrayOutputStream plain = new ByteArrayOutputStream((int) plainLen);
                writeOuter(plain, device, documentJson, sequence, hash);
                return plain.toByteArray();
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            } catch (IOException e) {
                throw new IllegalStateException("同步快照序列化失败", e);
            }
        }

        /** 与 Dart syncJson(body) 键序逐字节一致的流式 body 输出。 */
        private static long writeBody(OutputStream out, MessageDigest md, String device,
                                      String documentJson, long sequence) throws IOException {
            long len = 0;
            len += writeUtf8(out, md, "{\"device\":\"");
            len += writeUtf8(out, md, device);
            len += writeUtf8(out, md, "\",\"document\":");
            len += writeUtf8(out, md, documentJson);
            len += writeUtf8(out, md, ",\"format\":\"pearead.multi-device-sync\",\"sequence\":");
            len += writeUtf8(out, md, Long.toString(sequence));
            len += writeUtf8(out, md, ",\"version\":1}");
            return len;
        }

        private static long writeOuter(OutputStream out, String device, String documentJson,
                                       long sequence, String hash) throws IOException {
            long len = writeUtf8(out, null, "{\"body\":");
            len += writeBody(out, null, device, documentJson, sequence);
            len += writeUtf8(out, null, ",\"sha256\":\"");
            len += writeUtf8(out, null, hash);
            len += writeUtf8(out, null, "\"}");
            return len;
        }

        /** 从外层尾部直接取 sha256，避免把整份 body 先解析一遍再丢弃（内存减半）。 */
        private static String outerSha256(String text) {
            int idx = text.lastIndexOf("\"sha256\"");
            if (idx < 0) return null;
            int p = idx + 8;
            while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
            if (p >= text.length() || text.charAt(p) != ':') return null;
            p++;
            while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
            if (p >= text.length() || text.charAt(p) != '"') return null;
            int end = text.indexOf('"', ++p);
            return end < 0 ? null : text.substring(p, end);
        }

        /** 兼容 gzip 压缩与旧明文槽位；sha256 仍覆盖解压后的 body 原文。 */
        static Slot decode(byte[] raw, String filename) throws LiteJson.ParseException {
            if (raw == null || raw.length > CloudDrive.MAX) {
                throw new LiteJson.ParseException("快照过大");
            }
            try {
                return decode(inflateSlotText(raw, CloudDrive.MAX), filename);
            } catch (IOException e) {
                throw new LiteJson.ParseException("快照解压失败：" + e.getMessage());
            }
        }

        static Slot decode(String text, String filename) throws LiteJson.ParseException {
            int[] range = rawBodyRange(text);
            String hash = outerSha256(text);
            if (hash == null || !hash.equals(sha256HexOfUtf8(text, range[0], range[1]))) {
                throw new LiteJson.ParseException("sha256 校验失败");
            }
            Map<String, Object> body = LiteJson.asObject(
                    LiteJson.parse(text, range[0], range[1]));
            if (body == null) throw new LiteJson.ParseException("body 非法");
            String device = LiteJson.str(body.get("device"));
            long seq = longOf(body.get("sequence"), -1);
            if (!"pearead.multi-device-sync".equals(LiteJson.str(body.get("format"))) ||
                    longOf(body.get("version"), -1) != 1 ||
                    !isActor(device) || seq < 1 || seq > MAX_COUNTER) {
                throw new LiteJson.ParseException("slot 格式不兼容");
            }
            Document doc = Document.fromJson(LiteJson.asObject(body.get("document")));
            Slot slot = new Slot(device, seq, doc);
            if (!filename.equals(slot.filename())) {
                throw new LiteJson.ParseException("slot 文件名不匹配");
            }
            return slot;
        }
    }

    private Crdt() { throw new AssertionError(); }
}
