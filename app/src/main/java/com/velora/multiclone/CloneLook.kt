package com.velora.multiclone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.Favorites
import com.velora.multiclone.core.PinOrder
import top.niunaijun.blackbox.core.CloneStyles
import top.niunaijun.blackbox.utils.CloneBadge

/**
 * Clone identity (clone switching, phase 1): each copy's accent color and its number badge, the
 * same on the home cards, every list, the shortcuts and the copy's task in recents. The display
 * name is [Clone.displayName] (stored by «تغییر نام» in CloneLabels). Colors live in the small
 * presentation store [CloneStyles] (keyed by package + engine user id), never in a copy's data;
 * nothing here deletes anything of a copy.
 */
object CloneLook {
    @Volatile private var cache: Map<String, Int>? = null
    @Volatile private var pinCache: Map<String, Long>? = null
    private val icons = LruCache<String, Bitmap>(48)

    private fun key(c: Clone) = CloneIdentity.key(c.packageName, c.slot)

    private fun colors(): Map<String, Int> =
        cache ?: runCatching { CloneStyles.all() }.getOrDefault(emptyMap()).also { cache = it }

    /**
     * Gives every copy of [clones] that has no color yet its color ([CloneIdentity.assign]) and
     * stores only those new ones. Any thread; never throws.
     */
    fun ensure(clones: Collection<Clone>) {
        if (clones.isEmpty()) return
        runCatching {
            synchronized(this) {
                val current = CloneStyles.all()
                val assigned = CloneIdentity.assign(current, clones.map { it.packageName to it.slot })
                val added = assigned.filterKeys { it !in current }
                if (added.isNotEmpty()) CloneStyles.putAll(added)
                cache = assigned
            }
        }.onFailure { CrashLog.record("CloneLook.ensure", it) }
    }

    /** The copy's accent color (ARGB); gold until it has one. */
    fun color(clone: Clone): Int = colors()[key(clone)] ?: CloneBadge.DEFAULT_COLOR

    /** «رنگ نسخه»: stores the color the user picked. Returns false when it could not be saved. */
    fun setColor(clone: Clone, argb: Int): Boolean = synchronized(this) {
        val ok = runCatching { CloneStyles.putAll(mapOf(key(clone) to argb)) }.getOrDefault(false)
        cache = null
        ok
    }

    /** A new copy in a slot an earlier copy used starts fresh: new color, not pinned (presentation only). */
    fun resetFor(packageName: String, slot: Int) {
        synchronized(this) {
            runCatching { CloneStyles.reset(packageName, slot) }
            cache = null
            pinCache = null
        }
    }

    /** Drops the cached colors and pins (after a restore wrote them). */
    fun invalidate() {
        cache = null
        pinCache = null
    }

    // ---- «سنجاق» (pin) ----

    /** Pinned copies: key to pin sequence (lower = pinned earlier). */
    fun pins(): Map<String, Long> =
        pinCache ?: runCatching { CloneStyles.pins() }.getOrDefault(emptyMap()).also { pinCache = it }

    fun isPinned(clone: Clone): Boolean = key(clone) in pins()

    /** Pins (after every pinned copy) or unpins [clone]. Returns false when it could not be saved. */
    fun setPinned(clone: Clone, pinned: Boolean): Boolean = synchronized(this) {
        val ok = runCatching {
            val seq = if (pinned) PinOrder.nextSeq(CloneStyles.pins()) else null
            CloneStyles.setPin(clone.packageName, clone.slot, seq)
        }.getOrDefault(false)
        pinCache = null
        ok
    }

    /**
     * [infos] with the pinned copies first (pin order), then the copies of «مورد علاقه» apps
     * (0.2.13), then the rest, each in their order ([Favorites.order]).
     */
    fun ordered(infos: List<CloneInfo>): List<CloneInfo> =
        Favorites.order(infos, pins(), runCatching { FavoriteStore.all() }.getOrDefault(emptySet()), { key(it.clone) }, { it.clone.packageName })

    /** Keys of the pinned copies in pin order. */
    fun pinnedKeys(): List<String> = PinOrder.pinnedKeys(pins())

    /** The copy's app icon with its number in its color, [sizePx] square; null if no icon. */
    fun badgedBitmap(context: Context, clone: Clone, sizePx: Int): Bitmap? {
        val color = color(clone)
        val k = "${key(clone)}#$color#$sizePx"
        icons.get(k)?.let { return it }
        val icon = runCatching { context.packageManager.getApplicationIcon(clone.packageName) }
            .getOrElse { context.getDrawable(R.mipmap.ic_launcher) }
        val b = runCatching { CloneBadge.draw(icon, clone.number, color, sizePx) }.getOrNull() ?: return null
        icons.put(k, b)
        return b
    }

    fun badgedIcon(context: Context, clone: Clone, sizeDp: Int): Drawable? {
        val px = (sizeDp * context.resources.displayMetrics.density).toInt().coerceAtLeast(48)
        return badgedBitmap(context, clone, px)?.let { BitmapDrawable(context.resources, it) }
            ?: runCatching { context.packageManager.getApplicationIcon(clone.packageName) }.getOrNull()
    }
}
