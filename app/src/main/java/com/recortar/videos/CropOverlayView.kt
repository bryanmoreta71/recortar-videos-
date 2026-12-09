package com.recortar.videos

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Recuadro de recorte dibujado encima del video.
 * Las coordenadas de [crop] están en píxeles reales del video (ya rotado).
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** null = sin recorte, 0f = libre, >0 = proporción fija (ancho/alto). */
    var ratio: Float? = null
        private set

    var videoW = 0
        private set
    var videoH = 0
        private set

    /** Recuadro en píxeles del video. */
    val crop = RectF()

    var onChange: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val content = RectF()   // zona del video dentro de la vista
    private val shade = Paint().apply { color = Color.argb(160, 0, 0, 0) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2 * dp
    }
    private val grid = Paint().apply { color = Color.argb(90, 255, 255, 255); strokeWidth = 1 * dp }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()

    fun setVideoSize(w: Int, h: Int) {
        videoW = w; videoH = h
        computeContent()
        applyRatio(ratio)
    }

    fun applyRatio(r: Float?) {
        ratio = r
        val w = videoW.toFloat(); val h = videoH.toFloat()
        when {
            r == null -> crop.set(0f, 0f, w, h)
            r == 0f -> crop.set(w * 0.1f, h * 0.1f, w * 0.9f, h * 0.9f)
            else -> {
                var cw = w; var ch = w / r
                if (ch > h) { ch = h; cw = h * r }
                crop.set((w - cw) / 2, (h - ch) / 2, (w + cw) / 2, (h + ch) / 2)
            }
        }
        invalidate(); onChange?.invoke()
    }

    /** Recorte final en píxeles enteros y pares (requisito de los codificadores). */
    fun finalCrop(): IntArray {
        fun even(v: Float) = max(2, (v.toInt() / 2) * 2)
        val left = (Math.round(crop.left / 2) * 2).coerceIn(0, videoW - 2)
        val top = (Math.round(crop.top / 2) * 2).coerceIn(0, videoH - 2)
        val width = min(even(crop.width()), even((videoW - left).toFloat()))
        val height = min(even(crop.height()), even((videoH - top).toFloat()))
        return intArrayOf(left, top, width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        computeContent(); invalidate()
    }

    private fun computeContent() {
        if (videoW == 0 || width == 0) { content.setEmpty(); return }
        val s = min(width.toFloat() / videoW, height.toFloat() / videoH)
        val cw = videoW * s; val ch = videoH * s
        content.set((width - cw) / 2, (height - ch) / 2, (width + cw) / 2, (height + ch) / 2)
    }

    private val scale get() = if (videoW == 0) 1f else content.width() / videoW
    private fun sx(x: Float) = content.left + x * scale
    private fun sy(y: Float) = content.top + y * scale

    override fun onDraw(canvas: Canvas) {
        if (ratio == null || content.isEmpty) return
        val l = sx(crop.left); val t = sy(crop.top); val r = sx(crop.right); val b = sy(crop.bottom)

        // Oscurecer fuera del recuadro
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(content, Path.Direction.CW)
        path.addRect(l, t, r, b, Path.Direction.CW)
        canvas.drawPath(path, shade)

        // Cuadrícula de tercios
        val w3 = (r - l) / 3; val h3 = (b - t) / 3
        for (i in 1..2) {
            canvas.drawLine(l + w3 * i, t, l + w3 * i, b, grid)
            canvas.drawLine(l, t + h3 * i, r, t + h3 * i, grid)
        }
        canvas.drawRect(l, t, r, b, border)

        val rad = 8 * dp
        for ((hx, hy) in handlePoints(l, t, r, b)) canvas.drawCircle(hx, hy, rad, handle)
    }

    private fun handlePoints(l: Float, t: Float, r: Float, b: Float): List<Pair<Float, Float>> {
        val pts = mutableListOf(l to t, r to t, l to b, r to b)
        if (ratio == 0f) {
            val cx = (l + r) / 2; val cy = (t + b) / 2
            pts += listOf(cx to t, cx to b, l to cy, r to cy)
        }
        return pts
    }

    // ---------- Tacto ----------
    private var mode = 0            // bits: 1=izq, 2=der, 4=arriba, 8=abajo, 16=mover
    private var downX = 0f; private var downY = 0f
    private val start = RectF()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (ratio == null || content.isEmpty || !isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = hitTest(e.x, e.y)
                if (mode == 0) return false
                downX = e.x; downY = e.y; start.set(crop)
                parent.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                drag((e.x - downX) / scale, (e.y - downY) / scale)
                invalidate(); onChange?.invoke()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { mode = 0; return true }
        }
        return false
    }

    private fun hitTest(x: Float, y: Float): Int {
        val l = sx(crop.left); val t = sy(crop.top); val r = sx(crop.right); val b = sy(crop.bottom)
        val tol = 28 * dp
        val nearL = abs(x - l) < tol; val nearR = abs(x - r) < tol
        val nearT = abs(y - t) < tol; val nearB = abs(y - b) < tol
        val inX = x > l - tol && x < r + tol; val inY = y > t - tol && y < b + tol
        var m = 0
        // Esquinas
        if (nearL && nearT) m = 1 or 4
        else if (nearR && nearT) m = 2 or 4
        else if (nearL && nearB) m = 1 or 8
        else if (nearR && nearB) m = 2 or 8
        else if (ratio == 0f) { // bordes solo en modo libre
            if (nearL && inY) m = 1 else if (nearR && inY) m = 2
            else if (nearT && inX) m = 4 else if (nearB && inX) m = 8
        }
        if (m == 0 && x in l..r && y in t..b) m = 16
        return m
    }

    private fun drag(dx: Float, dy: Float) {
        val W = videoW.toFloat(); val H = videoH.toFloat()
        val minS = max(32f, min(W, H) * 0.05f)
        val s = start
        if (mode == 16) {
            val nx = (s.left + dx).coerceIn(0f, W - s.width())
            val ny = (s.top + dy).coerceIn(0f, H - s.height())
            crop.set(nx, ny, nx + s.width(), ny + s.height())
            return
        }
        val r = ratio ?: return
        if (r > 0f) {
            // Proporción fija: la esquina opuesta queda anclada
            val east = mode and 2 != 0; val south = mode and 8 != 0
            val ax = if (east) s.left else s.right
            val ay = if (south) s.top else s.bottom
            var w = max(s.width() + (if (east) dx else -dx), (s.height() + (if (south) dy else -dy)) * r)
            val maxW = min(if (east) W - ax else ax, (if (south) H - ay else ay) * r)
            w = w.coerceIn(min(minS, maxW), maxW)
            val h = w / r
            val left = if (east) ax else ax - w
            val top = if (south) ay else ay - h
            crop.set(left, top, left + w, top + h)
        } else {
            var l = s.left; var t = s.top; var rr = s.right; var b = s.bottom
            if (mode and 1 != 0) l = (s.left + dx).coerceIn(0f, rr - minS)
            if (mode and 2 != 0) rr = (s.right + dx).coerceIn(l + minS, W)
            if (mode and 4 != 0) t = (s.top + dy).coerceIn(0f, b - minS)
            if (mode and 8 != 0) b = (s.bottom + dy).coerceIn(t + minS, H)
            crop.set(l, t, rr, b)
        }
    }
}
