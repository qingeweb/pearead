package com.pearead.pearead

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 平台导出通道（`pearead/downloads`）：把文本文件（.txt/.md/.json）写入系统「下载」目录。
 *
 * Android 10（API 29）起走 `MediaStore.Downloads`：不需要任何存储权限，
 * 文件在文件管理器的「下载」里直接可见；API 29 之前没有免权限的公共目录写法，
 * 落到应用自己的外部目录并回报 `public = false`，让 Dart 侧说清文件到底在哪，
 * 而不是谎报已经写进「下载」。
 *
 * 大书正文（整本可能十几 MB）不落在主线程上：写入在单线程池里做，结果回主线程。
 */
class DownloadsPlugin : FlutterPlugin, MethodChannel.MethodCallHandler, ActivityAware {
    private lateinit var channel: MethodChannel
    private var context: Context? = null
    private var activity: Activity? = null
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "pearead/downloads")
        channel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        context = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        val ctx = context
        if (ctx == null) {
            result.error("no_context", "导出通道未附着到引擎", null)
            return
        }
        when (call.method) {
            "saveText" -> {
                val fileName = sanitize(call.argument<String>("fileName").orEmpty(), "book.txt")
                val bytes = call.argument<ByteArray>("bytes")
                    ?: call.argument<String>("text").orEmpty().toByteArray(Charsets.UTF_8)
                io.execute {
                    val answer = try {
                        save(ctx, fileName, bytes)
                    } catch (_: Exception) {
                        null
                    }
                    main.post {
                        if (answer == null) {
                            result.error("write_failed", "无法写入系统下载目录", null)
                        } else {
                            result.success(answer)
                        }
                    }
                }
            }
            "saveBytes" -> {
                val fileName = sanitize(call.argument<String>("fileName").orEmpty(), "book.epub")
                val bytes = call.argument<ByteArray>("bytes")
                if (!fileName.endsWith(".epub", ignoreCase = true) || bytes == null || bytes.isEmpty()) {
                    result.error("invalid_argument", "EPUB 文件名或内容无效", null)
                    return
                }
                io.execute {
                    val answer = try {
                        saveBytes(ctx, fileName, bytes)
                    } catch (_: Exception) {
                        null
                    }
                    main.post {
                        if (answer == null) {
                            result.error("write_failed", "无法写入系统下载目录", null)
                        } else {
                            result.success(answer)
                        }
                    }
                }
            }
            "saveImage" -> {
                val fileName = sanitize(call.argument<String>("fileName").orEmpty(), "comment_image.jpg")
                val bytes = call.argument<ByteArray>("bytes")
                if (bytes == null || bytes.isEmpty()) {
                    result.error("invalid_argument", "图片内容为空", null)
                    return
                }
                val rawMime = call.argument<String>("mimeType")?.trim().orEmpty()
                val mimeType = if (rawMime.startsWith("image/")) rawMime else imageMimeTypeFor(fileName)
                io.execute {
                    var failureReason: String? = null
                    val answer = try {
                        saveImage(ctx, fileName, bytes, mimeType)
                    } catch (error: Exception) {
                        Log.w("DownloadsPlugin", "saveImage failed: ${error.javaClass.simpleName}: ${error.message}", error)
                        failureReason = "${error.javaClass.simpleName}: ${error.message}"
                        null
                    }
                    main.post {
                        if (answer == null) {
                            result.error("write_failed", "无法保存到系统相册", failureReason)
                        } else {
                            result.success(answer)
                        }
                    }
                }
            }
            "openDownloads" -> {
                // 优先用系统文件选择器并直接定位到 Downloads 根目录：MIUI 上
                // ACTION_VIEW_DOWNLOADS 常被路由到第三方「下载管理」（如迅雷），
                // 那里看不到 MediaStore.Downloads 里由本应用写入的 TXT。
                try {
                    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        // 部分 MIUI/第三方 ROM 把 Downloads 根的 EXTRA_INITIAL_URI
                        // 委派给迅雷「下载管理」，那里看不到 MediaStore 写入的 TXT；
                        // 显式指定系统 DocumentsUI，不加 initialUri，直接展示最近文件
                        //（刚导出的 TXT 就在最上面）。
                        setPackage("com.google.android.documentsui")
                    }
                    // 不能用 resolveActivity() 判断：DocumentsUI 的 PickActivity
                    // 不声明 CATEGORY_DEFAULT，resolveActivity 会误判为不可用。
                    try {
                        ctx.startActivity(picker)
                    } catch (_: android.content.ActivityNotFoundException) {
                        val downloadsIntent =
                            Intent("android.intent.action.VIEW_DOWNLOADS").apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        ctx.startActivity(downloadsIntent)
                    }
                    result.success(true)
                } catch (error: Exception) {
                    result.error("open_failed", "无法打开系统下载目录", null)
                }
            }
            "primaryAbi" -> {
                result.success(Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            }
            "installApk" -> {
                val rawPath = call.argument<String>("path").orEmpty()
                val file = File(rawPath)
                if (!file.isFile || !file.name.endsWith(".apk", ignoreCase = true)) {
                    result.error("invalid_apk", "安装包文件不存在", null)
                    return
                }
                try {
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        FileProvider.getUriForFile(
                            ctx,
                            "${ctx.packageName}.fileprovider",
                            file,
                        )
                    } else {
                        Uri.fromFile(file)
                    }
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(install)
                    result.success(true)
                } catch (error: Exception) {
                    result.error("install_failed", "无法调起系统安装器", error.message)
                }
            }
            "openInstallSettings" -> {
                try {
                    val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:${ctx.packageName}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(settings)
                    result.success(true)
                } catch (error: Exception) {
                    result.error("settings_failed", "无法打开安装权限设置", error.message)
                }
            }
            "webViewDownload" -> {
                val url = call.argument<String>("url").orEmpty()
                val fileName = sanitize(call.argument<String>("fileName").orEmpty(), "update.apk")
                val act = activity
                if (act == null || url.isEmpty()) {
                    result.error("webview_unavailable", "无法启动内置浏览器下载", null)
                    return
                }
                startWebViewDownload(ctx, act, url, fileName, result)
            }
            else -> result.notImplemented()
        }
    }

    /**
     * 蓝奏云在风控/会员限制下会拒绝纯 HTTP 下载，但内置 WebView 能执行阿里云盾 JS
     * 挑战并自动点击「验证并下载」。以桌面 UA 加载单文件页，拿到下载链接后流式保存 APK。
     */
    private fun startWebViewDownload(
        ctx: Context,
        act: Activity,
        pageUrl: String,
        fileName: String,
        result: MethodChannel.Result,
    ) {
        val desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        val host = FrameLayout(act).apply {
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(1, 1)
        }
        val web = WebView(act).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = desktopUa
            settings.allowFileAccess = false
            settings.allowContentAccess = false
        }
        host.addView(web, FrameLayout.LayoutParams(1, 1))
        val decor = act.window.decorView as? FrameLayout
        decor?.addView(host)

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }

        var finished = false
        val start = SystemClock.elapsedRealtime()
        val cleanup = {
            main.post {
                try {
                    host.removeView(web)
                    decor?.removeView(host)
                    web.destroy()
                } catch (_: Exception) {
                }
            }
        }
        val fail = { message: String ->
            if (!finished) {
                finished = true
                cleanup()
                result.error("webview_failed", message, null)
            }
        }
        val handleDownload = { downloadUrl: String ->
            if (!finished) {
                finished = true
                io.execute {
                    val saved = try {
                        downloadApk(ctx, downloadUrl, desktopUa, pageUrl, fileName)
                    } catch (error: Exception) {
                        null
                    }
                    main.post {
                        cleanup()
                        if (saved == null) {
                            result.error("webview_download_failed", "无法保存安装包", null)
                        } else {
                            result.success(saved)
                        }
                    }
                }
            }
        }

        web.setDownloadListener { url, _, _, _, _ -> handleDownload(url) }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return false
                if (url.contains("/file/") && !url.contains(".php")) {
                    handleDownload(url)
                    return true
                }
                return false
            }
        }

        val poll = object : Runnable {
            override fun run() {
                if (finished || SystemClock.elapsedRealtime() - start > 50_000) {
                    if (!finished) fail("蓝奏云安全验证超时，请重试")
                    return
                }
                // 自动执行风控页 down_r(2) 或点击真正的下载链接。
                val js = "(function(){" +
                    "var a=document.querySelector('#go a, #tourl a.txt, a.txt');" +
                    "if(a){a.click();return 'clicked';}" +
                    "if(typeof down_r==='function'){down_r(2);return 'verify';}" +
                    "return 'wait';})()"
                web.evaluateJavascript(js) { _ -> }
                main.postDelayed(this, 1500)
            }
        }
        web.loadUrl(pageUrl)
        main.postDelayed(poll, 1500)
    }

    private fun downloadApk(
        ctx: Context,
        url: String,
        ua: String,
        pageUrl: String,
        fileName: String,
    ): String? {
        val dir = ctx.getExternalFilesDir("updates") ?: ctx.filesDir
        dir.mkdirs()
        val out = File(dir, fileName)
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 20_000
        conn.readTimeout = 45_000
        conn.setRequestProperty("User-Agent", ua)
        conn.setRequestProperty("Referer", "https://xiuku.lanzoue.com/")
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotEmpty() }?.let {
            conn.setRequestProperty("Cookie", it)
        }
        try {
            if (conn.responseCode != 200) return null
            val input = conn.inputStream
            val magic = ByteArray(2)
            val read = input.read(magic)
            if (read < 2 || magic[0] != 0x50.toByte() || magic[1] != 0x4b.toByte()) {
                input.close()
                return null
            }
            out.outputStream().use { sink ->
                sink.write(magic)
                input.use { it.copyTo(sink) }
            }
            if (out.length() < 100 * 1024) {
                out.delete()
                return null
            }
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out)
            } else {
                Uri.fromFile(out)
            }
            val install = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(install)
            return out.absolutePath
        } finally {
            conn.disconnect()
        }
    }

    private fun saveImage(
        ctx: Context,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
    ): Map<String, Any> {
        val albumName = "什锦铺"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                insertIntoMediaStoreImages(
                    ctx = ctx,
                    fileName = fileName,
                    bytes = bytes,
                    mimeType = mimeType,
                    relativePath = "${Environment.DIRECTORY_PICTURES}/$albumName",
                )
            } catch (primaryError: Exception) {
                Log.w(
                    "DownloadsPlugin",
                    "saveImage album subdir failed (${primaryError.javaClass.simpleName}: ${primaryError.message}); retrying root Pictures",
                    primaryError,
                )
                insertIntoMediaStoreImages(
                    ctx = ctx,
                    fileName = fileName,
                    bytes = bytes,
                    mimeType = mimeType,
                    relativePath = Environment.DIRECTORY_PICTURES,
                )
            }
        }

        val hasLegacyWrite = ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (hasLegacyWrite) {
            val pictures = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES,
            )
            val albumDir = File(pictures, albumName).apply { mkdirs() }
            val file = uniqueFile(albumDir, fileName)
            file.writeBytes(bytes)
            MediaScannerConnection.scanFile(ctx, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            return mapOf("path" to file.absolutePath, "public" to true)
        }

        val fallbackDir = ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: ctx.filesDir
        fallbackDir.mkdirs()
        val file = uniqueFile(fallbackDir, fileName)
        file.writeBytes(bytes)
        return mapOf("path" to file.absolutePath, "public" to false)
    }

    private fun insertIntoMediaStoreImages(
        ctx: Context,
        fileName: String,
        bytes: ByteArray,
        mimeType: String,
        relativePath: String,
    ): Map<String, Any> {
        val resolver = ctx.contentResolver
        val pending = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri: Uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, pending)
            ?: throw IOException("MediaStore 拒绝了图片条目")
        try {
            val out = resolver.openOutputStream(uri, "w")
                ?: throw IOException("无法打开相册输出流")
            out.use {
                it.write(bytes)
                it.flush()
            }
        } catch (error: Exception) {
            try {
                resolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
            throw error
        }
        resolver.update(
            uri,
            ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
            null,
            null,
        )
        val stored = displayName(resolver, uri) ?: fileName
        val externalRoot = Environment.getExternalStorageDirectory().absolutePath
        return mapOf(
            "path" to "$externalRoot/$relativePath/$stored",
            "uri" to uri.toString(),
            "public" to true,
        )
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$index$ext")
            index++
        }
        return candidate
    }

    private fun save(ctx: Context, fileName: String, bytes: ByteArray): Map<String, Any> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val pending = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeFor(fileName))
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pending)
                ?: throw IOException("MediaStore 拒绝了导出条目")
            try {
                val out = resolver.openOutputStream(uri, "w")
                    ?: throw IOException("无法打开导出目标")
                out.use {
                    it.write(bytes)
                    it.flush()
                }
            } catch (error: Exception) {
                // A half-written pending row would show up as a broken file.
                resolver.delete(uri, null, null)
                throw error
            }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            // MediaStore 会为同名条目改名，所以回报的是登记后的真名。
            val stored = displayName(resolver, uri) ?: fileName
            val downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS,
            )
            return mapOf(
                "path" to "${downloads.absolutePath}/$stored",
                "public" to true,
            )
        }

        val directory = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: ctx.filesDir
        val file = File(directory, fileName)
        file.writeBytes(bytes)
        return mapOf("path" to file.absolutePath, "public" to false)
    }

    /** Store a ZIP without text decoding; a failed MediaStore write is removed. */
    private fun saveBytes(ctx: Context, fileName: String, bytes: ByteArray): Map<String, Any> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val pending = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/epub+zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pending)
                ?: throw IOException("MediaStore 拒绝了导出条目")
            try {
                val out = resolver.openOutputStream(uri, "w")
                    ?: throw IOException("无法打开导出目标")
                out.use {
                    it.write(bytes)
                    it.flush()
                }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
            } catch (error: Exception) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
                throw error
            }
            val stored = displayName(resolver, uri) ?: fileName
            val downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS,
            )
            return mapOf(
                "path" to "${downloads.absolutePath}/$stored",
                "public" to true,
            )
        }

        val directory = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: ctx.filesDir
        val file = uniqueFile(directory, fileName)
        file.writeBytes(bytes)
        return mapOf("path" to file.absolutePath, "public" to false)
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = resolver.query(
        uri,
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    /** 根据扩展名给出匹配 MIME，避免 Android 10+ MediaStore 对 .json/.md 追加 .txt。 */
    private fun mimeTypeFor(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "json" -> "application/json"
            "md", "markdown" -> "text/markdown"
            else -> "text/plain"
        }

    private fun imageMimeTypeFor(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            else -> "image/jpeg"
        }

    /** 兜底清洗：路径分隔符绝不能进 DISPLAY_NAME；Dart 侧已做过一次同名折叠。 */
    private fun sanitize(raw: String, fallback: String = "book.txt"): String {
        val name = raw.replace('/', '_').replace('\\', '_').trim()
        return name.ifEmpty { fallback }
    }
}
