package com.velora.multiclone

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Backgrounds of the 0.2.4 screens. Glow positions and colours are read off the mockups
 * (design/mockups/hamzad-ui.png: deep navy with a gold glow behind the first card, a violet glow
 * at the left of the second card; ui-detail-dark.png: violet glow behind the app icon).
 * Drawn with radial gradients, so they look the same on every Android version and size.
 */
class MainBackdropDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val base = Color.parseColor("#141535")

    /** (x, y, radius) as fractions of the width / height / width, centre colour. */
    private val glows = listOf(
        Glow(0.70f, 0.20f, 0.42f, Color.argb(150, 201, 163, 90)),
        Glow(0.30f, 0.43f, 0.40f, Color.argb(150, 125, 58, 196)),
        Glow(0.95f, 0.52f, 0.30f, Color.argb(60, 125, 58, 196)),
    )

    private data class Glow(val x: Float, val y: Float, val r: Float, val color: Int)

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawColor(base)
        val w = b.width().toFloat(); val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        for (g in glows) {
            val cx = b.left + g.x * w; val cy = b.top + g.y * h; val r = g.r * w
            paint.shader = RadialGradient(
                cx, cy, r, intArrayOf(g.color, Color.argb(Color.alpha(g.color) / 3, Color.red(g.color), Color.green(g.color), Color.blue(g.color)), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy, r, paint)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** A soft round glow filling its bounds (the gold glow around «افزودن نسخه», the icon glow). */
class RadialGlowDrawable(private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX(); val cy = b.exactCenterY()
        val r = minOf(b.width(), b.height()) / 2f
        paint.shader = RadialGradient(
            cx, cy, r, intArrayOf(color, Color.argb(Color.alpha(color) / 3, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.save()
        // elliptical: stretch the circle to the bounds' aspect ratio
        canvas.scale(b.width() / (2f * r), b.height() / (2f * r), cx, cy)
        canvas.drawCircle(cx, cy, r, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
