package com.pearead.pearead

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 字体文件导入器。
 *
 * 国文小方糕这类 ROM 切换字体时不改标准 Android 字体接口，第三方 App
 * 无法自动读到当前字体。这里用 SAF 让用户选一次字体文件，复制进 App
 * 私有目录后长期可用；Dart 侧再用 FontLoader 应用到全局。
 */
class SystemFontPickerPlugin : FlutterPlugin, ActivityAware,
    MethodChannel.MethodCallHandler, PluginRegistry.ActivityResultListener {
    private lateinit var appContext: Context
    private lateinit var channel: MethodChannel
    private var activityBinding: ActivityPluginBinding? = null
    private var pending: MethodChannel.Result? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "pearead/system_font_picker")
        channel.setMethodCallHandler(this)
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        cancelPending("应用已关闭")
        channel.setMethodCallHandler(null)
        ioExecutor.shutdownNow()
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activityBinding = binding
        binding.addActivityResultListener(this)
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) =
        onAttachedToActivity(binding)

    override fun onDetachedFromActivityForConfigChanges() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
    }

    override fun onDetachedFromActivity() {
        cancelPending("应用窗口已关闭")
        activityBinding?.removeActivityResultListener(this)
        activityBinding = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "pickFont" -> launchPicker(result)
            "listFonts" -> result.success(listImported())
            "deleteFont" -> result.success(deleteImported(call.argument<String>("path").orEmpty()))
            else -> result.notImplemented()
        }
    }

    private fun cancelPending(message: String) {
        pending?.error("PICKER_CLOSED", message, null)
        pending = null
    }

    private fun launchPicker(result: MethodChannel.Result) {
        if (pending != null) {
            result.error("PICKER_BUSY", "字体选择器正在使用", null)
            return
        }
        val activity = activityBinding?.activity
        if (activity == null) {
            result.error("NO_ACTIVITY", "字体选择器尚未就绪", null)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "font/ttf", "font/otf",
                    "application/x-font-ttf", "application/x-font-otf",
                    "application/octet-stream",
                ),
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        pending = result
        try {
            activity.startActivityForResult(intent, REQUEST_CODE)
        } catch (error: Exception) {
            pending = null
            result.error("PICKER_UNAVAILABLE", error.message ?: "无法打开字体选择器", null)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val current = pending ?: return false
        if (requestCode != REQUEST_CODE) return false
        pending = null
        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            current.success(null)
            return true
        }
        val uri = data.data ?: return true
        ioExecutor.execute {
            val copied = runCatching { copyFont(uri) }
            mainHandler.post {
                copied.fold(
                    onSuccess = { current.success(it) },
                    onFailure = {
                        current.error(
                            "FONT_IMPORT_FAILED",
                            it.message ?: "导入字体失败",
                            null,
                        )
                    },
                )
            }
        }
        return true
    }

    private fun queryName(uri: Uri): String? {
        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val value = cursor.getString(0)
                if (!value.isNullOrBlank()) return value.take(200)
            }
        }
        return null
    }

    private fun copyFont(uri: Uri): Map<String, Any?> {
        val name = queryName(uri) ?: "font.ttf"
        val lower = name.lowercase(Locale.ROOT)
        val ext = when {
            lower.endsWith(".ttf") -> ".ttf"
            lower.endsWith(".otf") -> ".otf"
            lower.endsWith(".ttc") -> ".ttc"
            else -> ".ttf"
        }
        val dir = fontsDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalStateException("无法创建字体目录")
        }
        val target = File(dir, "${UUID.randomUUID()}$ext")
        var total = 0L
        try {
            appContext.contentResolver.openInputStream(uri).use { input ->
                if (input == null) throw IllegalStateException("无法读取字体文件")
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var checkedHeader = false
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (!checkedHeader) {
                            validateFontHeader(buf)
                            checkedHeader = true
                        }
                        out.write(buf, 0, n)
                        total += n
                        if (total > MAX_FONT_BYTES) {
                            throw IllegalStateException("字体文件过大，请使用小于 80MB 的文件")
                        }
                    }
                    if (!checkedHeader) throw IllegalStateException("字体文件为空")
                }
            }
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
        return mapOf(
            "path" to target.absolutePath,
            "name" to name,
            "size" to target.length(),
            "mtime" to target.lastModified(),
        )
    }

    private fun validateFontHeader(head: ByteArray) {
        val hex = head.take(4).joinToString("") { "%02x".format(it) }
        val ok = hex == "00010000" || hex == "4f54544f" || hex == "74746366" || hex == "74727565"
        if (!ok) throw IllegalArgumentException("不是有效的 TTF / OTF / TTC 字体文件")
    }

    private fun listImported(): List<Map<String, Any?>> {
        val dir = fontsDir()
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.lowercase(Locale.ROOT).let { n -> n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc") } }
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }
            ?.map {
                mapOf(
                    "path" to it.absolutePath,
                    "name" to it.name,
                    "size" to it.length(),
                    "mtime" to it.lastModified(),
                )
            }
            ?: emptyList()
    }

    private fun deleteImported(path: String): Boolean {
        val root = fontsDir().canonicalFile
        val target = File(path).canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return false
        return target.delete()
    }

    private fun fontsDir(): File = File(appContext.filesDir, "fonts").apply { mkdirs() }

    companion object {
        private const val REQUEST_CODE = 9307
        private const val MAX_FONT_BYTES = 80L * 1024 * 1024
    }
}
