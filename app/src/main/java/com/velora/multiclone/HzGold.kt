package com.velora.multiclone

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.TextView

/**
 * The 0.2.5 black-and-gold look (design/mockups/hamzad-home-v2.png), drawn in code so it is the
 * same on every Android version: gold-edged dark glass panels, the gold pill, the raised bottom
 * bar, the gold title. Colours were sampled from the mockup.
 */
object HzGold {
    val LIGHT = Color.parseColor("#FFF6DC8E")
    val MID = Color.parseColor("#FFE2B65A")
    val DEEP = Color.parseColor("#FFB98428")
    val DARK = Color.parseColor("#FF7A5216")
    val GREEN = Color.parseColor("#FF3FD96B")

    fun dp(v: Float) = v * Resources.getSystem().displayMetrics.density

    /** Gold gradient on a text (the big «همزاد», section titles). Call after the text is set. */
    fun goldText(tv: TextView, vertical: Boolean = true) {
        tv.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val h = (b - t).toFloat(); val w = (r - l).toFloat()
            (v as TextView).paint.shader = if (vertical)
                LinearGradient(0f, 0f, 0f, h, intArrayOf(LIGHT, MID, DEEP), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            else LinearGradient(0f, 0f, w, 0f, intArrayOf(DEEP, LIGHT, MID), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            v.invalidate()
        }
        tv.requestLayout()
    }
}

/**
 * Dark glass panel with a thin gold edge that is brighter at the top (stats bar, tools row,
 * copy cards, the small outlined buttons). [fill] = top/bottom of the glass gradient.
 */
open class GoldEdgeDrawable(
    private val radiusDp: Float,
    private val strokeDp: Float = 1.2f,
    private val fillTop: Int = Color.argb(235, 22, 19, 14),
    private val fillBottom: Int = Color.argb(235, 8, 8, 8),
    private val edgeAlpha: Int = 255,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var pressed = false

    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val s = HzGold.dp(strokeDp); val r = HzGold.dp(radiusDp)
        val rect = RectF(b.left + s, b.top + s, b.right - s, b.bottom - s)
        fill.color = Color.BLACK // opaque: a shader is modulated by the paint's alpha
        fill.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, fillTop, fillBottom, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, fill)
        val a = edgeAlpha
        edge.strokeWidth = s
        edge.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(withA(HzGold.LIGHT, a), withA(HzGold.DEEP, a * 7 / 10), withA(HzGold.MID, a * 9 / 10), withA(HzGold.DARK, a / 2)),
            floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, edge)
        // soft outer glow of the edge (the mockup's panels shine slightly)
        glow.strokeWidth = s * 3f
        glow.color = Color.argb(if (pressed) 90 else 38, 226, 182, 90)
        canvas.drawRoundRect(rect, r, r, glow)
        if (pressed) { fill.shader = null; fill.color = Color.argb(40, 226, 182, 90); canvas.drawRoundRect(rect, r, r, fill) }
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val p = state.contains(android.R.attr.state_pressed)
        if (p != pressed) { pressed = p; invalidateSelf(); return true }
        return false
    }

    private fun withA(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The big gold pill of «ساخت کلون جدید»: metallic gold gradient + top highlight + glow. */
class GoldPillDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var pressed = false

    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val inset = HzGold.dp(6f)
        val rect = RectF(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        val r = rect.height() / 2
        // outer glow
        paint.shader = null
        for (i in 3 downTo 1) {
            paint.color = Color.argb(22 * i, 240, 190, 80)
            val g = HzGold.dp(2f * (4 - i))
            canvas.drawRoundRect(RectF(rect.left - g, rect.top - g, rect.right + g, rect.bottom + g), r + g, r + g, paint)
        }
        paint.color = Color.BLACK // opaque: a shader is modulated by the paint's alpha (the glow left it at 22)
        paint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom,
            intArrayOf(Color.parseColor("#FFFBE7A8"), Color.parseColor("#FFEBC266"), Color.parseColor("#FFD29A3A"), Color.parseColor("#FFB57A22")),
            floatArrayOf(0f, 0.38f, 0.75f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, paint)
        // glossy top highlight
        paint.shader = LinearGradient(0f, rect.top, 0f, rect.centerY(), Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        val hi = RectF(rect.left + r * 0.4f, rect.top + HzGold.dp(2f), rect.right - r * 0.4f, rect.centerY())
        canvas.drawRoundRect(hi, hi.height() / 2, hi.height() / 2, paint)
        paint.shader = null
        if (pressed) { paint.color = Color.argb(50, 0, 0, 0); canvas.drawRoundRect(rect, r, r, paint) }
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        val p = state.contains(android.R.attr.state_pressed)
        if (p != pressed) { pressed = p; invalidateSelf(); return true }
        return false
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The round «+» seat on the gold pill: black disc, gold ring, light glow. */
class GoldRingDrawable(private val ringDp: Float = 3f, private val fillColor: Int = Color.parseColor("#FF0C0A07")) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val cx = b.exactCenterX(); val cy = b.exactCenterY()
        val r = minOf(b.width(), b.height()) / 2f
        val ring = HzGold.dp(ringDp)
        paint.shader = RadialGradient(cx, cy, r, intArrayOf(Color.argb(150, 255, 205, 100), Color.argb(0, 255, 205, 100)), floatArrayOf(0.7f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, paint)
        val rr = r * 0.82f
        paint.shader = LinearGradient(cx - rr, cy - rr, cx + rr, cy + rr, intArrayOf(HzGold.LIGHT, HzGold.MID, HzGold.DARK), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, rr, paint)
        paint.shader = RadialGradient(cx, cy - rr * 0.3f, rr, intArrayOf(Color.parseColor("#FF2A241A"), fillColor), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, rr - ring, paint)
        paint.shader = null
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Bottom bar with the raised centre (خانه): dark glass, gold top edge that rises around the
 * centre item. [bumpDp] = how far the centre rises above the bar.
 */
class NavBarDrawable(private val bumpDp: Float = 18f, private val bumpWidthDp: Float = 140f) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val bump = HzGold.dp(bumpDp); val bw = HzGold.dp(bumpWidthDp)
        val top = b.top + bump; val cx = b.exactCenterX(); val r = HzGold.dp(26f)
        path.reset()
        path.moveTo(b.left.toFloat(), b.bottom.toFloat())
        path.lineTo(b.left.toFloat(), top + r)
        path.quadTo(b.left.toFloat(), top, b.left + r, top)
        path.lineTo(cx - bw / 2 - HzGold.dp(18f), top)
        path.cubicTo(cx - bw / 2, top, cx - bw / 2 + HzGold.dp(8f), b.top.toFloat(), cx - bw / 4, b.top.toFloat())
        path.lineTo(cx + bw / 4, b.top.toFloat())
        path.cubicTo(cx + bw / 2 - HzGold.dp(8f), b.top.toFloat(), cx + bw / 2, top, cx + bw / 2 + HzGold.dp(18f), top)
        path.lineTo(b.right - r, top)
        path.quadTo(b.right.toFloat(), top, b.right.toFloat(), top + r)
        path.lineTo(b.right.toFloat(), b.bottom.toFloat())
        path.close()
        fill.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), Color.argb(250, 24, 20, 14), Color.argb(255, 6, 6, 6), Shader.TileMode.CLAMP)
        canvas.drawPath(path, fill)
        edge.strokeWidth = HzGold.dp(1.4f)
        edge.shader = LinearGradient(b.left.toFloat(), 0f, b.right.toFloat(), 0f,
            intArrayOf(HzGold.DARK, HzGold.MID, HzGold.LIGHT, HzGold.MID, HzGold.DARK), null, Shader.TileMode.CLAMP)
        canvas.drawPath(path, edge)
        // the glow under the raised centre
        fill.shader = RadialGradient(cx, b.top + bump, bw * 0.6f, Color.argb(70, 240, 190, 80), Color.argb(0, 240, 190, 80), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, b.top + bump, bw * 0.6f, fill)
        fill.shader = null
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The small gold corner ribbon with a star on each copy card (top-left in the mockup). */
class CornerRibbonDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val s = b.width().toFloat()
        path.reset(); path.moveTo(b.left.toFloat(), b.top.toFloat()); path.lineTo(b.left + s, b.top.toFloat()); path.lineTo(b.left.toFloat(), b.top + s); path.close()
        paint.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.left + s / 2, b.top + s / 2, HzGold.LIGHT, HzGold.DEEP, Shader.TileMode.CLAMP)
        canvas.drawPath(path, paint)
        // five-point star in the corner
        val cx = b.left + s * 0.27f; val cy = b.top + s * 0.27f; val R = s * 0.15f; val r = R * 0.45f
        path.reset()
        for (i in 0 until 10) {
            val ang = Math.toRadians((-90 + i * 36).toDouble())
            val rad = if (i % 2 == 0) R else r
            val x = cx + (rad * Math.cos(ang)).toFloat(); val y = cy + (rad * Math.sin(ang)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.shader = null; paint.color = Color.parseColor("#FF1A1206")
        canvas.drawPath(path, paint)
        paint.color = Color.BLACK
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Black screen background with the gold flowing-light art (hz_home_backdrop), centre-cropped to the width. */
class HomeBackdropDrawable(res: Resources) : Drawable() {
    private val bmp = runCatching { android.graphics.BitmapFactory.decodeResource(res, R.drawable.hz_home_backdrop) }.getOrNull()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawColor(Color.BLACK)
        val bm = bmp ?: return
        val scale = b.width().toFloat() / bm.width
        val h = bm.height * scale
        val dst = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + h)
        canvas.drawBitmap(bm, null, dst, paint)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
