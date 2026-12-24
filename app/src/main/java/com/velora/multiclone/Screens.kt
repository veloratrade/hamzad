package com.velora.multiclone

import android.content.Intent
import com.velora.multiclone.core.SignInScreen
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.Favorites
import com.velora.multiclone.core.HomeRules
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.RelativeTime
import com.velora.multiclone.core.StorageSize

/** Reads the copies for a screen; on failure shows the list error (retry + report), never "no copies". */
private fun HzScreen.loadCopies(onOk: (List<CloneInfo>) -> Unit) {
    val spinner = ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.hz_gold)) }
    content.addView(spinner, LinearLayout.LayoutParams(-2, -2).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL; topMargin = dp(40) })
    Engine.read({ MissingApps.listed(applicationContext, Engine.listClones(applicationContext)) }) { result ->
        if (isFinishing || isDestroyed) return@read
        content.removeView(spinner)
        result.onSuccess(onOk).onFailure {
            val p = panel(16)
            p.addView(text(getString(R.string.list_error), 15f, color = dim))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(pill(getString(R.string.retry)) { content.removeAllViews(); build() })
            row.addView(pill(getString(R.string.report)) { ReportDialog.open(this) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            p.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        }
    }
}


/** «مشاهده همه» / «کلون‌های من»: every copy, same cards as the home grid. */
class CopiesActivity : HzScreen() {
    override val titleRes = R.string.copies_title
    private val adapter by lazy { CloneCardAdapter(this, changed = { content.removeAllViews(); build() }) }

    // 0.2.16: the grid below is a wrap_content RecyclerView, as on the home screen; under the
    // default ScrollView it stopped after one screen of cards (~10 with more copies listed).
    // NestedScrollView, like the home screen, lets it lay out every card.
    override fun scrollContainer(): android.widget.FrameLayout =
        androidx.core.widget.NestedScrollView(this).apply { isFillViewport = true; overScrollMode = View.OVER_SCROLL_NEVER }

    override fun build() {
        loadCopies { clones ->
            note(getString(R.string.copies_count, PersianDigits.toPersian(clones.size)))
            if (clones.isEmpty()) {
                val p = panel(14); p.addView(text(getString(R.string.home_empty), 15f, color = dim))
                goldButton(content, getString(R.string.cta_title)) { startActivity(Intent(this, PickAppActivity::class.java)) }
                return@loadCopies
            }
            // 0.2.13 «فقط مورد علاقه»: a filter of this list (pinned and favorite order unchanged)
            val only = FavoriteStore.onlyFavorites(this)
            val filter = pill((if (only) "★ " else "☆ ") + getString(R.string.favorites_only)) {
                FavoriteStore.setOnlyFavorites(this, !only); content.removeAllViews(); build()
            }
            filter.setTextColor(getColor(if (only) R.color.hz_gold else R.color.hz_text_dim))
            content.addView(filter, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            val shown = if (only) Favorites.onlyFavorites(clones, FavoriteStore.all(this)) { it.clone.packageName } else clones
            if (shown.isEmpty()) {
                val p = panel(14); p.addView(text(getString(R.string.favorites_only_empty), 15f, color = dim))
                return@loadCopies
            }
            val rv = RecyclerView(this).apply {
                layoutManager = GridLayoutManager(this@CopiesActivity, 2)
                isNestedScrollingEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            rv.adapter = adapter
            adapter.submit(shown)
            content.addView(rv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }
}

/** «آمار و گزارش‌ها»: real numbers only — copies, apps copied, storage (total and per copy), last launch from Hamzad. */
class StatsActivity : HzScreen() {
    override val titleRes = R.string.stats_title

    override fun build() {
        loadCopies { clones ->
            val sum = panel(12)
            val storageValue = text("…", 16f, bold = true)
            row(sum, gold(R.drawable.hz_ic_cube), getString(R.string.stats_copies), trailing = text(PersianDigits.toPersian(clones.size), 18f, bold = true))
            row(sum, gold(R.drawable.hz_ic_apps), getString(R.string.stats_apps), trailing = text(PersianDigits.toPersian(clones.map { it.clone.packageName }.distinct().size), 18f, bold = true))
            row(sum, gold(R.drawable.hz_ic_db), getString(R.string.stats_storage_total), trailing = storageValue)
            if (clones.isNotEmpty()) section(getString(R.string.stats_per_copy))
            val now = System.currentTimeMillis()
            val sizeViews = HashMap<Clone, TextView>()
            for (info in clones) {
                val c = info.clone
                val p = panel(8)
                val sub = getString(R.string.stats_last_launch, RelativeTime.ago(now, LaunchLog.last(this, c))) + "\n" +
                    getString(R.string.stats_launch_count, PersianDigits.toPersian(LaunchLog.count(this, c)))
                val size = text(getString(R.string.measuring), 13f, color = dim)
                sizeViews[c] = size
                row(p, CloneLook.badgedIcon(this, c, 40), c.displayName, sub, trailing = size) { CloneCardAdapter.openDetail(this, c) }
            }
            note(getString(R.string.stats_note))
            Thread({
                var total = 0L; var ok = true
                val sizes = clones.map { it.clone to CloneStatus.storageBytes(it.clone) }
                for ((_, b) in sizes) if (b == null) ok = false else total += b
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    storageValue.text = HomeRules.storage(if (ok) total else null)
                    for ((c, b) in sizes) sizeViews[c]?.text = getString(R.string.stats_storage_row, HomeRules.storage(b))
                }
            }, "hamzad-stats").start()
        }
    }
}

/** «پاکسازی و مدیریت فضا»: storage and cache per copy, clear cache per copy or for all, delete a copy. */
class CleanupActivity : HzScreen() {
    override val titleRes = R.string.cleanup_title

    override fun build() {
        loadCopies { clones ->
            val totalView = text(getString(R.string.cleanup_total, "…"), 16f, bold = true)
            val top = panel(12)
            top.addView(totalView)
            note(getString(R.string.cleanup_note), top)
            if (clones.isEmpty()) { note(getString(R.string.home_empty)); return@loadCopies }
            goldButton(content, getString(R.string.cleanup_clear_all)) { confirm(getString(R.string.cleanup_confirm_all)) { clear(clones.map { it.clone }) } }
            val sizeViews = HashMap<Clone, TextView>()
            for (info in clones) {
                val c = info.clone
                val p = panel(10)
                val size = text(getString(R.string.measuring), 13f, color = dim)
                sizeViews[c] = size
                row(p, CloneLook.badgedIcon(this, c, 40), c.displayName)
                p.addView(size)
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(pill(getString(R.string.cleanup_clear)) { confirm(getString(R.string.cleanup_confirm, c.displayName)) { clear(listOf(c)) } })
                actions.addView(pill(getString(R.string.delete)) { CloneActions.confirmDelete(this, c) { if (it) { content.removeAllViews(); build() } } },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
                p.addView(actions, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
            }
            Thread({
                val data = clones.map { Triple(it.clone, CloneStatus.storageBytes(it.clone), CloneStatus.cacheBytes(it.clone)) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val ok = data.all { it.second != null }
                    totalView.text = getString(R.string.cleanup_total, HomeRules.storage(if (ok) data.sumOf { it.second ?: 0L } else null))
                    for ((c, s, cache) in data) sizeViews[c]?.text =
                        getString(R.string.stats_storage_row, HomeRules.storage(s)) + "  ·  " + getString(R.string.cleanup_cache, HomeRules.storage(cache))
                }
            }, "hamzad-cleanup-sizes").start()
        }
    }

    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(R.string.cleanup_clear) { _, _ -> yes() }
            .setNegativeButton(R.string.cancel, null)
            .show().window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun clear(targets: List<Clone>) {
        val app = applicationContext
        Engine.run({ targets.map { it to Engine.clearCache(it) } }) { result ->
            result.onSuccess { freed ->
                for ((c, b) in freed) EventStore.add(app, AppEvent.Kind.CLEANED, app.getString(R.string.event_cleaned, c.displayName, StorageSize.format(b)))
                Toast.makeText(app, app.getString(R.string.cleanup_cleared, StorageSize.format(freed.sumOf { it.second })), Toast.LENGTH_LONG).show()
            }.onFailure {
                EventStore.add(app, AppEvent.Kind.ERROR, app.getString(R.string.error_title) + ": " + (it.message ?: ""))
                Toast.makeText(app, app.getString(R.string.engine_error, it.message ?: ""), Toast.LENGTH_LONG).show()
            }
            if (!isDestroyed) { content.removeAllViews(); build() }
        }
    }
}

/** «تنظیمات پیشرفته»: the existing settings — Google services in copies, «گزارش خطا», «درباره». */
class AdvancedSettingsActivity : HzScreen() {
    companion object {
        /** Debug builds only (smoke screenshots): guest | signed_in, how the Google account row looks. */
        const val EXTRA_SMOKE_PREVIEW = "smoke_preview"
    }

    override val titleRes = R.string.settings_title

    override fun build() {
        val p = panel(12)
        val sw = goldSwitch(Settings.googleServices(this))
        row(p, gold(R.drawable.hz_ic_google), getString(R.string.google_services), getString(R.string.settings_google_hint), sw) {
            sw.isChecked = SettingsMenu.toggleGoogle(this)
        }
        // #5 (0.2.7): Google account; 0.2.21 (owner): backups are automatic and a guest sees no
        // backup entry at all, only «ورود با حساب گوگل» (SignInScreen.entry)
        when (SettingsMenu.accountEntry(this, intent.getStringExtra(EXTRA_SMOKE_PREVIEW))) {
            SignInScreen.Entry.NONE -> Unit
            SignInScreen.Entry.SIGN_IN -> row(p, gold(R.drawable.hz_ic_google), getString(R.string.sign_in_menu), getString(R.string.sign_in_hint)) {
                startActivity(Intent(this, com.velora.multiclone.backup.BackupActivity::class.java))
            }
            SignInScreen.Entry.ACCOUNT -> row(p, gold(R.drawable.hz_ic_db), getString(R.string.account_menu), getString(R.string.account_hint)) {
                startActivity(Intent(this, com.velora.multiclone.backup.BackupActivity::class.java))
            }
        }
        row(p, gold(R.drawable.hz_ic_bug), getString(R.string.report), getString(R.string.settings_report_hint)) { ReportDialog.open(this) }
        row(p, gold(R.drawable.hz_ic_info), getString(R.string.about), getString(R.string.settings_about_hint)) {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }
}

/** «امنیت و حریم خصوصی»: optional Hamzad lock with the phone's screen lock, and the privacy summary. */
class SecurityActivity : HzScreen() {
    override val titleRes = R.string.security_title

    override fun build() {
        val p = panel(12)
        val secure = AppLock.deviceSecure(this)
        val sw = goldSwitch(AppLock.enabled(this) && secure, enabled = secure)
        row(p, gold(R.drawable.hz_ic_lock), getString(R.string.lock_title),
            getString(if (secure) R.string.lock_hint else R.string.lock_no_device_lock), sw) {
            if (!secure) {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                return@row
            }
            val on = !AppLock.enabled(this)
            AppLock.setEnabled(this, on)
            sw.isChecked = on
            Toast.makeText(this, if (on) R.string.lock_on else R.string.lock_off, Toast.LENGTH_SHORT).show()
        }
        section(getString(R.string.security_privacy_title))
        val q = panel(8)
        q.addView(text(getString(R.string.about_privacy), 14f, color = dim))
    }
}

/** «اعلان‌ها»: in-app events (copies created / deleted / renamed / cleaned, errors), newest first. */
class NotificationsActivity : HzScreen() {
    override val titleRes = R.string.notifications_title

    override fun build() {
        val events = EventStore.all(this)
        EventStore.markRead(this)
        if (events.isEmpty()) {
            val p = panel(14); p.addView(text(getString(R.string.notifications_empty), 15f, color = dim)); return
        }
        val now = System.currentTimeMillis()
        val p = panel(12)
        for (e in events) {
            val icon = when (e.kind) {
                AppEvent.Kind.CREATED -> R.drawable.hz_ic_plus
                AppEvent.Kind.DELETED -> R.drawable.hz_ic_delete
                AppEvent.Kind.RENAMED -> R.drawable.hz_ic_gear
                AppEvent.Kind.CLEANED -> R.drawable.hz_ic_broom
                AppEvent.Kind.ERROR -> R.drawable.hz_ic_bug
            }
            row(p, gold(icon), e.text, RelativeTime.ago(now, e.time).replace("هنوز اجرا نشده", ""))
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(pill(getString(R.string.notifications_clear)) { EventStore.clear(this); content.removeAllViews(); build() })
        content.addView(actions, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
    }
}
