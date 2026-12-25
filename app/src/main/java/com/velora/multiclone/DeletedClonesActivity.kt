package com.velora.multiclone

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.trash.CloneTrash

/**
 * «کلون‌های حذف‌شده» (0.2.22, owner 2026-12-25; ⚙ تنظیمات → «کلون‌های حذف‌شده»): copies deleted
 * in the last 30 days, each with «بازیابی» (back with data and accounts; a free slot when its own
 * is taken) and «حذف دائمی». Same look as «نسخه‌های کنار گذاشته‌شده» in the backup screen.
 */
class DeletedClonesActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(box)
        })
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    private fun load() {
        Thread({
            val rows = TrashService.list().map { it to TrashService.bytes(it) }
            runOnUiThread { if (!isDestroyed) show(rows) }
        }, "hamzad-trash-list").start()
    }

    private fun show(rows: List<Pair<CloneTrash.Entry, Long>>) {
        box.removeAllViews()
        val title = text(getString(R.string.trash_title), 17f, getColor(R.color.hz_gold), bold = true)
        box.addView(title)
        HzGold.goldText(title)
        box.addView(text(getString(R.string.trash_note), 13f, getColor(R.color.hz_text_dim)),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        if (rows.isEmpty()) {
            box.addView(text(getString(R.string.trash_empty), 15f, getColor(R.color.hz_text_dim)),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
            return
        }
        val now = System.currentTimeMillis()
        for ((e, bytes) in rows) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GoldEdgeDrawable(radiusDp = 16f)
            }
            card.addView(row(e, bytes, now))
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
    }

    private fun label(e: CloneTrash.Entry): String {
        e.customName.takeIf { it.isNotBlank() }?.let { return it }
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(e.packageName, 0)).toString() }
            .getOrDefault(e.label.ifBlank { e.packageName })
        return app + " " + PersianDigits.toPersian(e.slot + 1)
    }

    private fun row(e: CloneTrash.Entry, bytes: Long, now: Long): View {
        val name = label(e)
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val icon = ImageView(this).apply {
            setImageDrawable(runCatching { packageManager.getApplicationIcon(e.packageName) }
                .getOrElse { this@DeletedClonesActivity.getDrawable(R.mipmap.ic_launcher) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        top.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(name, 15f, Color.WHITE, bold = true))
        val bits = ArrayList<String>()
        bits += getString(R.string.trash_deleted_at, formatDate(e.deletedAt))
        bits += Formatter.formatShortFileSize(this, bytes)
        if (e.accounts > 0) bits += getString(R.string.trash_accounts)
        col.addView(text(bits.joinToString(" · "), 12.5f, getColor(R.color.hz_text_dim)))
        val left = CloneTrash.daysLeft(e, now)
        col.addView(text(if (left <= 0) getString(R.string.trash_today) else getString(R.string.trash_days_left, PersianDigits.toPersian(left)),
            12.5f, getColor(R.color.hz_text_dim)))
        top.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(top)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
        buttons.addView(button(getString(R.string.trash_restore), name, primary = true) { restore(e, name) })
        buttons.addView(button(getString(R.string.trash_purge), name, primary = false) { confirmPurge(e, name) },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        outer.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        return outer
    }

    private fun button(title: String, name: String, primary: Boolean, onClick: () -> Unit) =
        text(title, 14f, getColor(if (primary) R.color.hz_gold_light else R.color.hz_text_dim), bold = primary).apply {
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            minHeight = dp(40); minWidth = dp(92)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GoldEdgeDrawable(radiusDp = 20f, strokeDp = 1f, edgeAlpha = if (primary) 200 else 90)
            isClickable = true; isFocusable = true
            contentDescription = "$title $name"
            setOnClickListener { onClick() }
        }

    private fun restore(e: CloneTrash.Entry, name: String) {
        if (busy) { toast(getString(R.string.trash_busy)); return }
        busy = true
        val app = applicationContext
        Engine.run({ TrashService.restore(app, e.id) }) { r ->
            busy = false
            r.onSuccess { slot ->
                EventStore.add(app, com.velora.multiclone.core.AppEvent.Kind.CREATED, getString(R.string.trash_restore_done, name))
                val msg = if (slot == e.slot) getString(R.string.trash_restore_done, name)
                else getString(R.string.trash_restore_other_slot, name, PersianDigits.toPersian(slot + 1))
                toast(msg)
            }.onFailure { t ->
                val msg = when ((t as? CloneTrash.TrashException)?.reason) {
                    CloneTrash.Reason.APP_MISSING -> getString(R.string.trash_app_missing, e.label.ifBlank { e.packageName })
                    CloneTrash.Reason.NO_FREE_SLOT -> getString(R.string.trash_no_slot)
                    else -> getString(R.string.trash_restore_failed, t.message ?: t.javaClass.simpleName)
                }
                CrashLog.record("trash restore ${e.key}", t)
                message(msg)
            }
            if (!isDestroyed) load()
        }
    }

    private fun confirmPurge(e: CloneTrash.Entry, name: String) {
        if (busy) { toast(getString(R.string.trash_busy)); return }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.trash_purge_title, name))
            .setMessage(R.string.trash_purge_message)
            .setPositiveButton(R.string.trash_purge) { _, _ -> purge(e, name) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun purge(e: CloneTrash.Entry, name: String) {
        busy = true
        val app = applicationContext
        Engine.run({ TrashService.purge(app, e.id) }) { r ->
            busy = false
            r.onSuccess { toast(getString(R.string.trash_purge_done, name)) }
                .onFailure { message(getString(R.string.trash_purge_failed, it.message ?: it.javaClass.simpleName)) }
            if (!isDestroyed) load()
        }
    }

    private fun formatDate(at: Long): String = runCatching {
        val loc = android.icu.util.ULocale("fa_IR@calendar=persian")
        android.icu.text.DateFormat.getDateTimeInstance(
            android.icu.text.DateFormat.MEDIUM, android.icu.text.DateFormat.SHORT, loc
        ).format(java.util.Date(at))
    }.getOrElse { PersianDigits.toPersian(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at))) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun message(text: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(R.string.ok, null).show()
    }

    private fun text(s: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_ANY_RTL
        setLineSpacing(0f, 1.2f)
    }
}
