package com.velora.multiclone

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.ShortcutRanking

/**
 * Launcher shortcuts of copies: a pinned home-screen shortcut per copy («میانبر») and, since
 * clone switching phase 1, dynamic shortcuts (long-press on Hamzad's icon) for the
 * [ShortcutRanking.MAX] most-used copies. Both use the same id, label and icon (the copy's app
 * icon with its number in its accent color) and open the copy through [LaunchCloneActivity],
 * the same launch path as «اجرا».
 */
object Shortcuts {
    const val EXTRA_PKG = "pkg"
    const val EXTRA_SLOT = "slot"

    fun supported(context: Context) = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    fun request(context: Context, clone: Clone): Boolean {
        if (!supported(context)) return false
        return ShortcutManagerCompat.requestPinShortcut(context, info(context, clone), null)
    }

    /** The shortcut of [clone] as it should look now (its name, its numbered icon). */
    fun info(context: Context, clone: Clone, rank: Int? = null): ShortcutInfoCompat {
        val intent = Intent(context, LaunchCloneActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_PKG, clone.packageName)
            .putExtra(EXTRA_SLOT, clone.slot)
        val icon = runCatching { CloneLook.badgedBitmap(context, clone, 192) }.getOrNull()
        return ShortcutInfoCompat.Builder(context, clone.shortcutId)
            .setShortLabel(clone.shortcutLabel)
            .setLongLabel(clone.displayName)
            .setIntent(intent)
            .setIcon(icon?.let { IconCompat.createWithBitmap(it) }
                ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .apply { if (rank != null) setRank(rank) }
            .build()
    }

    /**
     * After «تغییر نام»: relabels the copy's shortcut on the home screen if it was pinned (the
     * launcher ignores the call when there is none). Never throws.
     */
    fun update(context: Context, clone: Clone): Boolean = runCatching {
        ShortcutManagerCompat.updateShortcuts(context, listOf(info(context, clone)))
    }.getOrDefault(false)

    fun remove(context: Context, clone: Clone) {
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(clone.shortcutId)) }
        runCatching {
            ShortcutManagerCompat.disableShortcuts(
                context, listOf(clone.shortcutId), context.getString(R.string.shortcut_removed)
            )
        }
    }

    /** A copy was opened (from Hamzad or a shortcut): tells the launcher, for its predictions. */
    fun reportUsed(context: Context, clone: Clone) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, clone.shortcutId) }
    }

    /**
     * Dynamic shortcuts = the pinned copies first, then the most-used copies of [clones]
     * ([ShortcutRanking.top] over [LaunchLog]),
     * at most 4 and never more than the launcher allows. Copies not in [clones] (deleted) drop
     * out. Call off the UI thread (draws icons); never throws.
     */
    fun refreshDynamic(context: Context, clones: List<Clone>) {
        runCatching {
            val byKey = clones.associateBy { CloneIdentity.key(it.packageName, it.slot) }
            val usages = clones.map {
                ShortcutRanking.Usage(CloneIdentity.key(it.packageName, it.slot), LaunchLog.count(context, it), LaunchLog.last(context, it) ?: 0L)
            }
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).let { if (it <= 0) ShortcutRanking.MAX else it }
            val top = ShortcutRanking.top(usages, max, CloneLook.pinnedKeys()).mapNotNull { byKey[it] }
            val infos = top.mapIndexed { i, c -> info(context, c, rank = i) }
            ShortcutManagerCompat.setDynamicShortcuts(context, infos)
        }.onFailure { CrashLog.record("Shortcuts.refreshDynamic", it) }
    }

    /**
     * [refreshDynamic] on a background thread over the copies saved on disk (no engine server
     * needed), e.g. after a launch or when the home screen shows the list.
     */
    fun refreshDynamicAsync(context: Context) {
        val app = context.applicationContext
        Thread({ refreshDynamic(app, Engine.listClonesFromDisk(app)) }, "hamzad-shortcuts").start()
    }

    /** A copy was opened: count it ([LaunchLog]), tell the launcher, re-rank the dynamic shortcuts. */
    fun onLaunched(context: Context, clone: Clone) {
        val app = context.applicationContext
        LaunchLog.record(app, clone)
        reportUsed(app, clone)
        refreshDynamicAsync(app)
    }
}
