package com.pearead.pearead

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Xml
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 让界面文字跟随系统字体。
 *
 *  - fontScale 走 Android 标准 Configuration。
 *  - 字体样式（字族）Flutter 默认读不到。这里按"系统自己怎么选字体"的顺序
 *    探测：Android 10+ FontManager → /system/etc/fonts.xml（含 OEM 覆盖）→
 *    Settings / 系统属性里的字体名 → 字体目录扫描，按"是不是中文正文字体"
 *    打分排序，排除 Bold/Italic 等变体和纯英文字体。
 *  - 返回字体内容 hash：国文这类 ROM 常常是"替换同名字体文件的内容"来换字体，
 *    只看路径判断不出变化，Dart 侧必须按 hash 重新加载。
 *
 * 所有反射都包 try/catch，探测失败只返回 null，绝不影响 App 启动。
 */
class SystemFontPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private lateinit var channel: MethodChannel
    private lateinit var context: Context
    private var probeThread: HandlerThread? = null
    private var probeHandler: Handler? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "pearead/system_font")
        channel.setMethodCallHandler(this)
        // 字体探测会扫描 100+ 系统字库、读取 cmap 并计算采样 hash；
        // 放到独立后台线程，避免首次进入「我的」时阻塞 UI 触发 ANR。
        val thread = HandlerThread("pearead-font-probe").apply { start() }
        probeThread = thread
        probeHandler = Handler(thread.looper)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        probeHandler?.removeCallbacksAndMessages(null)
        probeHandler = null
        probeThread?.quitSafely()
        probeThread = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "read" -> {
                val handler = probeHandler
                if (handler == null) {
                    result.success(read())
                } else {
                    handler.post {
                        try {
                            result.success(read())
                        } catch (t: Throwable) {
                            result.error("FONT_PROBE_FAILED", t.message, null)
                        }
                    }
                }
            }
            else -> result.notImplemented()
        }
    }

    private fun read(): Map<String, Any?> {
        val diag = ArrayList<String>()
        val fontScale = try {
            context.resources.configuration.fontScale.toDouble()
        } catch (t: Throwable) {
            diag += "fontScale 读取失败: ${t.javaClass.simpleName}"
            1.0
        }
        diag += "fontScale=$fontScale"

        // 国文 ROM 不写 Settings.font_family，尽量多探几个可能的 key。
        val settingFamily = probeSettings(diag)
        diag += "Settings.font_family(标准)=${safeSetting(Settings.System.getString(context.contentResolver, "font_family")) ?: "<空>"}"

        reflectDefaultTypeface(diag)
        val propFamily = probeSystemProperties(diag)
        val scanned = scanFontFiles(diag)

        // 统一候选池：path -> 分数（同源取最高分）
        val scored = LinkedHashMap<String, Int>()
        fun add(path: String, bonus: Int) {
            if (path.isEmpty()) return
            val f = File(path)
            if (!f.isFile) return
            val total = score(path) + bonus
            val prev = scored[path]
            if (prev == null || total > prev) scored[path] = total
        }

        // 1) 系统自己的选择最可信：FontManager 完整配置 > fonts.xml 的 sans-serif
        for (choice in fontManagerCandidates(diag)) add(choice.path, choice.bonus)
        for (choice in fontsXmlCandidates(diag)) add(choice.path, choice.bonus)

        // 3) 设置名 / 系统属性命中的文件
        val hint = settingFamily ?: propFamily
        if (!hint.isNullOrBlank()) {
            val tokens = hint.lowercase()
                .split(Regex("[\\s,，、/\\\\\\-_（）()]+"))
                .filter { it.length >= 2 }
            diag += "字体名提示 tokens=${tokens.joinToString("|")}"
            for (p in scanned) {
                val n = File(p).name.lowercase()
                if (tokens.any { n.contains(it) }) add(p, 100)
            }
        }

        // 4) 目录扫描兜底
        for (p in scanned) add(p, 0)

        // 4b) 主题 / 用户字体目录往往是 ROM 当前真正替换的字体所在；
        //     给它们高于系统内置 Noto 的优先级，但仍低于 FontManager 的明确结果。
        for (p in scanned) {
            val low = p.lowercase()
            if (low.startsWith("/data/system/theme/") ||
                low.startsWith("/data/system/fonts/") ||
                low.startsWith("/data/fonts/") ||
                low.startsWith("/data/local/fonts/")
            ) {
                add(p, 380)
                diag += "主题/用户字体候选: ${File(p).name}"
            }
        }

        // 5) ROM 换字体常常只是替换文件、名字看不出是中文。被替换文件的
        //    修改时间会明显新于系统自带字体，这是很强的补充线索。
        val times = scored.keys.map { File(it).lastModified() }.sorted()
        val newest = times.lastOrNull() ?: 0L
        val median = if (times.isEmpty()) 0L else times[times.size / 2]
        val month = 30L * 24 * 60 * 60 * 1000
        if (newest - median > month) {
            for (p in scored.keys.toList()) {
                if (newest - File(p).lastModified() <= 24L * 60 * 60 * 1000) {
                    scored[p] = (scored[p] ?: 0) + 130
                    diag += "近期替换候选: ${File(p).name}"
                }
            }
        }
        diag += "字体修改时间: newest=${formatTime(newest)} median=${formatTime(median)}"

        // 同分时稳定优先无衬线、再优先用户/主题目录，最后按路径字典序。
        // 这修正了"内置 Noto 黑体与 Noto 宋体同分，扫描顺序决定结果"的旧问题。
        val ordered = scored.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { if (looksSerif(File(it.key).name)) 1 else 0 }
                    .thenBy { if (it.key.startsWith("/data/")) 0 else 1 }
                    .thenBy { it.key },
            )
            .map { it.key }

        diag += "排序后前 20 候选:"
        ordered.take(20).forEachIndexed { i, p ->
            val f = File(p)
            diag += "  #${i + 1} ${f.name} score=${scored[p]} path=$p " +
                "size=${f.length()} mtime=${formatTime(f.lastModified())}"
        }

        val chosen = ordered.firstOrNull()
        val details = ordered.take(20).map { p ->
            val f = File(p)
            mapOf(
                "path" to p,
                // 首尾采样 + 文件大小即可识别 ROM 替换同名字体内容，
                // 避免对 20 个动辄十几 MB 的字库做全文件 SHA-256（低配机 ANR 主因）。
                "hash" to sampleHash(p),
                "size" to f.length(),
                "mtime" to f.lastModified(),
                "cjk" to isChineseFont(p),
            )
        }
        diag += "chosen=${chosen ?: "<无>"}"

        // 这两段专门用于在"切换系统字体前后"比对：国文 ROM 很可能不写
        // 标准字体设置，而是直接替换 /system/fonts 下同名字体文件。
        diag += "候选指纹（完整 SHA-256 前 16 位）:"
        details.forEachIndexed { i, d ->
            diag += "  #${i + 1} ${File(d["path"] as String).name} " +
                "hash=${d["hash"] ?: "-"} size=${d["size"]} " +
                "mtime=${formatTime(d["mtime"] as Long)} cjk=${d["cjk"]}"
        }
        diag += "全部字体文件时间指纹（切换前后对比）:"
        scanned.sortedBy { File(it).name.lowercase() }.forEach { p ->
            val f = File(p)
            diag += "  ${f.name}|size=${f.length()}|mtime=${formatTime(f.lastModified())}" +
                "|sample=${sampleHash(p) ?: "-"}|cjk=${isChineseFont(p)}"
        }

        return mapOf(
            "fontScale" to fontScale,
            "fontFamilySetting" to settingFamily,
            "fontProperty" to propFamily,
            "fontPath" to chosen,
            "fontHash" to (details.firstOrNull()?.get("hash")),
            "fontCandidates" to details.map { it["path"] as String },
            "fontDetails" to details,
            "diagnostics" to diag.joinToString("\n"),
        )
    }

    private fun safeSetting(value: String?): String? =
        if (value.isNullOrBlank() || value == "null") null else value

    /** 记录 Typeface 反射结果用于诊断。修正旧版对实例字段用 f.get(null) 的错误。 */
    private fun reflectDefaultTypeface(diag: ArrayList<String>) {
        val tf = Typeface.DEFAULT
        for (fieldName in listOf("mNativeInstance", "native_instance", "mNativeTypeface")) {
            try {
                val f = Typeface::class.java.getDeclaredField(fieldName)
                f.isAccessible = true
                val value = when (f.type) {
                    java.lang.Long.TYPE -> f.get(tf) as? Long
                    java.lang.Integer.TYPE -> (f.get(tf) as? Int)?.toLong()
                    else -> null
                }
                if (value != null) {
                    diag += "Typeface.$fieldName=$value (native 指针，仅供诊断)"
                } else {
                    diag += "Typeface.$fieldName 类型不可解析: ${f.type}"
                }
            } catch (t: Throwable) {
                diag += "Typeface.$fieldName 不可读: ${t.javaClass.simpleName}"
            }
        }
        try {
            val m = Typeface::class.java.getDeclaredMethod("getFamilyName")
            m.isAccessible = true
            val name = m.invoke(tf) as? String
            if (!name.isNullOrBlank()) diag += "Typeface.familyName=$name"
        } catch (t: Throwable) {
            diag += "Typeface.getFamilyName 不可读: ${t.javaClass.simpleName}"
        }
    }

    private data class FontChoice(val path: String, val bonus: Int)

    private fun invokeNoArg(target: Any?, vararg methodNames: String): Any? {
        if (target == null) return null
        for (name in methodNames) {
            try {
                val method = target.javaClass.getMethod(name)
                method.isAccessible = true
                return method.invoke(target)
            } catch (_: Throwable) {
                // 继续尝试下一个候选方法名；ROM 不同隐藏 API 的方法名可能不同。
            }
        }
        return null
    }

    /**
     * Android 10+：先读 FontManager.getFontConfig()，它是系统当前字体配置的
     * 完整快照（会包含 OEM / 主题实际使用的字族和文件），再解析 sans-serif
     * 别名指向的真实字族。旧实现调用不存在的 getSystemFontFamily()，所以
     * 在大多数手机上都会直接掉到 fonts.xml 兜底。
     */
    private fun fontManagerCandidates(diag: ArrayList<String>): List<FontChoice> {
        val out = ArrayList<FontChoice>()
        try {
            val cls = Class.forName("android.graphics.fonts.FontManager")
            val fm = cls.getMethod("getInstance").invoke(null)
            if (fm == null) {
                diag += "FontManager.getInstance 返回空"
                return out
            }
            try {
                val config = cls.getMethod("getFontConfig").invoke(fm)
                if (config != null) {
                    val parsed = parseFontConfig(config, diag)
                    if (parsed.isNotEmpty()) return parsed
                    diag += "FontManager.getFontConfig 未解析到常规字体"
                }
            } catch (t: Throwable) {
                diag += "FontManager.getFontConfig 不可用: ${t.javaClass.simpleName}: ${t.message}"
            }
            // 少数 ROM 暴露旧的直接查询方法，保留兼容。
            try {
                val getFamily = cls.getMethod("getSystemFontFamily", String::class.java)
                for (name in arrayOf("sans-serif", "serif")) {
                    val family = getFamily.invoke(fm, name) ?: continue
                    val fonts = invokeNoArg(family, "getFontList", "getFonts") as? List<*> ?: continue
                    for (font in fonts) {
                        val file = invokeNoArg(font, "getFile") as? File ?: continue
                        if (!file.isFile) continue
                        val bonus = if (name == "sans-serif") 500 else 120
                        out += FontChoice(file.absolutePath, bonus)
                        diag += "FontManager[$name]=${file.name} bonus=$bonus"
                    }
                }
            } catch (t: Throwable) {
                diag += "FontManager.getSystemFontFamily 不可用: ${t.javaClass.simpleName}: ${t.message}"
            }
        } catch (t: Throwable) {
            diag += "FontManager 不可用: ${t.javaClass.simpleName}: ${t.message}"
        }
        return out
    }

    private fun parseFontConfig(config: Any, diag: ArrayList<String>): List<FontChoice> {
        val familiesRaw = invokeNoArg(config, "getFontFamilies", "getFamilies") as? List<*> ?: return emptyList()
        val aliasesRaw = invokeNoArg(config, "getAliases") as? List<*>
        val aliases = LinkedHashMap<String, String>()
        if (aliasesRaw != null) {
            for (alias in aliasesRaw) {
                val name = invokeNoArg(alias, "getName") as? String ?: continue
                val original = invokeNoArg(
                    alias,
                    "getOriginal",
                    "getTarget",
                    "getToName",
                    "getTo",
                ) as? String ?: continue
                if (name.isNotEmpty() && original.isNotEmpty()) aliases[name] = original
            }
        }
        data class FamilyInfo(val name: String, val files: List<String>)
        val families = ArrayList<FamilyInfo>()
        for (rawFamily in familiesRaw) {
            val name = invokeNoArg(rawFamily, "getName") as? String ?: ""
            val fonts = invokeNoArg(rawFamily, "getFontList", "getFonts") as? List<*> ?: continue
            val files = ArrayList<String>()
            for (font in fonts) {
                val file = invokeNoArg(font, "getFile") as? File ?: continue
                if (!file.isFile) continue
                val style = invokeNoArg(font, "getStyle")
                val weight = if (style != null) {
                    (invokeNoArg(style, "getWeight") as? Int) ?: 400
                } else {
                    (invokeNoArg(font, "getWeight") as? Int) ?: 400
                }
                val slant = if (style != null) {
                    (invokeNoArg(style, "getSlant") as? Int) ?: 0
                } else {
                    if ((invokeNoArg(font, "isItalic") as? Boolean) == true) 1 else 0
                }
                if (weight in 350..450 && slant == 0) {
                    files += file.absolutePath
                }
            }
            if (files.isNotEmpty()) families += FamilyInfo(name, files)
        }
        if (families.isEmpty()) return emptyList()

        fun resolve(start: String): String {
            var cur = start
            val seen = HashSet<String>()
            while (seen.add(cur)) {
                val next = aliases[cur] ?: break
                if (next == cur) break
                cur = next
            }
            return cur
        }

        val sansTarget = resolve("sans-serif")
        diag += "FontManager FontConfig: families=${families.size} aliases=${aliases.size} sans-serif->$sansTarget"
        val out = ArrayList<FontChoice>()
        var chosen = families.filter { it.name == sansTarget }
        if (chosen.isEmpty()) chosen = families.filter { it.name.equals(sansTarget, ignoreCase = true) }
        if (chosen.isEmpty()) chosen = families.filter { it.name == "sans-serif" }
        for (family in chosen) {
            for (p in family.files) {
                out += FontChoice(p, 500)
                diag += "FontManager[$sansTarget]=${File(p).name}"
            }
        }
        if (out.isEmpty()) {
            for (family in families) {
                val n = family.name.lowercase()
                if (n.startsWith("sans-serif") || n == "system-ui" || n.startsWith("sans")) {
                    for (p in family.files) {
                        out += FontChoice(p, 260)
                        diag += "FontManager[byName:${family.name}]=${File(p).name}"
                    }
                }
            }
        }
        if (out.isEmpty()) {
            for (family in families) {
                for (p in family.files) {
                    out += FontChoice(p, 40)
                    diag += "FontManager[other:${family.name}]=${File(p).name}"
                }
            }
        }
        return out.distinctBy { it.path to it.bonus }
    }

    /**
     * 解析 fonts.xml：先解析 family 与 alias，再把 sans-serif 解析到它真实指向的
     * 字族（例如 小米的 sans-serif -> misans）。只选 400/常规字形，并给
     * sans-serif 家族最高优先级，避免内置 Noto 黑体与 Noto 宋体同分时随机胜出。
     */
    private fun fontsXmlCandidates(diag: ArrayList<String>): List<FontChoice> {
        val out = ArrayList<FontChoice>()
        val paths = listOf(
            "/data/system/fonts.xml",
            "/data/system/theme/fonts.xml",
            "/system/etc/fonts.xml",
            "/vendor/etc/fonts.xml",
            "/system/fonts/fonts.xml",
            "/product/etc/fonts.xml",
            "/system/product/etc/fonts.xml",
            "/odm/etc/fonts.xml",
            "/system_ext/etc/fonts.xml",
        )
        for (path in paths) {
            val f = File(path)
            if (!f.isFile) continue
            val fileBonus = when {
                path.startsWith("/data/") -> 40
                !path.startsWith("/system/etc/") -> 30
                else -> 20
            }
            try {
                val raw = f.readText(Charsets.UTF_8)
                // AOSP 的 fonts.xml 带 DOCTYPE / 实体声明，而且 DOCTYPE 里可能
                // 有内部实体和换行。必须先把完整 DOCTYPE 整段剥掉，只按
                // "<!DOCTYPE[^>]*>" 会在实体内部第一个 ">" 处提前截断。
                val clean = raw
                    .replace(
                        Regex("""<!DOCTYPE[^>]*\[[\s\S]*?\]\s*>"""),
                        "",
                    )
                    .replace(
                        Regex("""<!DOCTYPE[^>]*>""", RegexOption.DOT_MATCHES_ALL),
                        "",
                    )
                val families = LinkedHashMap<String, MutableList<String>>()
                val aliases = LinkedHashMap<String, String>()
                val parser = Xml.newPullParser()
                parser.setInput(clean.reader())
                var event = parser.eventType
                var familyName = ""
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        when (parser.name) {
                            "family" -> familyName = parser.getAttributeValue(null, "name") ?: ""
                            "font" -> {
                                val fontName = try {
                                    parser.nextText().trim()
                                } catch (_: Throwable) {
                                    parser.getAttributeValue(null, "file")?.trim().orEmpty()
                                }
                                val weight = parser.getAttributeValue(null, "weight")?.toIntOrNull() ?: 400
                                val style = parser.getAttributeValue(null, "style")?.toIntOrNull() ?: 0
                                if (fontName.isNotEmpty() && weight in 350..450 && style == 0) {
                                    val resolved = resolveFontFile(fontName)
                                    if (resolved != null) {
                                        families.getOrPut(familyName.ifEmpty { "fallback" }) {
                                            ArrayList()
                                        }.add(resolved)
                                    }
                                }
                            }
                            "alias" -> {
                                val aliasName = parser.getAttributeValue(null, "name") ?: ""
                                val target = parser.getAttributeValue(null, "to")
                                    ?: parser.getAttributeValue(null, "original")
                                    ?: ""
                                if (aliasName.isNotEmpty() && target.isNotEmpty()) {
                                    aliases[aliasName] = target
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
                val ranked = rankedXmlFonts(families, aliases, path, fileBonus, diag)
                if (ranked.isNotEmpty()) {
                    out.addAll(ranked)
                } else {
                    out.addAll(fontsXmlRegexFallback(path, raw, fileBonus, diag))
                }
            } catch (t: Throwable) {
                diag += "$path 解析失败: ${t.javaClass.simpleName}: ${t.message}"
                try {
                    diag += "$path 原文开头: ${rawHead(f.readText(Charsets.UTF_8))}"
                    out.addAll(
                        fontsXmlRegexFallback(path, f.readText(Charsets.UTF_8), fileBonus, diag),
                    )
                } catch (_: Throwable) {
                    // 无法读取时跳过该文件。
                }
            }
        }
        return out.distinctBy { it.path to it.bonus }
    }

    private fun rankedXmlFonts(
        families: Map<String, List<String>>,
        aliases: Map<String, String>,
        source: String,
        fileBonus: Int,
        diag: ArrayList<String>,
    ): List<FontChoice> {
        if (families.isEmpty()) return emptyList()
        fun resolve(start: String): String {
            var cur = start
            val seen = HashSet<String>()
            while (seen.add(cur)) {
                val next = aliases[cur] ?: break
                if (next == cur) break
                cur = next
            }
            return cur
        }

        val target = resolve("sans-serif")
        val primary = LinkedHashSet<String>()
        primary.addAll(families["sans-serif"].orEmpty())
        primary.addAll(families[target].orEmpty())
        val secondary = LinkedHashSet<String>()
        for ((name, list) in families) {
            val n = name.lowercase()
            if (name == "sans-serif" || name == target) continue
            if (n.startsWith("sans-serif") || n == "system-ui" || n.startsWith("sans")) {
                secondary.addAll(list)
            }
        }
        if (primary.isEmpty() && secondary.isEmpty()) {
            // 没有 sans-serif 说明文件不完整，按常规字体低优先级兜底。
            val fallback = LinkedHashSet<String>()
            for ((_, list) in families) fallback.addAll(list)
            return fallback.map { FontChoice(it, 60 + fileBonus) }
        }
        val out = ArrayList<FontChoice>()
        for (p in primary) {
            out += FontChoice(p, 300 + fileBonus)
            diag += "fonts.xml[sans-serif/$target](${File(source).name})=${File(p).name}"
        }
        for (p in secondary) {
            out += FontChoice(p, 220 + fileBonus)
            diag += "fonts.xml[sans-serif*](${File(source).name})=${File(p).name}"
        }
        return out
    }

    /** XML 解析器失败时的保守兜底：用正则抓 family/alias/font 节点。 */
    private fun fontsXmlRegexFallback(
        path: String,
        raw: String,
        fileBonus: Int,
        diag: ArrayList<String>,
    ): List<FontChoice> {
        val families = LinkedHashMap<String, MutableList<String>>()
        val aliases = LinkedHashMap<String, String>()
        val familyTag = Regex("""<family\b([^>]*)>(.*?)</family>""", RegexOption.DOT_MATCHES_ALL)
        val fontTag = Regex("""<font([^>]*)>(.*?)</font>""", RegexOption.DOT_MATCHES_ALL)
        val aliasTag = Regex("""<alias\b([^>]*)/?>""")
        val nameAttr = Regex("""name\s*=\s*["']([^"']+)["']""")
        val toAttr = Regex("""(?:to|original)\s*=\s*["']([^"']+)["']""")
        val weightAttr = Regex("""weight\s*=\s*["']?(\d+)""")
        val styleAttr = Regex("""style\s*=\s*["']?(\d+)""")
        for (m in familyTag.findAll(raw)) {
            val attrs = m.groupValues[1]
            val familyName = nameAttr.find(attrs)?.groupValues?.get(1) ?: "fallback"
            val body = m.groupValues[2]
            for (fm in fontTag.findAll(body)) {
                val fontAttrs = fm.groupValues[1]
                val fileName = fm.groupValues[2].trim()
                val weight = weightAttr.find(fontAttrs)?.groupValues?.get(1)?.toIntOrNull() ?: 400
                val style = styleAttr.find(fontAttrs)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (fileName.isEmpty() || weight !in 350..450 || style != 0) continue
                val resolved = resolveFontFile(fileName) ?: continue
                families.getOrPut(familyName) { ArrayList() }.add(resolved)
            }
        }
        for (m in aliasTag.findAll(raw)) {
            val attrs = m.groupValues[1]
            val aliasName = nameAttr.find(attrs)?.groupValues?.get(1) ?: continue
            val target = toAttr.find(attrs)?.groupValues?.get(1) ?: continue
            aliases[aliasName] = target
        }
        val ranked = rankedXmlFonts(families, aliases, path, fileBonus, diag)
        if (ranked.isEmpty()) diag += "$path 正则兜底未命中常规字重 font 节点"
        return ranked
    }

    private fun rawHead(raw: String): String =
        raw.replace(Regex("""\s+"""), " ").take(240)

    /**
     * 国文 ROM 的字体选择不写标准 font_family。这里把 System / Secure /
     * Global 三张表里常见的字体键都扫一遍，既用于找真实字体来源，也用于
     * 用户切换字体前后比对诊断日志。
     */
    private fun probeSettings(diag: ArrayList<String>): String? {
        val keys = listOf(
            // 标准 / AOSP 常见
            "font_family", "system_font_family", "default_font_family",
            "font_family_name", "typeface_family", "typeface", "font",
            "font_name", "current_font", "current_font_family",
            "preferred_font_family", "font_path", "system_font_path",
            // 国文 / 阅读器 / 主题类 ROM 可能使用的私有键
            "guodian_font", "guodian_font_family", "guowen_font",
            "guowen_font_family", "reader_font", "reader_font_family",
            "book_font", "epd_font", "ink_font", "theme_font",
            "theme_font_family", "theme_font_path", "custom_font",
            "custom_font_path", "sys_font", "sys_font_family",
            // 其他国产 ROM 常见命名
            "miui_font", "miui_font_family", "huawei_font_family",
            "oppo_font_family", "vivo_font_family",
        )
        val found = LinkedHashMap<String, String>()
        val cr = context.contentResolver
        for (table in listOf("System", "Secure", "Global")) {
            var tableFailureLogged = false
            for (key in keys) {
                try {
                    val value = safeSetting(
                        when (table) {
                            "System" -> Settings.System.getString(cr, key)
                            "Secure" -> Settings.Secure.getString(cr, key)
                            else -> Settings.Global.getString(cr, key)
                        },
                    )
                    if (value != null) {
                        found["$table.$key"] = value
                        diag += "Settings[$table.$key]=$value"
                    }
                } catch (t: Throwable) {
                    if (!tableFailureLogged) {
                        diag += "Settings[$table] 读取失败: ${t.javaClass.simpleName}: ${t.message}"
                        tableFailureLogged = true
                    }
                }
            }
        }
        if (found.isEmpty()) {
            diag += "Settings 字体相关键均未命中"
        } else {
            diag += "Settings 字体相关键命中 ${found.size} 个"
        }
        return preferredFontHint(found.values)
    }

    /** 国文等定制 ROM 常用私有属性记录当前字体。扫描全部命中项，不再遇到第一个就返回。 */
    private fun probeSystemProperties(diag: ArrayList<String>): String? {
        val keys = listOf(
            "persist.sys.font", "persist.sys.font_family", "persist.sys.fontfamily",
            "persist.sys.font_style", "persist.sys.theme.font",
            "persist.sys.theme.font_family", "sys.font", "sys.font.family",
            "ro.font", "ro.font.family", "vendor.font", "vendor.font.family",
            "ro.vendor.font", "ro.vendor.font.family",
            "persist.vendor.font", "persist.vendor.font.family",
            "ro.system.font", "ro.system.font.family",
            "ro.build.font", "ro.build.font.family",
            "ro.com.google.font", "guodian.font", "guowen.font",
        )
        val found = LinkedHashMap<String, String>()
        try {
            val cls = Class.forName("android.os.SystemProperties")
            val get = cls.getMethod("get", String::class.java)
            for (key in keys) {
                val value = safeSetting(get.invoke(null, key) as? String)
                if (value != null) {
                    found[key] = value
                    diag += "prop[$key]=$value"
                }
            }
        } catch (t: Throwable) {
            diag += "SystemProperties 不可读: ${t.javaClass.simpleName}: ${t.message}"
        }
        if (found.isEmpty()) diag += "SystemProperties 字体相关键均未命中"
        return preferredFontHint(found.values)
    }

    /** 字体名提示里带路径或常见字体名的值优先级更高。 */
    private fun preferredFontHint(values: Collection<String>): String? {
        val needles = listOf(
            "ttf", "otf", "ttc", "font", "noto", "source", "han", "cjk",
            "siyuan", "founder", "方正", "思源", "文悦", "汉仪", "霞鹜",
        )
        return values.firstOrNull { v ->
            val low = v.lowercase()
            needles.any { low.contains(it) }
        } ?: values.firstOrNull()
    }

    private fun resolveFontFile(name: String): String? {
        val clean = name.substringAfterLast('/')
        if (clean.isEmpty()) return null
        for (dir in FONT_DIRS) {
            val f = File(dir, clean)
            if (f.isFile) return f.absolutePath
        }
        return null
    }

    private fun scanFontFiles(diag: ArrayList<String>): List<String> {
        val out = ArrayList<String>()
        for (dir in FONT_DIRS) {
            try {
                val f = File(dir)
                if (!f.isDirectory) continue
                val hits = (f.listFiles() ?: continue)
                    .filter { it.isFile && it.length() > 80 * 1024 }
                    .filter {
                        it.name.lowercase().let { n ->
                            n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc")
                        }
                    }
                    .map { it.absolutePath }
                if (hits.isNotEmpty()) {
                    diag += "$dir -> ${hits.size} 个字体文件: " +
                        hits.joinToString(", ") { File(it).name }
                    out.addAll(hits)
                }
            } catch (t: Throwable) {
                diag += "$dir 不可读: ${t.javaClass.simpleName}"
            }
        }
        return out.distinct()
    }

    private fun isChineseFont(path: String): Boolean {
        val n = File(path).name.lowercase()
        val keys = listOf(
            "notosanscjk", "notoserifcjk", "notosanssc", "notoserifsc",
            "sourcehan", "source-han", "siyuan", "思源", "droidsansfallback",
            "wqy", "ukai", "uming", "founder", "方正", "汉仪", "文悦",
            "霞鹜", "lxgw", "sarasa", "更纱", "hanyi", "fandol", "arphic",
            "msyh", "simsun", "simhei", "kaiti", "fangsong", "songti",
            "heiti", "cjk",
            // 国产 ROM 常见内置中文字体
            "misans", "mi-sans", "mipro", "miui", "opposans", "oplus",
            "oneplus", "vivosans", "harmonyos", "hmsans", "honorsans",
            "hwsans", "alibaba", "puhuiti", "dengxian",
        )
        if (keys.any { n.contains(it) }) return true
        // 名称识别不到的（如主题里重命名的文件）直接检查 cmap 是否有汉字字形。
        return fontSupportsChinese(path)
    }

    private fun looksSerif(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("serif") || n.contains("song") ||
            n.contains("ming") || n.contains("宋")
    }

    private fun fontSupportsChinese(path: String): Boolean {
        val f = File(path)
        if (!f.isFile || f.length() < 64) return false
        val key = "$path|${f.length()}|${f.lastModified()}"
        cjkCoverageCache[key]?.let { return it }
        val supported = try {
            probeChineseGlyphs(f)
        } catch (_: Throwable) {
            false
        }
        if (cjkCoverageCache.size > 512) cjkCoverageCache.clear()
        cjkCoverageCache[key] = supported
        return supported
    }

    /** 读取 SFNT/TTC 的 cmap，确认字体真的含"中/国/字"等汉字字形。 */
    private fun probeChineseGlyphs(file: File): Boolean {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 12) return false
            val tag = readU32BE(raf)
            val fontOffset: Long
            if (tag == 0x74746366L) { // 'ttcf'
                raf.seek(8)
                val numFonts = readU32BE(raf)
                if (numFonts <= 0) return false
                fontOffset = readU32BE(raf)
            } else {
                fontOffset = 0L
            }
            raf.seek(fontOffset)
            val sfnt = readU32BE(raf)
            if (sfnt != 0x00010000L && sfnt != 0x4F54544FL && sfnt != 0x74727565L) return false
            val numTables = readU16BE(raf)
            if (numTables <= 0 || numTables > 4096) return false
            var cmapOffset = -1L
            for (i in 0 until numTables) {
                raf.seek(fontOffset + 12 + i * 16L)
                val tableTag = readU32BE(raf)
                raf.skipBytes(4)
                val tableOffset = readU32BE(raf)
                raf.skipBytes(4)
                if (tableTag == 0x636D6170L) {
                    cmapOffset = tableOffset
                    break
                }
            }
            if (cmapOffset < 0) return false
            raf.seek(cmapOffset)
            raf.skipBytes(2)
            val numSubtables = readU16BE(raf)
            if (numSubtables <= 0 || numSubtables > 256) return false
            data class CmapSub(val platform: Int, val encoding: Int, val offset: Long)
            val subs = ArrayList<CmapSub>()
            for (i in 0 until numSubtables) {
                raf.seek(cmapOffset + 4 + i * 8L)
                val platform = readU16BE(raf)
                val encoding = readU16BE(raf)
                val subOffset = readU32BE(raf)
                if (subOffset >= 0 && cmapOffset + subOffset < raf.length()) {
                    subs += CmapSub(platform, encoding, cmapOffset + subOffset)
                }
            }
            val probes = intArrayOf(0x4E2D, 0x56FD, 0x5B57) // 中 国 字
            val ordered = subs.sortedWith(
                compareByDescending<CmapSub> {
                    it.platform == 3 && it.encoding == 10 || it.platform == 0 && it.encoding == 4
                }.thenByDescending {
                    it.platform == 3 && (it.encoding == 1 || it.encoding == 0) ||
                        it.platform == 0
                },
            )
            for (sub in ordered) {
                raf.seek(sub.offset)
                val format = readU16BE(raf)
                val hits = when (format) {
                    12 -> format12Hits(raf, sub.offset, probes)
                    4 -> format4Hits(raf, sub.offset, probes)
                    else -> 0
                }
                if (hits >= 2) return true
            }
        }
        return false
    }

    private fun format12Hits(raf: RandomAccessFile, subOffset: Long, probes: IntArray): Int {
        raf.seek(subOffset + 12)
        val numGroups = readU32BE(raf).toInt()
        if (numGroups <= 0) return 0
        val limit = minOf(numGroups, 20000)
        var hits = 0
        for (p in probes) {
            var lo = 0
            var hi = limit - 1
            var found = false
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                raf.seek(subOffset + 16 + mid * 12L)
                val start = readU32BE(raf)
                val end = readU32BE(raf)
                val cp = p.toLong()
                when {
                    cp < start -> hi = mid - 1
                    cp > end -> lo = mid + 1
                    else -> {
                        found = true
                        break
                    }
                }
            }
            if (found) hits++
        }
        return hits
    }

    private fun format4Hits(raf: RandomAccessFile, subOffset: Long, probes: IntArray): Int {
        raf.seek(subOffset + 6)
        val segCount = readU16BE(raf) / 2
        if (segCount <= 0 || segCount > 65535) return 0
        val endCodes = subOffset + 14
        val startCodes = endCodes + segCount * 2L + 2
        val idDeltas = startCodes + segCount * 2L
        val idRangeOffsets = idDeltas + segCount * 2L
        var hits = 0
        for (p in probes) {
            var lo = 0
            var hi = segCount - 1
            var seg = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                raf.seek(endCodes + mid * 2L)
                val end = readU16BE(raf)
                if (end < p) {
                    lo = mid + 1
                } else {
                    seg = mid
                    hi = mid - 1
                }
            }
            if (seg < 0) continue
            raf.seek(startCodes + seg * 2L)
            val start = readU16BE(raf)
            if (p < start) continue
            raf.seek(idRangeOffsets + seg * 2L)
            val range = readU16BE(raf)
            if (range == 0) {
                raf.seek(idDeltas + seg * 2L)
                val delta = readU16BE(raf)
                if (((p + delta) and 0xFFFF) != 0) hits++
            } else {
                val address = idRangeOffsets + seg * 2L + range + (p - start) * 2L
                if (address + 2 <= raf.length()) {
                    raf.seek(address)
                    if (readU16BE(raf) != 0) hits++
                }
            }
        }
        return hits
    }

    private fun readU16BE(raf: RandomAccessFile): Int {
        val bytes = ByteArray(2)
        raf.readFully(bytes)
        return ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
    }

    private fun readU32BE(raf: RandomAccessFile): Long {
        val bytes = ByteArray(4)
        raf.readFully(bytes)
        return ((bytes[0].toLong() and 0xFF) shl 24) or
            ((bytes[1].toLong() and 0xFF) shl 16) or
            ((bytes[2].toLong() and 0xFF) shl 8) or
            (bytes[3].toLong() and 0xFF)
    }

    /** 分数越高越像"系统当前中文字体正文"。 */
    private fun score(path: String): Int {
        val n = File(path).name.lowercase()

        // 先识别"明确的中文字库"。必须放在所有通用规则之前：
        // 之前靠 "ming" 这种短词命中，结果 ComingSoon.ttf（手写英文字体）
        // 里的 "com-ing" 被当成明体，分数盖过了真正的 NotoSansCJK。
        if (isChineseFont(path)) {
            // 中文字体直接压过一切都来自 fonts.xml 的英文字体加分。
            var s = 1000
            if (isVariant(n)) s -= 400
            if (n.contains("regular") || n.contains("normal") || n.contains("400")) s += 20
            return s
        }

        var s = 0
        // 通用中文风格名：只用完整的词，避免 "ComingSoon" 里的 "ming" 误命中。
        val generic = listOf("heiti", "songti", "kaiti", "fangsong", "sanssc", "serifsc", "hans")
        if (generic.any { n.contains(it) }) s += 60
        if (n.contains("regular") || n.contains("normal") || n.contains("book") || n.contains("400")) {
            s += 40
        }
        if (isVariant(n)) s -= 300
        if (n.startsWith("roboto") || n == "droidsans.ttf" ||
            n.contains("mono") || n.contains("latin") ||
            n.contains("emoji") || n.contains("symbol")
        ) {
            s -= 200
        }
        // ROM 放到 data/sdcard 的往往是用户或厂商替换字体
        if (path.startsWith("/data/") || path.startsWith("/sdcard/") ||
            path.startsWith("/storage/") || path.startsWith("/mnt/")
        ) {
            s += 30
        }
        // 不再因为 .ttc 扣分：中文正文字体几乎都是 TTC 集合。
        return s
    }

    /** 排除粗体/斜体/细体等变体：它们不是系统正文字体。 */
    private fun isVariant(n: String): Boolean {
        val bad = listOf(
            "bold", "italic", "oblique", "black", "thin", "light",
            "extrabold", "semibold", "extralight", "semilight", "medium",
            "condensed", "cond", "narrow", "heavy", "demi",
        )
        return bad.any { n.contains(it) }
    }

    /** 快速指纹：首尾各 16KB + 文件大小，用于给全部字体做切换前后对比。 */
    private fun sampleHash(path: String): String? = try {
        val f = File(path)
        val size = f.length()
        val md = MessageDigest.getInstance("SHA-256")
        md.update(size.toString().toByteArray(Charsets.UTF_8))
        f.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            val head = input.read(buf)
            if (head > 0) md.update(buf, 0, head)
            if (size > buf.size * 2L) {
                input.channel.position(size - buf.size)
                val tail = input.read(buf)
                if (tail > 0) md.update(buf, 0, tail)
            } else if (size > buf.size) {
                val rest = input.read(buf)
                if (rest > 0) md.update(buf, 0, rest)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }.take(12)
    } catch (_: Throwable) {
        null
    }

    private fun formatTime(time: Long): String = try {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        fmt.format(java.util.Date(time))
    } catch (_: Throwable) {
        time.toString()
    }

    companion object {
        private val cjkCoverageCache = ConcurrentHashMap<String, Boolean>()

        private val FONT_DIRS = listOf(
            "/system/fonts",
            "/system/font",
            "/system/product/fonts",
            "/system_ext/fonts",
            "/product/fonts",
            "/odm/fonts",
            "/vendor/fonts",
            "/vendor/overlay",
            "/data/fonts",
            "/data/fonts/files",
            "/data/local/fonts",
            "/data/misc/fonts",
            "/data/system/fonts",
            "/data/system/theme",
            "/data/system/theme/fonts",
            "/data/theme",
            "/data/theme/fonts",
            "/sdcard/Fonts",
            "/sdcard/fonts",
            "/sdcard/Download",
            "/storage/emulated/0/Fonts",
            "/storage/emulated/0/fonts",
            "/storage/emulated/0/Download",
            "/mnt/sdcard/Fonts",
            "/mnt/sdcard/fonts",
        )
    }
}
