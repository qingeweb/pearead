package com.pearead.lite;

import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;

import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Rhino-backed Legado JS host API (java.*, cookie.*, cache.*, source.*). */
final class LegadoJs {
    private static final String TAG = "LegadoJs";
    private final Scriptable scope;
    private final LegadoStore store;
    private final LegadoHttp http;
    private final LegadoRule rule;
    private final NativeObject sourceHost;

    LegadoJs(LegadoStore store, LegadoHttp http, LegadoRule rule) {
        this.store = store;
        this.http = http;
        this.rule = rule;
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            scope = cx.initStandardObjects();
            sourceHost = hostSource();
            ScriptableObject.putProperty(scope, "java", hostJava());
            ScriptableObject.putProperty(scope, "cookie", hostCookie());
            ScriptableObject.putProperty(scope, "cache", hostCache());
            ScriptableObject.putProperty(scope, "source", sourceHost);
            ScriptableObject.putProperty(scope, "book", hostSimple("book"));
            ScriptableObject.putProperty(scope, "chapter", hostSimple("chapter"));
            ScriptableObject.putProperty(scope, "javaFetch", func(1, new Fn() {
                @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                    try {
                        LegadoHttp.Request r = new LegadoHttp.Request();
                        r.url = LegadoHttp.resolve(current.baseUrl, str(args, 0, ""));
                        return http.send(r, current.source).body;
                    } catch (Exception e) { return ""; }
                }
            }));
        } finally { Context.exit(); }
    }

    private LegadoRule.Ctx current;

    Object eval(String script, LegadoRule.Ctx ctx) {
        if (script == null || script.trim().isEmpty()) return "";
        current = ctx;
        refreshSourceHost();
        Context c = Context.enter();
        try {
            c.setOptimizationLevel(-1);
            c.setLanguageVersion(Context.VERSION_ES6); // 兼容社区书源里的 let/const/箭头函数
            c.setLocale(java.util.Locale.US); // 避免 4.4 中文环境下 Rhino 找不到 Messages_zh_CN
            boolean jsonElement = ctx.jsonElements.contains(
                    ctx.result == null ? "" : ctx.result.toString());
            ScriptableObject.putProperty(scope, "result", jsResult(ctx.result, jsonElement));
            ScriptableObject.putProperty(scope, "key", ctx.key == null ? "" : ctx.key);
            ScriptableObject.putProperty(scope, "page", ctx.page);
            ScriptableObject.putProperty(scope, "baseUrl", ctx.baseUrl == null ? "" : ctx.baseUrl);
            ScriptableObject.putProperty(scope, "content", ctx.content == null ? "" : ctx.content);
            Object value = c.evaluateString(scope, script, "legado.js", 1, null);
            if (value == null || value == Undefined.instance) {
                value = ScriptableObject.getProperty(scope, "result");
            }
            return toJava(value);
        } catch (Exception e) {
            Log.w(TAG, "js eval failed: " + e.getMessage());
            Object fallback = ScriptableObject.getProperty(scope, "result");
            return toJava(fallback);
        } finally {
            current = null;
            Context.exit();
        }
    }

    private Object jsResult(Object v, boolean jsonElement) {
        if (v == null) return "";
        // JSONPath 取出的对象/数组元素：@js: 规则里 result.title / result.comic_id 需要按对象取值。
        if (jsonElement && v instanceof String) {
            String s = ((String) v).trim();
            if (s.length() > 1 && (s.charAt(0) == '{' || s.charAt(0) == '[')) {
                try {
                    return jsValue(LiteJson.parse(s));
                } catch (Exception ignored) {}
            }
        }
        return jsValue(v);
    }

    private Object jsValue(Object v) {
        if (v == null) return "";
        if (v instanceof List) {
            List<?> l = (List<?>) v;
            Object[] arr = new Object[l.size()];
            for (int i = 0; i < arr.length; i++) {
                Object item = l.get(i);
                arr[i] = item == null ? "" : Context.javaToJS(item instanceof String ? item : item.toString(), scope);
            }
            return Context.getCurrentContext().newArray(scope, arr);
        }
        if (v instanceof Map) {
            NativeObject o = new NativeObject();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                Object val = e.getValue();
                o.put(String.valueOf(e.getKey()), o,
                        val == null ? "" : Context.javaToJS(val instanceof String ? val : val.toString(), scope));
            }
            return o;
        }
        // Rhino 不会给 java.lang.String 自动挂 JS String.prototype，必须转成本地 JS 字符串，
        // 否则书源规则里的 result.replace(...) / result.split(...) 全部报 TypeError。
        return Context.javaToJS(v.toString(), scope);
    }

    private static Object toJava(Object v) {
        if (v == null || v == Undefined.instance) return "";
        if (v instanceof NativeJavaObject) return ((NativeJavaObject) v).unwrap();
        if (v instanceof NativeArray) {
            NativeArray a = (NativeArray) v;
            List<String> out = new ArrayList<String>();
            for (int i = 0; i < (int) a.getLength(); i++) {
                Object o = a.get(i);
                out.add(o == null ? "" : o.toString());
            }
            return out;
        }
        if (v instanceof Scriptable) {
            Object q = ScriptableObject.getProperty((Scriptable) v, "toString");
            if (q instanceof BaseFunction) return ((BaseFunction) q).call(Context.getCurrentContext(), (Scriptable) v, (Scriptable) v, new Object[0]);
        }
        return v.toString();
    }

    private interface Fn { Object call(Context c, Scriptable s, Scriptable self, Object[] args); }

    private BaseFunction func(int argc, final Fn fn) {
        return new BaseFunction() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return fn.call(c, s, self, args);
            }
            @Override public int getArity() { return argc; }
        };
    }

    private static String str(Object[] args, int i, String def) {
        return args != null && args.length > i && args[i] != null ? args[i].toString() : def;
    }

    // ------------------------------------------------------------------- java.*

    private Scriptable hostJava() {
        NativeObject o = new NativeObject();
        o.put("ajax", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try {
                    String raw = str(args, 0, "");
                    String url = raw;
                    NativeObject opt = null;
                    // 社区书源常见写法 java.ajax("url,{\"method\":\"POST\",\"body\":\"...\"}")
                    int comma = raw.indexOf(",{");
                    if (comma > 0) {
                        url = raw.substring(0, comma);
                        try {
                            Object parsed = jsValue(LiteJson.parse(raw.substring(comma + 1).trim()));
                            if (parsed instanceof NativeObject) opt = (NativeObject) parsed;
                        } catch (Exception ignored) {}
                    } else if (args != null && args.length > 1 && args[1] instanceof NativeObject) {
                        opt = (NativeObject) args[1];
                    }
                    String method = "GET", body = "", headers = "";
                    if (opt != null) {
                        Object m = opt.get("method", opt);
                        if (m != null) method = m.toString().trim().toUpperCase(java.util.Locale.US);
                        Object b = opt.get("body", opt);
                        if (b != null) body = b.toString();
                        Object h = opt.get("headers", opt);
                        if (h != null) headers = headerArg(new Object[]{h}, 0);
                    }
                    LegadoHttp.Request r = request(url, method, body, headers);
                    return http.send(r, current.source).body;
                } catch (Exception e) { return ""; }
            }
        }));
        o.put("ajaxAll", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                NativeArray arr = (NativeArray) c.newArray(s, 0);
                List<String> urls = stringList(args.length > 0 ? args[0] : null);
                for (int i = 0; i < urls.size(); i++) {
                    NativeObject item = new NativeObject();
                    String resolved = LegadoHttp.resolve(current.baseUrl, urls.get(i));
                    try {
                        LegadoHttp.Response r = http.send(request(resolved, "GET", "", ""), current.source);
                        item.put("url", item, r.url);
                        item.put("code", item, r.code);
                        item.put("body", item, r.body);
                    } catch (Exception e) {
                        item.put("url", item, resolved);
                        item.put("code", item, 0);
                        item.put("body", item, "");
                    }
                    arr.put(i, arr, item);
                }
                return arr;
            }
        }));
        o.put("get", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return responseObject(request(str(args, 0, ""), "GET", "", headerArg(args, 1)));
            }
        }));
        o.put("__httpGet", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return responseObject(request(str(args, 0, ""), "GET", "", headerArg(args, 1)));
            }
        }));
        o.put("post", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return responseObject(request(str(args, 0, ""), "POST", str(args, 1, ""), headerArg(args, 2)));
            }
        }));
        o.put("head", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return responseObject(request(str(args, 0, ""), "HEAD", "", str(args, 1, "")));
            }
        }));
        o.put("connect", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return responseObject(request(str(args, 0, ""), "GET", "", str(args, 1, "")));
            }
        }));
        o.put("getStrResponse", o, o.get("get", o));
        o.put("getBinaryResponse", o, o.get("get", o));
        o.put("getString", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return rule.evalString(str(args, 0, ""), ctxResult(), current, false);
            }
        }));
        o.put("getStringList", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return c.newArray(s, rule.evalStringList(str(args, 0, ""), ctxResult(), current, false).toArray());
            }
        }));
        o.put("getElements", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return c.newArray(s, rule.evalElements(str(args, 0, ""), ctxResult(), current).toArray());
            }
        }));
        o.put("log", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                Log.d(TAG, str(args, 0, ""));
                return "";
            }
        }));
        o.put("base64Encode", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try { return android.util.Base64.encodeToString(str(args, 0, "").getBytes("UTF-8"), android.util.Base64.DEFAULT); }
                catch (Exception e) { return ""; }
            }
        }));
        o.put("base64Decode", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try { return new String(android.util.Base64.decode(str(args, 0, ""), android.util.Base64.DEFAULT), "UTF-8"); }
                catch (Exception e) { return ""; }
            }
        }));
        o.put("md5Encode", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try {
                    byte[] d = MessageDigest.getInstance("MD5").digest(str(args, 0, "").getBytes("UTF-8"));
                    StringBuilder b = new StringBuilder();
                    for (byte x : d) b.append(String.format(Locale.US, "%02x", x & 0xff));
                    return b.toString();
                } catch (Exception e) { return ""; }
            }
        }));
        o.put("AES_decode", o, func(3, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try {
                    String data = str(args, 0, "");
                    String key = str(args, 1, "");
                    String iv = str(args, 2, "");
                    byte[] keyBytes = key.getBytes("UTF-8");
                    byte[] raw = android.util.Base64.decode(data, android.util.Base64.DEFAULT);
                    Cipher ci = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    SecretKeySpec sk = new SecretKeySpec(keyBytes, "AES");
                    if (iv.isEmpty()) ci.init(Cipher.DECRYPT_MODE, sk);
                    else ci.init(Cipher.DECRYPT_MODE, sk, new IvParameterSpec(iv.getBytes("UTF-8")));
                    return new String(ci.doFinal(raw), "UTF-8");
                } catch (Exception e) { return ""; }
            }
        }));
        // ---- 以下为番茄小说2等复杂源所需扩展 ----
        o.put("androidId", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try {
                    android.content.Context ctx = store.context();
                    if (ctx == null) return "";
                    String id = Settings.Secure.getString(
                            ctx.getContentResolver(), Settings.Secure.ANDROID_ID);
                    return id == null ? "" : id;
                } catch (Exception e) { return ""; }
            }
        }));
        o.put("hexDecodeToString", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return hexDecode(str(args, 0, ""));
            }
        }));
        o.put("hexDecodeToByteArray", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                byte[] b = hexBytes(str(args, 0, ""));
                Integer[] vals = new Integer[b.length];
                for (int i = 0; i < b.length; i++) vals[i] = (int) (b[i] & 0xff);
                return c.newArray(s, vals);
            }
        }));
        o.put("timeFormat", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return formatTime(args.length > 0 ? args[0] : null);
            }
        }));
        o.put("toast", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                showToast(str(args, 0, ""), false);
                return "";
            }
        }));
        o.put("longToast", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                showToast(str(args, 0, ""), true);
                return "";
            }
        }));
        o.put("startBrowserAwait", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                try {
                    android.content.Context ctx = store.context();
                    if (ctx == null) return "";
                    Intent it = new Intent(Intent.ACTION_VIEW,
                            Uri.parse(str(args, 0, "")));
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(it);
                } catch (Exception e) {
                    showToast("无法打开浏览器：" + e.getMessage(), true);
                }
                return "";
            }
        }));
        o.put("put", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                if (current == null || current.source == null) return "";
                Map<String, String> vars = store.variables(current.source.key());
                vars.put(str(args, 0, ""), str(args, 1, ""));
                store.saveVariables(current.source.key(), vars);
                return "";
            }
        }));
        o.put("get", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                if (current == null || current.source == null) return "";
                String v = store.variables(current.source.key()).get(str(args, 0, ""));
                return v == null ? "" : v;
            }
        }));
        return o;
    }

    /** 每次求值前刷新 source 对象上以属性形式访问的字段（loginUrl 等）。 */
    private void refreshSourceHost() {
        if (current == null || current.source == null || sourceHost == null) return;
        LegadoSource s = current.source;
        sourceHost.put("bookSourceUrl", sourceHost, s.url);
        sourceHost.put("bookSourceName", sourceHost, s.name);
        sourceHost.put("bookSourceGroup", sourceHost, s.group);
        sourceHost.put("loginUrl", sourceHost, s.loginUrl);
        sourceHost.put("loginUi", sourceHost, s.loginUi);
        sourceHost.put("comment", sourceHost, s.comment);
    }

    /** java.get/post 的 headers 参数：JS 对象 → "K: V\n..." 字符串，兼容原字符串用法。 */
    private static String headerArg(Object[] args, int i) {
        if (args == null || args.length <= i || args[i] == null) return "";
        Object v = args[i];
        if (v instanceof NativeObject) {
            StringBuilder b = new StringBuilder();
            NativeObject o = (NativeObject) v;
            for (Object key : o.getIds()) {
                String k = String.valueOf(key);
                Object val = o.get(k, o);
                if (b.length() > 0) b.append('\n');
                b.append(k).append(": ").append(val == null ? "" : val.toString());
            }
            return b.toString();
        }
        return v.toString();
    }

    private static byte[] hexBytes(String s) {
        if (s == null) return new byte[0];
        String t = s.trim();
        if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2);
        if ((t.length() & 1) != 0) t = "0" + t;
        // 兼容 "xx xx" / "xx,xx" 分隔写法
        t = t.replaceAll("[\\s,:\\-]", "");
        int len = t.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            try {
                out[i] = (byte) Integer.parseInt(t.substring(i * 2, i * 2 + 2), 16);
            } catch (Exception e) { out[i] = 0; }
        }
        return out;
    }

    private static String hexDecode(String s) {
        byte[] b = hexBytes(s);
        try { return new String(b, "UTF-8"); }
        catch (Exception e) { return new String(b); }
    }

    private static String formatTime(Object raw) {
        long ms;
        try {
            if (raw instanceof Number) ms = ((Number) raw).longValue();
            else ms = Long.parseLong(String.valueOf(raw).trim());
        } catch (Exception e) { return ""; }
        if (ms <= 0) return "";
        if (ms < 100000000000L) ms *= 1000L; // 秒级时间戳
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    .format(new Date(ms));
        } catch (Exception e) { return ""; }
    }

    private void showToast(String msg, boolean longTime) {
        try {
            android.content.Context ctx = store.context();
            if (ctx == null || msg == null || msg.trim().isEmpty()) return;
            Toast.makeText(ctx, msg, longTime ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {}
    }

    private String ctxResult() {
        return current.result == null ? current.content : current.result.toString();
    }

    private LegadoHttp.Request request(String url, String method, String body, String extraHeaders) {
        LegadoHttp.Request r = new LegadoHttp.Request();
        r.url = LegadoHttp.resolve(current.baseUrl, url);
        r.method = method;
        r.body = body;
        r.headers = LegadoHttp.parseHeaderString(extraHeaders);
        return r;
    }

    private Object responseObject(LegadoHttp.Request r) {
        NativeObject o = new NativeObject();
        try {
            LegadoHttp.Response resp = http.send(r, current.source);
            o.put("url", o, resp.url);
            o.put("code", o, resp.code);
            o.put("body", o, resp.body);
            NativeObject h = new NativeObject();
            for (Map.Entry<String, String> e : resp.headers.entrySet()) h.put(e.getKey(), h, e.getValue());
            o.put("headers", o, h);
        } catch (Exception e) {
            o.put("url", o, r.url);
            o.put("code", o, 0);
            o.put("body", o, "");
            o.put("headers", o, new NativeObject());
        }
        return o;
    }

    static List<String> stringList(Object raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) return out;
        if (raw instanceof NativeArray) {
            NativeArray a = (NativeArray) raw;
            for (int i = 0; i < (int) a.getLength(); i++) out.add(String.valueOf(a.get(i)));
        } else if (raw instanceof Object[]) {
            for (Object o : (Object[]) raw) out.add(String.valueOf(o));
        } else {
            String s = raw.toString().trim();
            if (s.startsWith("[")) {
                try {
                    List<Object> parsed = LiteJson.asArray(LiteJson.parse(s));
                    if (parsed != null) { for (Object o : parsed) out.add(String.valueOf(o)); return out; }
                } catch (Exception ignored) {}
            }
            for (String part : s.split("[\\r\\n]+")) if (!part.trim().isEmpty()) out.add(part.trim());
        }
        return out;
    }

    // ------------------------------------------------------------- cookie/cache

    private Scriptable hostCookie() {
        NativeObject o = new NativeObject();
        o.put("get", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return store.cookie(current.source.key());
            }
        }));
        o.put("set", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                store.setCookie(current.source.key(), str(args, 0, ""));
                return "";
            }
        }));
        return o;
    }

    private Scriptable hostCache() {
        NativeObject o = new NativeObject();
        o.put("get", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return store.variables(current.source.key()).get(str(args, 0, ""));
            }
        }));
        o.put("put", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                Map<String, String> vars = store.variables(current.source.key());
                vars.put(str(args, 0, ""), str(args, 1, ""));
                store.saveVariables(current.source.key(), vars);
                return "";
            }
        }));
        o.put("delete", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                Map<String, String> vars = store.variables(current.source.key());
                vars.remove(str(args, 0, ""));
                store.saveVariables(current.source.key(), vars);
                return "";
            }
        }));
        return o;
    }

    private NativeObject hostSource() {
        NativeObject o = new NativeObject();
        o.put("getKey", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) { return current.source.key(); }
        }));
        o.put("getVariable", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                // 番茄小说2等源用无参 getVariable() 取全局音色变量
                String name = args != null && args.length > 0 && args[0] != null
                        ? args[0].toString() : "";
                String v = store.variables(current.source.key()).get(name);
                return v == null ? "" : v;
            }
        }));
        o.put("setVariable", o, func(2, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                Map<String, String> vars = store.variables(current.source.key());
                // 单参 setVariable(value) 写入 key=""；双参 setVariable(name, value) 常规
                if (args != null && args.length >= 2) {
                    vars.put(str(args, 0, ""), str(args, 1, ""));
                } else {
                    vars.put("", str(args, 0, ""));
                }
                store.saveVariables(current.source.key(), vars);
                return "";
            }
        }));
        o.put("getUrl", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) { return current.source.url; }
        }));
        o.put("getHeader", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) { return current.source.header; }
        }));
        o.put("getLoginInfoMap", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                NativeObject m = new NativeObject();
                if (current == null || current.source == null) return m;
                for (Map.Entry<String, String> e
                        : store.loginInfo(current.source.key()).entrySet()) {
                    m.put(e.getKey(), m, e.getValue());
                }
                return m;
            }
        }));
        o.put("getBookSourceUrl", o, func(0, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                return current == null || current.source == null ? "" : current.source.url;
            }
        }));
        return o;
    }

    private Scriptable hostSimple(final String name) {
        NativeObject o = new NativeObject();
        o.put("get", o, func(1, new Fn() {
            @Override public Object call(Context c, Scriptable s, Scriptable self, Object[] args) {
                String k = str(args, 0, "");
                if ("name".equals(k) && "book".equals(name)) return current.bookFields.get("name");
                if ("author".equals(k) && "book".equals(name)) return current.bookFields.get("author");
                if ("bookUrl".equals(k) && "book".equals(name)) return current.bookFields.get("bookUrl");
                if ("tocUrl".equals(k) && "book".equals(name)) return current.bookFields.get("tocUrl");
                if ("title".equals(k) && "chapter".equals(name)) return current.chapterFields.get("title");
                if ("url".equals(k) && "chapter".equals(name)) return current.chapterFields.get("url");
                if ("index".equals(k) && "chapter".equals(name)) return current.chapterFields.get("index");
                return "";
            }
        }));
        return o;
    }
}
