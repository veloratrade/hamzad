package com.velora.multiclone

import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import java.util.concurrent.Executors

/**
 * 0.2.14 building blocks of the gold-glass picker and copy sheet: rounded gold ripple, skeleton
 * shimmer, the «N نسخه» pill, the sheet's background, and the app icon loader (real launcher
 * icons, read off the main thread, cached).
 */
object HzUi {
    /** Gold ripple clipped to a rounded rectangle (press state of glass cards). */
    fun goldRipple(radiusDp: Float): RippleDrawable {
        val mask = GradientDrawable().apply { cornerRadius = HzGold.dp(radiusDp); setColor(Color.WHITE) }
        return RippleDrawable(ColorStateList.valueOf(Color.argb(56, 246, 220, 142)), null, mask)
    }

    /** Glass card: GoldEdgeDrawable with a 1dp hairline, a softer edge than the home cards. */
    fun glassCard(radiusDp: Float): GoldEdgeDrawable = GoldEdgeDrawable(
        radiusDp = radiusDp, strokeDp = 1f,
        fillTop = Color.argb(240, 30, 26, 18), fillBottom = Color.argb(240, 13, 12, 10), edgeAlpha = 150,
    )

    /** «N نسخه» pill: translucent gold fill, 1dp gold hairline. */
    fun badge(): Drawable = GradientDrawable().apply {
        cornerRadius = HzGold.dp(100f)
        setColor(Color.argb(38, 217, 181, 102))
        setStroke(HzGold.dp(1f).toInt().coerceAtLeast(1), Color.argb(140, 217, 181, 102))
    }

    /** Rounded dark-gold square behind an action icon in the sheet. */
    fun iconBox(): Drawable = GradientDrawable().apply {
        cornerRadius = HzGold.dp(12f)
        setColor(Color.argb(31, 246, 220, 142))
        setStroke(HzGold.dp(1f).toInt().coerceAtLeast(1), Color.argb(46, 246, 220, 142))
    }

    fun roundedOutline(radiusDp: Float, topOnly: Boolean = false) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val r = HzGold.dp(radiusDp)
            if (topOnly) outline.setRoundRect(0, 0, view.width, (view.height + r).toInt(), r)
            else outline.setRoundRect(0, 0, view.width, view.height, r)
        }
    }
}

/**
 * Skeleton placeholder: a rounded block with a soft light band sweeping across (1.2 s loop). The
 * animation runs only while the drawable is visible (views call setVisible on attach / detach).
 */
class ShimmerDrawable(private val radiusDp: Float = 12f) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var phase = 0f
    private val base = Color.parseColor("#FF1E1A13")
    private val hi = Color.parseColor("#FF3A3122")
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidateSelf() }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        rect.set(b)
        val w = b.width().toFloat()
        // RTL: the band moves from right to left
        val x = b.right - (phase * 2f - 0.5f) * w
        paint.shader = LinearGradient(x - w * 0.5f, 0f, x, 0f, intArrayOf(base, hi, base), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        val r = HzGold.dp(radiusDp)
        canvas.drawRoundRect(rect, r, r, paint)
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) start() else stop()
        return changed
    }

    override fun start() { if (!animator.isStarted) animator.start() }
    override fun stop() { animator.cancel() }
    override fun isRunning() = animator.isRunning
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Background of the copy sheet: 24dp top corners, dark gold glass that fades darker downwards, a
 * faint gold glow at the top and a 1dp gold hairline along the top edge (brightest in the middle).
 */
class SheetBackgroundDrawable : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds; if (b.isEmpty) return
        val r = HzGold.dp(24f)
        val s = HzGold.dp(1f)
        val rect = RectF(b.left + s / 2, b.top + s / 2, b.right - s / 2, b.bottom + r)
        path.reset()
        path.addRoundRect(rect, floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
        fill.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
            intArrayOf(Color.parseColor("#FF1D1912"), Color.parseColor("#FF14110C"), Color.parseColor("#FF0C0B09")),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(path, fill)
        // soft glow under the top edge
        fill.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.top + HzGold.dp(96f),
            Color.argb(36, 226, 182, 90), Color.argb(0, 226, 182, 90), Shader.TileMode.CLAMP)
        canvas.drawPath(path, fill)
        fill.shader = null
        edge.strokeWidth = s
        edge.shader = LinearGradient(b.left.toFloat(), 0f, b.right.toFloat(), 0f,
            intArrayOf(Color.argb(60, 122, 82, 22), Color.argb(210, 246, 220, 142), Color.argb(60, 122, 82, 22)),
            null, Shader.TileMode.CLAMP)
        canvas.save()
        canvas.clipRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + r * 2)
        canvas.drawPath(path, edge)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The phones' launcher icons for the picker: ApplicationInfo.loadIcon on two background
 * threads, drawn once to a bitmap ([SIZE_DP]) and kept in a memory cache (LRU, ≤ 1/16 of the
 * heap), so scrolling never touches PackageManager. Callbacks arrive on the main thread.
 */
object AppIcons {
    const val SIZE_DP = 56f
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).coerceAtMost(32L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "hz-icons").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
    private val main = Handler(Looper.getMainLooper())
    private val waiting = HashMap<String, MutableList<(Bitmap?) -> Unit>>()

    fun cached(pkg: String): Bitmap? = cache.get(pkg)

    /** Loads [ai]'s icon; [done] runs on the main thread (immediately when cached). Main thread only. */
    fun load(context: Context, ai: ApplicationInfo, done: (Bitmap?) -> Unit) {
        val pkg = ai.packageName
        cache.get(pkg)?.let { done(it); return }
        val list = waiting[pkg]
        if (list != null) { list += done; return }
        waiting[pkg] = mutableListOf(done)
        val app = context.applicationContext
        val size = (SIZE_DP * app.resources.displayMetrics.density).toInt().coerceAtLeast(48)
        pool.execute {
            val bmp = runCatching { render(ai.loadIcon(app.packageManager), size) }.getOrNull()
            if (bmp != null) cache.put(pkg, bmp)
            main.post { waiting.remove(pkg)?.forEach { it(bmp) } }
        }
    }

    /** Warms the cache for the first apps the screen will show. */
    fun prefetch(context: Context, apps: List<ApplicationInfo>, max: Int = 40) {
        apps.take(max).forEach { ai -> if (cache.get(ai.packageName) == null && ai.packageName !in waiting) load(context, ai) {} }
    }

    private fun render(d: Drawable, size: Int): Bitmap {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(b))
        return b
    }
}
