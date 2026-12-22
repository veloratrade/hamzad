package com.velora.multiclone

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.StorageSize

/**
 * «جزئیات همزاد» (0.2.4, design/mockups/ui-detail-dark.png): one copy — its icon and number, its
 * name («تغییر نام»), «اجرا», and «تنظیمات نسخه»: Google services (the app-wide setting of
 * 0.2.3, applied to every copy from its next start), notifications (Hamzad's own Android
 * notification setting: every copy posts as Hamzad), home-screen shortcut, storage used,
 * «حذف نسخه». Bottom bar: همزاد (back to the list) · تنظیمات (settings menu) · راهنما (About).
 */
class CopyDetailActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_PKG = "pkg"
        const val EXTRA_SLOT = "slot"
    }

    private var clone: Clone? = null
    private lateinit var name: TextView
    private lateinit var google: MaterialSwitch
    private lateinit var notifications: MaterialSwitch
    private lateinit var storage: TextView
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        setContentView(R.layout.activity_copy_detail)
        val pkg = intent.getStringExtra(EXTRA_PKG)
        val slot = intent.getIntExtra(EXTRA_SLOT, -1)
        if (pkg.isNullOrEmpty() || slot < 0) { finish(); return }
        // Shown at once from what the phone knows; the engine's copy (its name) follows.
        clone = Clone(pkg, slot, Engine.appLabel(this, pkg))

        findViewById<View>(R.id.detail_glow).background = RadialGlowDrawable(Color.argb(200, 74, 52, 170))
        name = findViewById(R.id.detail_name)
        google = findViewById(R.id.detail_google)
        notifications = findViewById(R.id.detail_notifications)
        storage = findViewById(R.id.detail_storage)

        findViewById<ImageView>(R.id.detail_icon).setImageDrawable(
            runCatching { packageManager.getApplicationIcon(pkg) }.getOrElse { getDrawable(R.mipmap.ic_launcher) }
        )
        findViewById<TextView>(R.id.detail_badge).apply {
            text = PersianDigits.toPersian(slot + 1)
            contentDescription = getString(R.string.badge_content, PersianDigits.toPersian(slot + 1))
        }
        bindName()
        bindColor()
        bindPin()

        findViewById<View>(R.id.detail_name_row).setOnClickListener {
            clone?.let { c -> CloneActions.rename(this, c) { renamed -> if (renamed != null) { clone = renamed; bindName() } } }
        }
        findViewById<View>(R.id.detail_pin_row).setOnClickListener {
            clone?.let { c -> CloneActions.togglePin(this, c) { bindPin() } }
        }
        findViewById<View>(R.id.detail_color_row).setOnClickListener {
            clone?.let { c -> CloneActions.pickColor(this, c) { bindColor() } }
        }
        findViewById<View>(R.id.detail_run).setOnClickListener { clone?.let { CloneActions.launch(this, it) } }
        findViewById<View>(R.id.detail_google_row).setOnClickListener { google.toggle() }
        google.setOnCheckedChangeListener { _, checked ->
            if (!binding && checked != Settings.googleServices(this)) SettingsMenu.toggleGoogle(this)
        }
        findViewById<View>(R.id.detail_notifications_row).setOnClickListener { openNotificationSettings() }
        notifications.setOnCheckedChangeListener { _, _ ->
            if (!binding) { openNotificationSettings(); bindSwitches() }
        }
        findViewById<View>(R.id.detail_shortcut).setOnClickListener { clone?.let { CloneActions.addShortcut(this, it) } }
        findViewById<View>(R.id.detail_delete).setOnClickListener {
            clone?.let { c -> CloneActions.confirmDelete(this, c) { deleted -> if (deleted) finish() } }
        }
        findViewById<View>(R.id.nav_home).setOnClickListener { finish() }
        findViewById<View>(R.id.nav_settings).setOnClickListener { v -> SettingsMenu.show(this, v) { bindSwitches() } }
        findViewById<View>(R.id.nav_help).setOnClickListener { startActivity(Intent(this, AboutActivity::class.java)) }
        loadCopy(pkg, slot)
    }

    override fun onResume() {
        super.onResume()
        bindSwitches()
    }

    private fun bindName() {
        name.text = clone?.displayName ?: ""
    }

    /** «سنجاق» row: pin or unpin, the icon dimmed when not pinned. */
    private fun bindPin() {
        val c = clone ?: return
        val pinned = CloneLook.isPinned(c)
        findViewById<TextView>(R.id.detail_pin_text).setText(if (pinned) R.string.unpin_detail else R.string.pin_detail)
        findViewById<View>(R.id.detail_pin_icon).alpha = if (pinned) 1f else 0.45f
    }

    /** Clone identity: the number badge and the «رنگ نسخه» swatch in the copy's accent color. */
    private fun bindColor() {
        val c = clone ?: return
        val color = CloneLook.color(c)
        findViewById<TextView>(R.id.detail_badge).apply {
            background = background.mutate().also { it.setTint(color) }
            setTextColor(CloneIdentity.ON_ACCENT)
        }
        findViewById<View>(R.id.detail_color_swatch).apply {
            background = background.mutate().also { it.setTint(color) }
        }
    }

    private fun bindSwitches() {
        binding = true
        google.isChecked = Settings.googleServices(this)
        notifications.isChecked = NotificationManagerCompat.from(this).areNotificationsEnabled()
        binding = false
    }

    /** The copy as the engine lists it (its custom name); gone = say so and close. */
    private fun loadCopy(pkg: String, slot: Int) {
        Engine.read({ Engine.listClones(applicationContext).firstOrNull { it.packageName == pkg && it.slot == slot } }) { result ->
            if (isFinishing || isDestroyed) return@read
            result.onSuccess { found ->
                if (found == null) {
                    Toast.makeText(this, R.string.clone_missing, Toast.LENGTH_LONG).show(); finish(); return@read
                }
                clone = found
                bindName()
                bindColor()
                loadStorage(found)
            }
            // A list error leaves the default name; actions still go through the engine's checks.
        }
    }

    private fun loadStorage(c: Clone) {
        Thread({
            val bytes = CloneStatus.storageBytes(c)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                storage.text = if (bytes == null) getString(R.string.detail_storage_loading)
                else getString(R.string.detail_storage, StorageSize.format(bytes))
            }
        }, "hamzad-storage").start()
    }

    /** Copies post notifications as Hamzad, so this is Hamzad's own Android notification page. */
    private fun openNotificationSettings() {
        Toast.makeText(this, R.string.notifications_hint, Toast.LENGTH_LONG).show()
        val intent = if (Build.VERSION.SDK_INT >= 26) {
            Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))
        }
        runCatching { startActivity(intent) }
    }
}
