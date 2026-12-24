package com.pearead.lite;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内置书源种子 + 推荐订阅地址。
 *
 * lite版面向 Android 4.4 墨水屏，用户拿到设备后不会去到处找书源。这里把一批
 * 经过筛选、语法在本引擎可解析范围内（纯 GET / CSS / 正则 / JSONPath）的书源
 * 打包进 APK，首次安装自动写入 LegadoStore，使「番茄试读章补全」开箱即用。
 *
 * 内置只做「种子」：用户仍可在书源管理页自由增删改；已导入过书源时不会被覆盖。
 * 另外提供社区维护的推荐订阅地址，供一键拉取最新源（源会失效，订阅是长期靠山）。
 */
final class BuiltinSources {
    private static final String TAG = "BuiltinSources";
    private static final String SP = "pearead_lite_legado";
    private static final String MARK = "builtin_seeded_v1";

    /**
     * 推荐订阅：社区长期维护、实测可访问。体积较大（3MB 级），首次拉取较慢。
     * 放在这里供书源管理页「一键导入推荐订阅」使用。
     */
    static final String[][] RECOMMENDED = {
        {"XIU2 精品源（22 条，最快最稳）", "https://yuedu.xiu2.xyz/shuyuan"},
        {"AoAoStar 订阅（~170KB，免费源）", "https://legado.aoaostar.com/sources/71e56d4f.json"},
        {"YCK 小说精选（~260 条，拉取较慢）", "https://cdn.jsdelivr.net/gh/liufuyou/read@main/sources/yck-novel.json"},
        {"Yiove 星辰合集（~714 条，覆盖最广、最慢）", "https://cdn.jsdelivr.net/gh/liufuyou/read@main/sources/yiove-novel.json"},
        {"漫画专享源（208 条，含 58 条漫画图源）", "https://gcore.jsdelivr.net/gh/yuedu521/yiciyuan/1012.json"},
    };

    private BuiltinSources() {}

    /**
     * 首次安装时把内置种子导入。已标记过或已有任意书源则跳过，绝不覆盖用户数据。
     * @return 实际新增的书源数量
     */
    static int ensureSeeded(Context ctx, LegadoStore store) {
        android.content.SharedPreferences sp =
                ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
        if (sp.getBoolean(MARK, false)) return 0;
        // 用户已经导入过源：只打标记，不塞内置源，尊重用户选择。
        if (!store.all().isEmpty()) {
            sp.edit().putBoolean(MARK, true).commit();
            return 0;
        }
        String json;
        try {
            json = readRaw(ctx, R.raw.builtin_sources);
        } catch (Exception e) {
            Log.w(TAG, "read builtin sources failed: " + e.getMessage());
            return 0;
        }
        int added = 0;
        try {
            List<LegadoSource> parsed = LegadoSource.parseList(json);
            if (!parsed.isEmpty()) {
                int[] res = store.addAll(parsed);
                added = res[0] + res[1];
            }
        } catch (Exception e) {
            Log.w(TAG, "parse builtin sources failed: " + e.getMessage());
        }
        sp.edit().putBoolean(MARK, true).commit();
        return added;
    }

    /**
     * 番茄小说2全文源（单独导入，默认停用）。
     * 该源依赖第三方接口 fqapi.komr.cn 与用户密钥，实测接口可能失效，
     * 因此不随内置种子自动启用，只作为「按需导入」的能力储备。
     */
    static String fanqie2SourceJson(Context ctx) {
        try {
            return readRaw(ctx, R.raw.fanqie2_source);
        } catch (Exception e) {
            Log.w(TAG, "read fanqie2 source failed: " + e.getMessage());
            return "";
        }
    }

    /** 内置漫画图源：按lite版规则引擎语法校准，保证开箱可看图。 */
    static String builtinComicSourceJson(Context ctx) {
        try {
            return readRaw(ctx, R.raw.builtin_comic_source);
        } catch (Exception e) {
            Log.w(TAG, "read builtin comic source failed: " + e.getMessage());
            return "";
        }
    }

    /** 是否尚未初始化（用于书源页决定是否提示）。 */
    static boolean isSeeded(Context ctx) {
        android.content.SharedPreferences sp =
                ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
        return sp.getBoolean(MARK, false);
    }

    private static String readRaw(Context ctx, int id) throws Exception {
        InputStream in = ctx.getResources().openRawResource(id);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }
}
