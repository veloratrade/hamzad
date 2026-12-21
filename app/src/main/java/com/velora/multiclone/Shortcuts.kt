package com.velora.multiclone

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.PersianDigits

/** Pinned home-screen shortcuts, one per clone, with the copy number drawn on the icon. */
object Shortcuts {
    const val EXTRA_PKG = "pkg"
    const val EXTRA_SLOT = "slot"

    fun supported(context: Context) = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    fun request(context: Context, clone: Clone): Boolean {
        if (!supported(context)) return false
        return ShortcutManagerCompat.requestPinShortcut(context, info(context, clone), null)
    }

    /** The shortcut of [clone] as it should look now (its name, its numbered icon). */
    fun info(context: Context, clone: Clone): ShortcutInfoCompat {
        val intent = Intent(context, LaunchCloneActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_PKG, clone.packageName)
            .putExtra(EXTRA_SLOT, clone.slot)
        val icon = runCatching {
            badgedIcon(context.packageManager.getApplicationIcon(clone.packageName), clone.number)
        }.getOrNull()
        return ShortcutInfoCompat.Builder(context, clone.shortcutId)
            .setShortLabel(clone.shortcutLabel)
            .setLongLabel(clone.displayName)
            .setIntent(intent)
            .setIcon(icon?.let { IconCompat.createWithBitmap(it) }
                ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher))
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
        runCatching {
            ShortcutManagerCompat.disableShortcuts(
                context, listOf(clone.shortcutId), context.getString(R.string.shortcut_removed)
            )
        }
    }

    private fun badgedIcon(drawable: Drawable, number: Int): Bitmap {
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        val r = size * 0.22f
        val cx = size - r - 4f
        val cy = size - r - 4f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E53935") }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 6f
        }
        canvas.drawCircle(cx, cy, r, fill)
        canvas.drawCircle(cx, cy, r, ring)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = if (number >= 10) r * 1.0f else r * 1.25f
        }
        val y = cy - (text.descent() + text.ascent()) / 2
        canvas.drawText(PersianDigits.toPersian(number), cx, y, text)
        return bmp
    }
}
