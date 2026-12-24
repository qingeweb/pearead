package com.pearead.lite;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/**
 * 轻量 JS 引擎封装（Rhino 1.7.14，纯 Java，不依赖 GLES/.so）。
 * 向脚本暴露 javaFetch(url) —— 底层走已有的 NetSource.fetch（HttpURLConnection）。
 */
public class JsEngine {
    private final Scriptable scope;

    public JsEngine() {
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1); // 解释模式：4.4 单核内存小，避免 JIT 卡顿
            scope = cx.initStandardObjects();

            ScriptableObject.putProperty(scope, "javaFetch",
                new org.mozilla.javascript.BaseFunction() {
                    @Override
                    public Object call(Context cx, Scriptable s, Scriptable thisObj, Object[] args) {
                        if (args.length < 1) return "";
                        try {
                            String url = Context.toString(args[0]);
                            String charset = args.length > 1 ? Context.toString(args[1]) : "UTF-8";
                            return NetSource.fetch(url, charset);
                        } catch (Exception e) {
                            return "";
                        }
                    }
                });
        } finally {
            Context.exit();
        }
    }

    /** 执行 JS 并返回结果字符串。 */
    public String eval(String script) throws Exception {
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            Object r = cx.evaluateString(scope, script, "pearead.js", 1, null);
            return r == null ? "" : Context.toString(r);
        } finally {
            Context.exit();
        }
    }

    public void put(String name, Object value) {
        ScriptableObject.putProperty(scope, name, value);
    }
}
