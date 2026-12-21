package com.velora.multiclone

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.ErrorReport
import com.velora.multiclone.core.PersianDigits

/**
 * Main screen (0.2.4, design/mockups/hamzad-ui.png): glass cards, one per copy. Tap a card =
 * copy detail; tap the app icon = «اجرا»; ⋮ = «تغییر نام» / «میانبر» / «حذف»; long-press =
 * «تغییر نام» (as in 0.2.3); ⚙ = the settings menu; gold «افزودن نسخه» = pick an app.
 * A list that could not be read shows the error + «تلاش دوباره», never "no copies".
 */
class MainActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var loading: View
    private lateinit var listError: View
    private val adapter = CloneAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        window.setBackgroundDrawable(MainBackdropDrawable())
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        loading = findViewById(R.id.loading)
        listError = findViewById(R.id.list_error)
        findViewById<View>(R.id.list_retry).setOnClickListener { refresh() }
        findViewById<View>(R.id.list_report).setOnClickListener { ReportDialog.open(this) }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<View>(R.id.add_glow).background = RadialGlowDrawable(Color.argb(110, 226, 190, 105))
        findViewById<View>(R.id.add).setOnClickListener {
            startActivity(Intent(this, PickAppActivity::class.java))
        }
        findViewById<View>(R.id.settings).setOnClickListener { v -> SettingsMenu.show(this, v) }
        askNotificationsOnce()
        MultiCloneApp.initError?.let { err ->
            if (savedInstanceState == null) {
                ReportDialog.showError(
                    this, getString(R.string.engine_init_title),
                    getString(R.string.engine_init_message, ErrorReport.userMessage(err.toString())),
                )
            }
        }
    }

    /**
     * Apps inside copies post their notifications as this app, so on Android 13+ (with a
     * targetSdk that requires it) ask once for the notification permission.
     */
    private fun askNotificationsOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33 || applicationInfo.targetSdkVersion < 33) return
        val perm = android.Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("multiclone_ui", MODE_PRIVATE)
        if (prefs.getBoolean("asked_notifications", false)) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        requestPermissions(arrayOf(perm), 33)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        loading.visibility = View.VISIBLE
        listError.visibility = View.GONE
        Engine.read({ Engine.listClones(applicationContext).map { CloneStatus.of(it) } }) { result ->
            loading.visibility = View.GONE
            val clones = result.getOrElse {
                // The list could not be read: say so and offer a retry. Never show it as "no
                // copies" — they are still there (0.2.1 showed an empty list here).
                adapter.submit(emptyList())
                empty.visibility = View.GONE
                listError.visibility = View.VISIBLE
                return@read
            }
            adapter.submit(clones)
            empty.visibility = if (clones.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun openDetail(clone: Clone) {
        startActivity(
            Intent(this, CopyDetailActivity::class.java)
                .putExtra(CopyDetailActivity.EXTRA_PKG, clone.packageName)
                .putExtra(CopyDetailActivity.EXTRA_SLOT, clone.slot)
        )
    }

    /** ⋮ of a card: glass menu under the button, right edges aligned (mockup card 2). */
    private fun showCardMenu(anchor: View, clone: Clone) {
        val content = layoutInflater.inflate(R.layout.popup_clone_menu, null)
        val popup = PopupWindow(content, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.elevation = dp(8f)
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        anchor.isActivated = true
        popup.setOnDismissListener { anchor.isActivated = false }
        content.findViewById<View>(R.id.menu_rename).setOnClickListener {
            popup.dismiss(); CloneActions.rename(this, clone) { refresh() }
        }
        content.findViewById<View>(R.id.menu_shortcut).setOnClickListener {
            popup.dismiss(); CloneActions.addShortcut(this, clone)
        }
        content.findViewById<View>(R.id.menu_delete).setOnClickListener {
            popup.dismiss()
            CloneActions.confirmDelete(this, clone, started = { loading.visibility = View.VISIBLE }) { refresh() }
        }
        popup.showAsDropDown(anchor, 0, dp(4f).toInt(), Gravity.RIGHT)
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private inner class CloneAdapter : RecyclerView.Adapter<CloneAdapter.Holder>() {
        private var items: List<CloneInfo> = emptyList()

        fun submit(newItems: List<CloneInfo>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val badge: TextView = v.findViewById(R.id.badge)
            val title: TextView = v.findViewById(R.id.title)
            val more: View = v.findViewById(R.id.more)
            val statusText: TextView = v.findViewById(R.id.status_text)
            val statusDot: View = v.findViewById(R.id.status_dot)
            val playChip: View = v.findViewById(R.id.play_chip)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_clone, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val info = items[position]
            val clone = info.clone
            h.title.text = clone.displayName
            h.badge.text = PersianDigits.toPersian(clone.number)
            h.badge.contentDescription = getString(R.string.badge_content, PersianDigits.toPersian(clone.number))
            h.icon.setImageDrawable(
                runCatching { packageManager.getApplicationIcon(clone.packageName) }
                    .getOrElse { getDrawable(R.mipmap.ic_launcher) }
            )
            // The emulator smoke finds a copy on this screen by its package (uiautomator dump).
            h.icon.contentDescription = clone.packageName
            h.statusText.setText(if (info.running) R.string.status_running else R.string.status_stopped)
            h.statusDot.background.mutate().setTint(getColor(if (info.running) R.color.hz_running else R.color.hz_stopped))
            h.playChip.visibility = if (info.googlePlay) View.VISIBLE else View.GONE
            h.itemView.setOnClickListener { openDetail(clone) }
            h.itemView.setOnLongClickListener { CloneActions.rename(this@MainActivity, clone) { refresh() }; true }
            h.icon.setOnClickListener { CloneActions.launch(this@MainActivity, clone) }
            h.more.setOnClickListener { showCardMenu(it, clone) }
        }
    }
}
