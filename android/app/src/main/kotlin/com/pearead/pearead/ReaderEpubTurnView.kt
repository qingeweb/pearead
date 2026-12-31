package com.pearead.pearead

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/** Snapshot equivalent of reader_page_curl.dart; the live WebView owns source positions. */
internal class ReaderEpubTurnView(
    context: Context,
    private var before: Bitmap?,
    private val direction: Int,
    private val style: String,
    private val background: Int,
) : View(context) {
    private var after: Bitmap? = null
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var completion: (() -> Unit)? = null
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    init { isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun showTarget(bitmap: Bitmap, duration: Long, complete: () -> Unit) {
        after = bitmap
        completion = complete
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration.coerceIn(0L, 2000L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    val callback = completion
                    completion = null
                    callback?.invoke()
                }
            })
            start()
        }
    }

    fun close() {
        completion = null
        animator?.cancel()
        animator = null
        // before/after 由 ReaderEpubView 复用缓冲并统一回收。
        before = null
        after = null
    }

    private fun drawPage(canvas: Canvas, bitmap: Bitmap?, x: Float = 0f, y: Float = 0f) {
        if (bitmap == null || bitmap.isRecycled) return
        canvas.drawBitmap(bitmap, null, RectF(x, y, x + width, y + height), brush)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        canvas.drawColor(background)
        val target = after
        if (target == null || progress <= .001f) { drawPage(canvas, before); return }
        if (progress >= .999f) { drawPage(canvas, target); return }
        val w = width.toFloat(); val h = height.toFloat(); val sign = if (direction >= 0) 1 else -1
        when (style) {
            "curl" -> drawCurl(canvas, w, h)
            "cover" -> {
                if (sign > 0) { drawPage(canvas, target); drawPage(canvas, before, -w * progress) }
                else { drawPage(canvas, before); drawPage(canvas, target, -w * (1 - progress)) }
            }
            "scroll" -> {
                drawPage(canvas, before, 0f, -sign * h * progress)
                drawPage(canvas, target, 0f, sign * h * (1 - progress))
            }
            "ink", "softWipe", "cloud" -> drawDissolve(canvas, w, h)
            else -> {
                drawPage(canvas, before, -sign * w * progress)
                drawPage(canvas, target, sign * w * (1 - progress))
            }
        }
    }

    /** 与 Flutter 页着色器对应的快照特效：水墨消散 / 柔边扫过 / 云雾消散。 */
    private fun drawDissolve(canvas: Canvas, w: Float, h: Float) {
        val oldPage = before ?: return
        val newPage = after ?: return
        if (oldPage.isRecycled || newPage.isRecycled) return
        val sign = if (direction >= 0) 1 else -1
        val strips = 40
        val stripH = h / strips
        val band = (w * 0.045f).coerceAtLeast(12f)
        drawPage(canvas, newPage)
        // 硬件加速 Canvas 对 ComposeShader 的 DST_IN 支持不稳定，改为按条带 + 分段
        // 直接绘制旧页并设置透明度，兼容所有 Android 版本且无额外整屏缓冲。
        val segments = 14
        val segW = w / segments
        for (i in 0 until strips) {
            val y0 = (i * stripH).toInt()
            val y1 = ((i + 1) * stripH).toInt().coerceAtMost(height)
            val threshold = dissolveThreshold((i + 0.5f) / strips)
            val boundary = (if (sign > 0) threshold else 1f - threshold) * w
            for (j in 0 until segments) {
                val x0 = (j * segW).toInt()
                val x1 = ((j + 1) * segW).toInt().coerceAtMost(width)
                val center = (x0 + x1) * 0.5f
                val alpha = if (sign > 0) {
                    ((boundary + band - center) / (2f * band)).coerceIn(0f, 1f)
                } else {
                    ((center - boundary + band) / (2f * band)).coerceIn(0f, 1f)
                }
                if (alpha <= 0.01f) continue
                brush.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                val rect = Rect(x0, y0, x1, y1)
                canvas.drawBitmap(oldPage, rect, rect, brush)
            }
        }
        brush.alpha = 255
        val envelope = sin(PI * progress.toDouble()).toFloat()
        val mid = dissolveThreshold(0.5f)
        val midX = (if (sign > 0) mid else 1f - mid) * w
        val fogAlpha = (when (style) {
            "cloud" -> 46
            "ink" -> 22
            else -> 12
        } * envelope).toInt()
        if (fogAlpha > 0) {
            val fog = LinearGradient(
                midX - band, 0f, midX + band, 0f,
                intArrayOf(Color.TRANSPARENT, Color.argb(fogAlpha, 0, 0, 0), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            brush.shader = fog
            canvas.drawRect(0f, 0f, w, h, brush)
            brush.shader = null
        }
    }

    private fun dissolveThreshold(uvY: Float): Float {
        val base = 1.12f - 1.24f * progress
        val envelope = sin(PI * progress.toDouble()).toFloat()
        val perturbation = when (style) {
            "ink" -> (valueNoise(uvY * 13f, progress * 1.6f) -
                valueNoise(0.82f * 13f, progress * 1.6f)) * 0.052f * envelope
            "cloud" -> {
                val origin = 0.82f
                val curvature = height.toFloat() / width.coerceAtLeast(1) * 0.55f
                val lobes = (valueNoise(uvY * 9f, progress * 1.2f) -
                    valueNoise(origin * 9f, progress * 1.2f)) * 0.095f * envelope
                lobes + 0.06f * (uvY - origin) * (uvY - origin) * curvature * envelope
            }
            else -> 0f
        }
        return base - perturbation
    }

    private fun valueNoise(x: Float, y: Float): Float {
        val ix = kotlin.math.floor(x).toInt(); val iy = kotlin.math.floor(y).toInt()
        val fx = x - ix; val fy = y - iy
        val sx = fx * fx * (3f - 2f * fx); val sy = fy * fy * (3f - 2f * fy)
        val a = hash2(ix, iy); val b = hash2(ix + 1, iy)
        val c = hash2(ix, iy + 1); val d = hash2(ix + 1, iy + 1)
        val top = a + (b - a) * sx
        val bottom = c + (d - c) * sx
        return top + (bottom - top) * sy
    }

    private fun hash2(x: Int, y: Int): Float {
        var n = x * 374761393 + y * 668265263
        n = (n xor (n shr 13)) * 1274126177
        return ((n xor (n shr 16)) and 0x7fffffff).toFloat() / 0x7fffffff
    }

    private fun polygon(vararg coordinates: Float): Path = Path().apply {
        moveTo(coordinates[0], coordinates[1])
        var i = 2
        while (i < coordinates.size) { lineTo(coordinates[i], coordinates[i + 1]); i += 2 }
        close()
    }

    private fun drawCurl(canvas: Canvas, w: Float, h: Float) {
        val tilt = h * .18f * sin(PI * progress).toFloat()
        val topX = if (direction >= 0) w * (1 - progress) + tilt else w * progress
        val bottomX = if (direction >= 0) w * (1 - progress) else w * progress - tilt
        val visible = if (direction >= 0) polygon(0f, 0f, topX, 0f, bottomX, h, 0f, h)
            else polygon(topX, 0f, w, 0f, w, h, bottomX, h)
        val flap = if (direction >= 0) polygon(topX, 0f, w, 0f, w, h, bottomX, h)
            else polygon(0f, 0f, topX, 0f, bottomX, h, 0f, h)
        drawPage(canvas, after)
        canvas.save(); canvas.clipPath(visible); drawPage(canvas, before); canvas.restore()
        val dx = topX - bottomX; val dy = -h
        val length = hypot(dx, dy).coerceAtLeast(.001f)
        val nx = -dy / length; val ny = dx / length; val dot = nx * bottomX + ny * h
        val reflection = Matrix().apply { setValues(floatArrayOf(
            1 - 2 * nx * nx, -2 * nx * ny, 2 * dot * nx,
            -2 * nx * ny, 1 - 2 * ny * ny, 2 * dot * ny,
            0f, 0f, 1f,
        )) }
        canvas.save(); canvas.concat(reflection); canvas.clipPath(flap)
        drawPage(canvas, before); canvas.drawColor(0x1f000000); canvas.restore()
        var normalX = -h / length; var normalY = (bottomX - topX) / length
        val sideX = if (direction >= 0) w else 0f
        if ((sideX - (topX + bottomX) / 2) * normalX < 0) { normalX = -normalX; normalY = -normalY }
        shadow(canvas, topX, bottomX, h, normalX * 30 * resources.displayMetrics.density, normalY * 30 * resources.displayMetrics.density, .32f)
        shadow(canvas, topX, bottomX, h, -normalX * 30 * resources.displayMetrics.density, -normalY * 30 * resources.displayMetrics.density, .28f)
    }

    private fun shadow(canvas: Canvas, top: Float, bottom: Float, h: Float, dx: Float, dy: Float, alpha: Float) {
        val middleX = (top + bottom) / 2
        brush.shader = LinearGradient(middleX, h / 2, middleX + dx, h / 2 + dy,
            Color.argb((255 * alpha).toInt(), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawPath(polygon(top, 0f, bottom, h, bottom + dx, h + dy, top + dx, dy), brush)
        brush.shader = null
    }
}
