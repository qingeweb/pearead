package com.pearead.pearead

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.view.PixelCopy
import android.view.Window
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLConnection
import java.util.ArrayDeque
import java.util.UUID

class ReaderEpubPlugin : FlutterPlugin, ActivityAware {
    private var windowProvider: () -> android.view.Window? = { null }
    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        binding.platformViewRegistry.registerViewFactory(
            "pearead/reader_epub", ReaderEpubFactory(binding.applicationContext, binding.binaryMessenger) { windowProvider() },
        )
    }
    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) = Unit
    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        windowProvider = { binding.activity.window }
    }
    override fun onDetachedFromActivityForConfigChanges() { windowProvider = { null } }
    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        windowProvider = { binding.activity.window }
    }
    override fun onDetachedFromActivity() { windowProvider = { null } }
}

private class ReaderEpubFactory(
    private val context: Context,
    private val messenger: BinaryMessenger,
    private val windowProvider: () -> android.view.Window?,
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView =
        ReaderEpubView(context, messenger, viewId, args as? Map<*, *> ?: emptyMap<Any, Any>(), windowProvider)
}

/** Keep Chromium's native selection handles, with its actions owned by Flutter. */
private class ReaderEpubWebView(context: Context) : WebView(context) {
    private fun withoutMenu(callback: ActionMode.Callback) = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            val accepted = callback.onCreateActionMode(mode, menu)
            menu.clear()
            return accepted
        }
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            callback.onPrepareActionMode(mode, menu)
            menu.clear()
            return false
        }
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
        override fun onDestroyActionMode(mode: ActionMode) = callback.onDestroyActionMode(mode)
        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            if (callback is ActionMode.Callback2) callback.onGetContentRect(mode, view, outRect)
            else super.onGetContentRect(mode, view, outRect)
        }
    }
    override fun startActionMode(callback: ActionMode.Callback): ActionMode? =
        super.startActionMode(withoutMenu(callback))
    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? =
        super.startActionMode(withoutMenu(callback), type)
}

@SuppressLint("SetJavaScriptEnabled")
private class ReaderEpubView(
    private val context: Context,
    messenger: BinaryMessenger,
    id: Int,
    arguments: Map<*, *>,
    private val windowProvider: () -> Window?,
) : PlatformView {
    private data class Prepared(
        val epoch: Long, val section: Int, val key: String, val revision: Any,
        val html: String, val projection: JSONObject, val offset: Int,
        val chapterId: String = "", val decorations: JSONArray = JSONArray(),
    )
    private data class PreparedWindow(
        val epoch: Long, val documents: List<Prepared>, val activeKey: String,
        val anchor: JSONObject, val hasPrevious: Boolean, val hasNext: Boolean,
        val nonce: String,
    )
    private data class Movement(val value: JSONObject, val result: MethodChannel.Result?)
    private val host = "reader.pearead.invalid"
    private val handler = Handler(Looper.getMainLooper())
    private val frame = FrameLayout(context)
    private val channel = MethodChannel(messenger, "pearead/reader_epub/$id")
    private val web = ReaderEpubWebView(context)
    private val appRoot = File(context.applicationInfo.dataDir).canonicalFile
    private val root = File(arguments["directory"]?.toString() ?: "").canonicalFile
    @Volatile private var allowedPrivateAssets = readPrivateAssets(arguments["privateAssets"])
    private val sections = (arguments["sections"] as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.get("path") as? String } ?: emptyList()
    private var section = (arguments["section"] as? Number)?.toInt()?.coerceIn(0, (sections.size - 1).coerceAtLeast(0)) ?: 0
    private var options = JSONObject(arguments["options"] as? Map<*, *> ?: emptyMap<Any, Any>())
    @Volatile private var prepared: Prepared? = null
    @Volatile private var preparedWindow: PreparedWindow? = null
    private var epoch = 0L
    private var bootedEpoch = -1L
    private var sequence = 0L
    private var layoutRevision = 0
    private var ready = false
    private var disposed = false
    private var prepareResult: MethodChannel.Result? = null
    private var movement: Movement? = null
    private var capturing = false
    private val movements = ArrayDeque<Movement>()
    private var turn: ReaderEpubTurnView? = null
    private var boundaryTurn = false
    private val latestDecorations = mutableMapOf<String, JSONObject>()
    private var lastPosition: JSONObject? = null
    private var movementTimeout: Runnable? = null
    private var prepareTimeout: Runnable? = null
    private var boundaryTimeout: Runnable? = null
    // 翻页快照复用两块缓冲（当前页 / 目标页），避免每翻一页分配并回收整屏
    // ARGB_8888 位图造成 GC 抖动与卡顿；位图由本 View 在 dispose 时统一回收。
    private val scratch = arrayOfNulls<Bitmap>(2)
    private var backgroundKey = ""
    private var backgroundBitmap: Bitmap? = null
    private val runtime = context.assets.open("reader_epub.js").bufferedReader().use { it.readText() }

    init {
        require(root.path.startsWith(appRoot.path + File.separator)) { "EPUB目录必须位于应用私有目录" }
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            databaseEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            textZoom = 100
        }
        applyDefaultFontFamily(options)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.addJavascriptInterface(object {
            @JavascriptInterface fun event(message: String) {
                handler.post {
                    if (!disposed) try { receive(JSONObject(message)) }
                    catch (error: Exception) { nativeError("INVALID_EVENT", error.message ?: "EPUB 事件无效") }
                }
            }
        }, "FqReader")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse = resource(request.url, request.isForMainFrame)
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (isPreparedNavigation(request.url)) return false
                if (request.isForMainFrame) emit(JSONObject().put("type", "link").put("url", request.url.toString()).put("sourceOffset", JSONObject.NULL))
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                val current = prepared ?: return
                if (disposed || Uri.parse(url).getQueryParameter("__fq_load") != current.epoch.toString() || bootedEpoch == current.epoch) return
                bootedEpoch = current.epoch
                val window = preparedWindow
                if (window != null) view.evaluateJavascript("$runtime\n;window.__fqEpub.bootWindow(${windowValue(window)});", null)
                else {
                    val value = JSONObject().put("docKey", current.key).put("contentRevision", current.revision)
                        .put("section", current.section).put("offset", current.offset).put("options", options).put("projection", current.projection)
                    view.evaluateJavascript("$runtime\n;window.__fqEpub.boot($value);", null)
                }
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (request.isForMainFrame && request.url.getQueryParameter("__fq_load") == prepared?.epoch.toString()) failPending("LOAD_FAILED", error.description.toString())
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                failPending("RENDERER_GONE", "EPUB 渲染进程已退出，请重新打开阅读页")
                return true
            }
        }
        frame.addView(web, FrameLayout.LayoutParams(-1, -1))
        channel.setMethodCallHandler { call, result ->
            if (disposed) { result.error("CLOSED", "EPUB 已关闭", null); return@setMethodCallHandler }
            when (call.method) {
                "apply" -> {
                    val updated = JSONObject(call.arguments as? Map<*, *> ?: emptyMap<Any, Any>())
                    if (updated.toString() != options.toString()) {
                        options = updated
                        applyDefaultFontFamily(updated)
                        if (bootedEpoch == prepared?.epoch) { ready = false; web.evaluateJavascript("window.__fqEpub.apply($options);", null) }
                    }
                    result.success(null)
                }
                "command" -> {
                    val value = JSONObject(call.arguments as? Map<*, *> ?: emptyMap<Any, Any>())
                    when (value.optString("name")) {
                        "prepare" -> prepare(value, result)
                        "prepareWindow" -> prepareWindow(value, result)
                        else -> command(value, result)
                    }
                }
                else -> result.notImplemented()
            }
        }
    }

    private fun matches(value: JSONObject): Boolean {
        return documentFor(value) != null
    }

    private fun documentFor(value: JSONObject): Prepared? =
        (preparedWindow?.documents ?: listOfNotNull(prepared)).find {
            value.optString("docKey") == it.key && value.opt("contentRevision").toString() == it.revision.toString()
        }

    private fun decorationKey(document: Prepared) = "${document.key}\u0000${document.revision}"

    private fun readPrivateAssets(value: Any?): Set<String> {
        if (value == null || value === JSONObject.NULL) return emptySet()
        val paths = when (value) {
            is JSONArray -> (0 until value.length()).map { value.get(it) }
            is List<*> -> value
            else -> throw IllegalArgumentException("privateAssets 必须是绝对路径列表")
        }
        return paths.map { item ->
            val path = item as? String ?: throw IllegalArgumentException("privateAssets 路径必须是字符串")
            val file = File(path)
            require(file.isAbsolute) { "privateAssets 路径必须是绝对路径" }
            val canonical = file.canonicalFile
            require(canonical.path.startsWith(appRoot.path + File.separator)) { "privateAssets 必须位于应用私有目录" }
            canonical.path
        }.toSet()
    }

    private fun projection(value: JSONObject): JSONObject? {
        val raw = value.optJSONObject("projection") ?: return null
        val result = JSONObject(raw.toString())
        if (value.has("sourceLength")) result.put("sourceLength", value.getInt("sourceLength"))
        return result
    }

    private fun prepare(value: JSONObject, result: MethodChannel.Result) {
        val nextSection = value.optInt("section", section)
        if (nextSection !in sections.indices || value.optString("docKey").isEmpty() || !value.has("html")) {
            result.error("BAD_PREPARATION", "EPUB 章节或投影无效", null); return
        }
        val projection = projection(value) ?: run { result.error("BAD_PROJECTION", "缺少 EPUB 位置投影", null); return }
        val assets = try { readPrivateAssets(value.opt("privateAssets")) } catch (error: Exception) {
            result.error("BAD_PRIVATE_ASSETS", error.message, null); return
        }
        cancelPending("SUPERSEDED", "EPUB 正文已更新", keepBoundary = boundaryTurn)
        section = nextSection; ready = false; layoutRevision = 0; lastPosition = null
        latestDecorations.clear(); preparedWindow = null; allowedPrivateAssets = assets
        val current = Prepared(++epoch, section, value.getString("docKey"), value.opt("contentRevision") ?: 0,
            withViewport(value.getString("html")), projection, value.optInt("offset", 0))
        prepared = current
        prepareResult = result
        prepareTimeout = Runnable { if (prepared === current && prepareResult != null) failPending("PREPARE_TIMEOUT", "EPUB 排版超时") }.also { handler.postDelayed(it, 30000) }
        val path = sections[section].split('/').joinToString("/") { Uri.encode(it) }
        web.loadUrl("https://$host/$path?__fq_load=${current.epoch}")
    }

    private fun prepareWindow(value: JSONObject, result: MethodChannel.Result) {
        val incoming = value.optJSONArray("documents")
        if (incoming == null || incoming.length() == 0) { result.error("BAD_PREPARATION", "连续章节窗口为空", null); return }
        val nextEpoch = epoch + 1
        val documents = mutableListOf<Prepared>()
        for (index in 0 until incoming.length()) {
            val item = incoming.optJSONObject(index)
            val nextSection = item?.optInt("section", -1) ?: -1
            if (item == null || nextSection !in sections.indices || item.optString("docKey").isEmpty() || !item.has("html")) {
                result.error("BAD_PREPARATION", "连续章节窗口内容无效", null); return
            }
            val projected = projection(item) ?: run { result.error("BAD_PROJECTION", "连续章节缺少位置投影", null); return }
            documents.add(Prepared(nextEpoch, nextSection, item.getString("docKey"), item.opt("contentRevision") ?: 0,
                withViewport(item.getString("html")), projected, 0, item.optString("chapterId"), item.optJSONArray("decorations") ?: JSONArray()))
        }
        if (documents.map { it.key }.distinct().size != documents.size) { result.error("BAD_PREPARATION", "连续章节标识重复", null); return }
        val activeKey = value.optString("activeDocKey")
        val active = documents.find { it.key == activeKey } ?: run { result.error("BAD_PREPARATION", "当前章节不在连续窗口中", null); return }
        val anchor = value.optJSONObject("anchor") ?: JSONObject().put("docKey", active.key).put("offset", 0).put("viewportY", 0)
        if (documents.none { it.key == anchor.optString("docKey") }) { result.error("BAD_PREPARATION", "连续章节锚点不在窗口中", null); return }
        val assets = try { readPrivateAssets(value.opt("privateAssets")) } catch (error: Exception) {
            result.error("BAD_PRIVATE_ASSETS", error.message, null); return
        }
        val reuse = preparedWindow != null && bootedEpoch == prepared?.epoch
        if (reuse) {
            prepareTimeout?.let(handler::removeCallbacks); prepareTimeout = null
            prepareResult?.error("SUPERSEDED", "EPUB 连续窗口已更新", null); prepareResult = null
            val pending = movement
            if (pending != null && documents.none { pending.value.optString("docKey") == it.key && pending.value.opt("contentRevision").toString() == it.revision.toString() }) {
                movementTimeout?.let(handler::removeCallbacks); movementTimeout = null
                pending.result?.error("STALE_DOCUMENT", "EPUB 章节已离开连续窗口", null); movement = null
                if (!boundaryTurn) removeTurn()
            }
        } else cancelPending("SUPERSEDED", "EPUB 连续窗口已更新", keepBoundary = boundaryTurn)
        epoch = nextEpoch; section = active.section; ready = false; lastPosition = null
        if (!reuse) layoutRevision = 0
        val window = PreparedWindow(epoch, documents.toList(), active.key, JSONObject(anchor.toString()),
            value.optBoolean("hasPrevious"), value.optBoolean("hasNext"), UUID.randomUUID().toString().replace("-", ""))
        preparedWindow = window; prepared = active; allowedPrivateAssets = assets
        latestDecorations.clear()
        for (document in documents) latestDecorations[decorationKey(document)] = JSONObject().put("name", "decorations")
            .put("docKey", document.key).put("contentRevision", document.revision).put("ranges", document.decorations)
        prepareResult = result
        prepareTimeout = Runnable { if (preparedWindow === window && prepareResult != null) failPending("PREPARE_TIMEOUT", "EPUB 连续窗口排版超时") }.also { handler.postDelayed(it, 30000) }
        if (reuse) {
            bootedEpoch = epoch
            web.evaluateJavascript("window.__fqEpub.prepareWindow(${windowValue(window)});", null)
        } else web.loadUrl("https://$host/__reader_window?__fq_load=$epoch")
    }

    private fun documentUrl(document: Prepared): String {
        val path = sections[document.section].split('/').joinToString("/") { Uri.encode(it) }
        return "https://$host/$path?__fq_load=${document.epoch}&__fq_doc=${Uri.encode(document.key)}&__fq_revision=${Uri.encode(document.revision.toString())}"
    }

    private fun windowValue(window: PreparedWindow): JSONObject {
        val documents = JSONArray()
        for (document in window.documents) documents.put(JSONObject().put("chapterId", document.chapterId).put("section", document.section)
            .put("docKey", document.key).put("contentRevision", document.revision).put("sourceLength", document.projection.optInt("sourceLength"))
            .put("decorations", document.decorations).put("url", documentUrl(document)))
        return JSONObject().put("documents", documents).put("activeDocKey", window.activeKey).put("anchor", window.anchor)
            .put("hasPrevious", window.hasPrevious).put("hasNext", window.hasNext).put("options", options)
    }

    private fun isPreparedNavigation(uri: Uri): Boolean {
        if (uri.scheme != "https" || uri.host != host) return false
        val window = preparedWindow
        if (window != null) {
            if (uri.path == "/__reader_window" && uri.getQueryParameter("__fq_load") == window.epoch.toString()) return true
            return window.documents.any { uri.path?.removePrefix("/") == sections[it.section] && uri.getQueryParameter("__fq_doc") == it.key && uri.getQueryParameter("__fq_revision") == it.revision.toString() }
        }
        val current = prepared ?: return false
        return uri.path?.removePrefix("/") == sections[current.section] && uri.getQueryParameter("__fq_load") == current.epoch.toString()
    }

    private fun withViewport(html: String): String {
        val clean = html.replace(Regex("<meta\\b[^>]*(?:name\\s*=\\s*['\"]?viewport['\"]?|http-equiv\\s*=\\s*['\"]?Content-Security-Policy['\"]?)[^>]*>", RegexOption.IGNORE_CASE), "")
        val meta = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\">"
        val head = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE).find(clean)
        return if (head != null) clean.substring(0, head.range.last + 1) + meta + clean.substring(head.range.last + 1) else meta + clean
    }

    private fun withBootstrap(document: Prepared, nonce: String): String {
        val childOptions = JSONObject(options.toString()).put("embedded", true).put("paged", false)
        val value = JSONObject().put("docKey", document.key).put("contentRevision", document.revision).put("section", document.section)
            .put("offset", 0).put("options", childOptions).put("projection", document.projection)
        val json = value.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val script = "<script nonce=\"$nonce\">${runtime.replace("</", "<\\/")}\n;{const value=$json;value.options.viewportHeight=parent.innerHeight;window.__fqEpub.boot(value);}</script>"
        val end = Regex("</body\\s*>", RegexOption.IGNORE_CASE).find(document.html)
        return if (end == null) document.html + script else document.html.substring(0, end.range.first) + script + document.html.substring(end.range.first)
    }

    private fun command(value: JSONObject, result: MethodChannel.Result?) {
        if (!matches(value)) { result?.error("STALE_DOCUMENT", "EPUB 章节已变化", null); return }
        when (value.optString("name")) {
            "next", "previous", "goTo", "go", "page", "fraction", "scrollAdvance", "refresh" -> {
                if (preparedWindow == null && value.has("section") && value.optInt("section") != section) {
                    result?.error("PREPARE_REQUIRED", "跨章跳转须先准备目标章节投影", null); return
                }
                value.put("requestId", "native-${++sequence}")
                movements.add(Movement(value, result)); dispatchMovement()
            }
            "decorations" -> {
                documentFor(value)?.let { latestDecorations[decorationKey(it)] = JSONObject(value.toString()).put("follow", false) }
                if (ready) web.evaluateJavascript("window.__fqEpub.command($value);", null)
                result?.success(null)
            }
            "clearSelection" -> {
                if (bootedEpoch == prepared?.epoch) web.evaluateJavascript("window.__fqEpub.command($value);", null)
                result?.success(null)
            }
            "getRect" -> {
                if (!ready) result?.error("NOT_READY", "EPUB 布局尚未就绪", null)
                else web.evaluateJavascript("window.__fqEpub.command($value);") { result?.success(null) }
            }
            else -> { nativeError("UNSUPPORTED_COMMAND", "不支持的 EPUB 命令: ${value.optString("name")}"); result?.error("UNSUPPORTED_COMMAND", value.optString("name"), null) }
        }
    }

    private fun dispatchMovement() {
        if (!ready || disposed || capturing || movement != null || turn != null || movements.isEmpty()) return
        val next = movements.removeFirst()
        if (!matches(next.value)) { next.result?.error("STALE_DOCUMENT", "EPUB 章节已变化", null); dispatchMovement(); return }
        val name = next.value.optString("name")
        val animated = name in listOf("next", "previous", "page", "fraction") && next.value.optBoolean("animate", true)
        val requestedAnimation = options.optString("animation", options.optString("pageTurnStyle", "slide"))
        // 旧版 ripple 偏好映射到水墨消散；其余特效由原生快照层直接呈现。
        val animation = if (requestedAnimation == "ripple") "ink" else requestedAnimation
        if (animated && animation !in setOf("curl", "cover", "slide", "scroll", "ink", "softWipe", "cloud", "none")) {
            next.result?.error("UNSUPPORTED_ANIMATION", animation, null)
            nativeError("UNSUPPORTED_ANIMATION", "不支持的翻页动画: $animation"); dispatchMovement(); return
        }
        fun send() {
            if (disposed) return
            movement = next
            movementTimeout = Runnable { if (movement === next) failPending("NAVIGATION_TIMEOUT", "EPUB 翻页未完成") }.also { handler.postDelayed(it, 12000) }
            web.evaluateJavascript("window.__fqEpub.command(${next.value});", null)
        }
        if (animated && animation != "none") {
            val direction = when (name) {
                "previous" -> -1
                "page" -> if (next.value.optInt("index") < (lastPosition?.optInt("pageIndex") ?: 0)) -1 else 1
                "fraction" -> if (next.value.optDouble("fraction") < (lastPosition?.optInt("pageIndex") ?: 0).toDouble() / ((lastPosition?.optInt("pageCount") ?: 1) - 1).coerceAtLeast(1)) -1 else 1
                else -> 1
            }
            capturing = true
            captureAsync(0) { snapshot ->
                capturing = false
                if (disposed) return@captureAsync
                if (snapshot != null) {
                    val color = parseTurnBackground(options)
                    turn = ReaderEpubTurnView(context, snapshot, direction, if (!options.optBoolean("paged", true)) "scroll" else animation, color).also { frame.addView(it, FrameLayout.LayoutParams(-1, -1)) }
                }
                // 快照偶发空白时不叠动画层，直接让 WebView 翻页，避免闪一下白屏。
                send()
            }
        } else send()
    }

    private fun receive(value: JSONObject) {
        if (!matches(value)) return
        val current = documentFor(value) ?: return
        val incomingRevision = value.optInt("layoutRevision", layoutRevision)
        if (incomingRevision < layoutRevision) return
        layoutRevision = incomingRevision
        when (value.optString("type")) {
            "layout" -> ready = false
            "ready" -> {
                prepared = current; section = current.section
                for (decoration in latestDecorations.values) web.evaluateJavascript("window.__fqEpub.command($decoration);", null)
                val mine = current.epoch
                val revision = layoutRevision
                visualCommit {
                    if (prepared?.epoch != mine || layoutRevision != revision || disposed) return@visualCommit
                    ready = true
                    if (prepareResult != null) {
                        prepareTimeout?.let(handler::removeCallbacks); prepareTimeout = null
                        val result = prepareResult; prepareResult = null
                        if (boundaryTurn && turn != null) animateTarget { success ->
                            if (success) result?.success(null) else result?.error("ANIMATION_CAPTURE_FAILED", "无法捕获 EPUB 目标页画面", null)
                            dispatchMovement()
                        }
                        else { result?.success(null); dispatchMovement() }
                    } else dispatchMovement()
                }
            }
            "position" -> {
                prepared = current; section = current.section
                lastPosition = value
                val pending = movement
                if (pending != null && value.optString("requestId") == pending.value.optString("requestId") && !value.optBoolean("moving")) {
                    val mine = current.epoch
                    visualCommit {
                        if (prepared?.epoch == mine && movement === pending) animateTarget { success ->
                            if (success) finishMovement() else failPending("ANIMATION_CAPTURE_FAILED", "无法捕获 EPUB 目标页画面", notify = false)
                        }
                    }
                }
            }
            "boundary", "windowBoundary" -> {
                emit(value)
                val pending = movement
                if (pending != null && value.optString("requestId") == pending.value.optString("requestId")) {
                    boundaryTurn = turn != null
                    finishMovement(keepTurn = boundaryTurn)
                    if (boundaryTurn) boundaryTimeout = Runnable { removeTurn(); dispatchMovement() }.also { handler.postDelayed(it, 12000) }
                }
                return
            }
            "turnRequest" -> {
                command(JSONObject().put("name", if (value.optInt("direction") < 0) "previous" else "next")
                    .put("docKey", current.key).put("contentRevision", current.revision), null)
                return
            }
            "error" -> { failPending(value.optString("code", "RENDER_FAILED"), value.optString("message", "EPUB 排版失败"), notify = false) }
        }
        emit(value)
    }

    private fun visualCommit(complete: () -> Unit) {
        web.postVisualStateCallback(++sequence, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { if (!disposed) web.postOnAnimation { if (!disposed) complete() } }
        })
    }

    /** 让未显式声明字体的 EPUB 默认落在真实系统字体，而不是 WebView 默认黑体。 */
    private fun applyDefaultFontFamily(opts: JSONObject) {
        val family = opts.optString("fontFamily", "").trim()
        if (family.isEmpty() || family in setOf("serif", "sans-serif", "monospace", "cursive", "fantasy", "system-ui")) return
        web.settings.standardFontFamily = family
        web.settings.sansSerifFontFamily = family
        web.settings.serifFontFamily = family
    }

    private fun parseTurnBackground(opts: JSONObject): Int {
        val raw = opts.optString("background", "#ffffff")
        return runCatching { Color.parseColor(raw) }.getOrElse {
            val m = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([0-9.]+))?\s*\)""").find(raw)
            if (m != null) Color.argb(
                ((m.groupValues[4].toDoubleOrNull() ?: 1.0) * 255).toInt().coerceIn(0, 255),
                m.groupValues[1].toInt().coerceIn(0, 255),
                m.groupValues[2].toInt().coerceIn(0, 255),
                m.groupValues[3].toInt().coerceIn(0, 255),
            ) else Color.WHITE
        }
    }

    /** 按当前底板纹理/自定义背景加载并缓存解码位图，供翻页快照合成。 */
    private fun backgroundImage(): Bitmap? {
        val spec = options.optJSONObject("backgroundImage") ?: return null
        val path = spec.optString("path")
        if (path.isEmpty() || web.width <= 0 || web.height <= 0) return null
        val isAsset = spec.optBoolean("isAsset")
        val key = "$path|$isAsset|${web.width}x${web.height}"
        if (key == backgroundKey) return backgroundBitmap
        val assetPath = "flutter_assets/$path"
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            if (isAsset) context.assets.open(assetPath).use {
                BitmapFactory.decodeStream(it, null, bounds)
            } else BitmapFactory.decodeFile(path, bounds)
        } catch (_: Exception) {
            backgroundKey = key; backgroundBitmap = null; return null
        }
        val bw = bounds.outWidth; val bh = bounds.outHeight
        if (bw <= 0 || bh <= 0) {
            backgroundKey = key; backgroundBitmap = null; return null
        }
        val ratio = minOf(1.5f, (web.width * 1.5f) / bw, (web.height * 1.5f) / bh)
        val sample = maxOf(1, (1f / ratio).toInt())
        val decoded = try {
            val opt = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            if (isAsset) context.assets.open(assetPath).use {
                BitmapFactory.decodeStream(it, null, opt)
            } else BitmapFactory.decodeFile(path, opt)
        } catch (_: Exception) { null }
        backgroundBitmap?.recycle()
        backgroundBitmap = decoded
        backgroundKey = key
        return decoded
    }

    private fun drawCover(canvas: Canvas, bitmap: Bitmap?, alpha: Int) {
        if (bitmap == null || alpha <= 0) return
        val scale = maxOf(web.width.toFloat() / bitmap.width, web.height.toFloat() / bitmap.height)
        val dw = bitmap.width * scale; val dh = bitmap.height * scale
        val dx = (web.width - dw) / 2f; val dy = (web.height - dh) / 2f
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
        canvas.drawBitmap(bitmap, null, RectF(dx, dy, dx + dw, dy + dh), paint)
    }

    private fun capture(slot: Int): Bitmap? {
        if (web.width <= 0 || web.height <= 0) return null
        return try {
            var target = scratch[slot]
            if (target == null || target.isRecycled ||
                target.width != web.width || target.height != web.height) {
                target?.recycle()
                target = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
                scratch[slot] = target
            }
            val canvas = Canvas(target)
            val base = parseTurnBackground(options)
            // WebView 背景透明，先铺实底色与底板纹理再绘制正文，保证快照完全不透明，
            // 动画层不会透出底下已翻页的 WebView，消除文字闪烁。
            target.eraseColor(if (Color.alpha(base) == 0) Color.WHITE else base)
            val spec = options.optJSONObject("backgroundImage")
            if (spec != null) {
                val imageAlpha = (spec.optDouble("alpha", 1.0) * 255).toInt().coerceIn(0, 255)
                drawCover(canvas, backgroundImage(), imageAlpha)
                val overlayAlpha = (spec.optDouble("overlayAlpha", 0.0) * imageAlpha).toInt().coerceIn(0, 255)
                if (overlayAlpha > 0) {
                    val overlay = parseTurnBackground(JSONObject().put("background", spec.optString("overlayColor", "#000000")))
                    canvas.drawColor(Color.argb(overlayAlpha, Color.red(overlay), Color.green(overlay), Color.blue(overlay)))
                }
            }
            web.draw(canvas)
            target
        } catch (_: OutOfMemoryError) { null } catch (_: RuntimeException) { null }
    }

    /** 硬件加速 WebView 偶发 draw() 出空白帧；空白快照会让翻页动画闪一下，必须丢弃并重试。 */
    private fun hasContent(bitmap: Bitmap): Boolean {
        val base = bitmap.getPixel(0, 0)
        val br = Color.red(base); val bg = Color.green(base); val bb = Color.blue(base)
        var differences = 0
        for (y in 16 until bitmap.height step 16) {
            for (x in 16 until bitmap.width step 16) {
                val c = bitmap.getPixel(x, y)
                val delta = kotlin.math.abs(Color.red(c) - br) +
                    kotlin.math.abs(Color.green(c) - bg) +
                    kotlin.math.abs(Color.blue(c) - bb)
                if (delta > 60 && ++differences > 10) return true
            }
        }
        return false
    }

    private fun snapshotBuffer(slot: Int): Bitmap? {
        if (web.width <= 0 || web.height <= 0) return null
        var target = scratch[slot]
        if (target == null || target.isRecycled ||
            target.width != web.width || target.height != web.height) {
            target?.recycle()
            target = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
            scratch[slot] = target
        }
        return target
    }

    private fun findSurfaceView(view: View): android.view.SurfaceView? {
        if (view is android.view.SurfaceView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findSurfaceView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /** 从承载 Flutter/WebView 合成结果的 SurfaceView 复制像素：硬件加速 WebView
     *  的 draw(Canvas) 在软件位图上会返回空白，PixelCopy 能稳定拿到真实页面。 */
    private fun captureAsync(slot: Int, done: (Bitmap?) -> Unit) {
        val window = windowProvider()
        val surface = window?.decorView?.let(::findSurfaceView)
        if (surface == null || android.os.Build.VERSION.SDK_INT < 26) {
            done(captureContent(slot)); return
        }
        val target = snapshotBuffer(slot)
        if (target == null) { done(null); return }
        val overlay = turn
        val hidOverlay = overlay != null && overlay.visibility == View.VISIBLE
        if (hidOverlay) overlay.visibility = View.INVISIBLE
        val surfaceRect = Rect()
        surface.getGlobalVisibleRect(surfaceRect)
        val webRect = Rect()
        web.getGlobalVisibleRect(webRect)
        val rect = Rect(
            (webRect.left - surfaceRect.left).coerceAtLeast(0),
            (webRect.top - surfaceRect.top).coerceAtLeast(0),
            (webRect.right - surfaceRect.left).coerceAtMost(surface.width),
            (webRect.bottom - surfaceRect.top).coerceAtMost(surface.height),
        )
        if (rect.width() != target.width || rect.height() != target.height) {
            done(captureContent(slot)); return
        }
        try {
            PixelCopy.request(surface, rect, target, { result ->
                if (hidOverlay) overlay.visibility = View.VISIBLE
                val ok = result == PixelCopy.SUCCESS && !disposed && hasContent(target)
                done(if (ok) target else null)
            }, handler)
        } catch (_: Exception) {
            if (hidOverlay) overlay.visibility = View.VISIBLE
            done(captureContent(slot))
        }
    }

    private fun captureContent(slot: Int): Bitmap? {
        repeat(2) {
            val candidate = capture(slot) ?: return null
            if (hasContent(candidate)) return candidate
        }
        return null
    }

    private fun animateTarget(complete: (Boolean) -> Unit) {
        val overlay = turn
        if (overlay == null) { complete(true); return }
        captureAsync(1) { target ->
            if (disposed) return@captureAsync
            if (target == null) {
                // 目标页快照无效时撤掉动画层直接显示 WebView 新页，避免空白闪屏。
                removeTurn(); complete(true); return@captureAsync
            }
            boundaryTimeout?.let(handler::removeCallbacks); boundaryTimeout = null
            overlay.showTarget(target, options.optLong("animationDurationMs", 240)) {
                removeTurn(); complete(true)
            }
        }
    }

    private fun finishMovement(keepTurn: Boolean = false) {
        movementTimeout?.let(handler::removeCallbacks); movementTimeout = null
        val pending = movement; movement = null
        if (!keepTurn) removeTurn()
        pending?.result?.success(null)
        if (!keepTurn) dispatchMovement()
    }

    private fun removeTurn() {
        boundaryTimeout?.let(handler::removeCallbacks); boundaryTimeout = null
        turn?.let { frame.removeView(it); it.close() }
        turn = null; boundaryTurn = false
    }

    private fun cancelPending(code: String, message: String, keepBoundary: Boolean = false) {
        movementTimeout?.let(handler::removeCallbacks); movementTimeout = null
        prepareTimeout?.let(handler::removeCallbacks); prepareTimeout = null
        prepareResult?.error(code, message, null); prepareResult = null
        movement?.result?.error(code, message, null); movement = null
        while (movements.isNotEmpty()) movements.removeFirst().result?.error(code, message, null)
        if (!keepBoundary) removeTurn()
    }

    private fun failPending(code: String, message: String, notify: Boolean = true) {
        ready = false; cancelPending(code, message)
        if (notify) nativeError(code, message)
    }
    private fun nativeError(code: String, message: String) = emit(JSONObject().put("type", "error").put("code", code).put("message", message))
    private fun emit(value: JSONObject) {
        if (disposed) return
        val current = prepared
        if (!value.has("docKey")) value.put("docKey", current?.key ?: "")
        if (!value.has("contentRevision")) value.put("contentRevision", current?.revision ?: 0)
        if (!value.has("layoutRevision")) value.put("layoutRevision", layoutRevision)
        if (!value.has("section")) value.put("section", current?.section ?: section)
        channel.invokeMethod("event", value.toString())
    }

    private fun resource(uri: Uri, mainFrame: Boolean): WebResourceResponse {
        fun denied() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val local = uri.scheme == "https" && uri.host == host
        if (!local && uri.scheme != "epub-resource") return denied()
        val path = uri.path?.removePrefix("/") ?: return denied()
        if (local && path.startsWith("__reader_flutter_asset/")) {
            val asset = path.removePrefix("__reader_flutter_asset/")
            if (!Regex("^assets/images/bubble/para_bubble_(plain|users|author)_(small|normal|large)\\.webp$").matches(asset)) return denied()
            return try {
                WebResourceResponse("image/webp", null, 200, "OK", mapOf("Cache-Control" to "no-store"), context.assets.open("flutter_assets/$asset"))
            } catch (_: Exception) { denied() }
        }
        val current = prepared
        val window = preparedWindow
        val child = if (local && window != null) window.documents.find {
            path == sections[it.section] && uri.getQueryParameter("__fq_doc") == it.key && uri.getQueryParameter("__fq_revision") == it.revision.toString()
        } else null
        val body = when {
            mainFrame && local && window != null && path == "__reader_window" && uri.getQueryParameter("__fq_load") == window.epoch.toString() -> withViewport("<!DOCTYPE html><html><head></head><body></body></html>").toByteArray(Charsets.UTF_8)
            child != null && window != null -> withBootstrap(child, window.nonce).toByteArray(Charsets.UTF_8)
            mainFrame && local && window == null && current != null && path == sections.getOrNull(current.section) && uri.getQueryParameter("__fq_load") == current.epoch.toString() -> current.html.toByteArray(Charsets.UTF_8)
            else -> null
        }
        val file = if (body != null) null else try {
            if (local && uri.encodedPath?.startsWith("/__reader_asset/") == true) {
                val configured = File(Uri.decode(uri.encodedPath!!.removePrefix("/__reader_asset/"))).canonicalFile
                if (!configured.path.startsWith(appRoot.path + File.separator) || configured.path !in allowedPrivateAssets) return denied()
                configured
            } else if (local && (path == "__reader_font/body" || path == "__reader_font/title")) {
                val configured = File(options.optString(if (path.endsWith("title")) "titleFontPath" else "fontPath")).canonicalFile
                if (!configured.path.startsWith(appRoot.path + File.separator)) return denied()
                configured
            } else {
                val resolved = File(root, path).canonicalFile
                if (!resolved.path.startsWith(root.path + File.separator)) return denied()
                resolved
            }
        } catch (_: Exception) { return denied() }
        if (body == null && file?.isFile != true) return denied()
        val type = if (body != null) "text/html" else when (file!!.extension.lowercase()) {
            "xhtml", "html", "htm" -> "text/html"
            "css" -> "text/css"
            "svg" -> "image/svg+xml"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            else -> URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"
        }
        val scriptPolicy = if (child != null && window != null) "'nonce-${window.nonce}'" else "'none'"
        val framePolicy = if (mainFrame && window != null && path == "__reader_window") "'self'" else "'none'"
        val headers = mapOf(
            "Content-Security-Policy" to "default-src 'none'; img-src 'self' data: epub-resource:; style-src 'self' 'unsafe-inline'; font-src 'self' data:; script-src $scriptPolicy; connect-src 'none'; frame-src $framePolicy; media-src 'none'; base-uri 'none'; form-action 'none'",
            "Access-Control-Allow-Origin" to "https://$host", "Cache-Control" to "no-store",
        )
        return try { WebResourceResponse(type, if (type.startsWith("text/") || type.endsWith("xml")) "UTF-8" else null, 200, "OK", headers,
            if (body != null) ByteArrayInputStream(body) else FileInputStream(file!!)) }
        catch (_: Exception) { denied() }
    }

    override fun getView(): View = frame
    override fun dispose() {
        cancelPending("CLOSED", "EPUB 已关闭")
        allowedPrivateAssets = emptySet()
        disposed = true
        handler.removeCallbacksAndMessages(null)
        channel.setMethodCallHandler(null)
        web.stopLoading(); web.removeJavascriptInterface("FqReader")
        frame.removeAllViews(); web.destroy()
        for (i in scratch.indices) { scratch[i]?.recycle(); scratch[i] = null }
        backgroundBitmap?.recycle(); backgroundBitmap = null
    }
}
