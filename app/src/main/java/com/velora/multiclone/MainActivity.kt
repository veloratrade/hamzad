package com.velora.multiclone

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.velora.multiclone.core.ErrorReport
import com.velora.multiclone.core.PersianDigits

/**
 * «همزاد» main screen (0.2.3 redesign): one glass card per copy (icon + number, name, running
 * status, Google Play chip). Tap = the copy's screen, ⋮ = rename / shortcut / delete,
 * long-press = rename, gear = settings, gold button = add a copy.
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
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        loading = findViewById(R.id.loading)
        listError = findViewById(R.id.list_error)
        findViewById<View>(R.id.list_retry).setOnClickListener { refresh() }
        findViewById<View>(R.id.list_report).setOnClickListener { ReportDialog.open(this) }
        findViewById<View>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<ExtendedFloatingActionButton>(R.id.add).setOnClickListener {
            startActivity(Intent(this, PickAppActivity::class.java))
        }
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
        Engine.read({ Engine.listRows(applicationContext) }) { result ->
            loading.visibility = View.GONE
            val rows = result.getOrElse {
                // The list could not be read: say so and offer a retry. Never show it as "no
                // copies" — they are still there (0.2.1 showed an empty list here).
                adapter.submit(emptyList())
                empty.visibility = View.GONE
                listError.visibility = View.VISIBLE
                return@read
            }
            adapter.submit(rows)
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun open(row: Engine.Row) {
        startActivity(
            Intent(this, CloneActivity::class.java)
                .putExtra(Shortcuts.EXTRA_PKG, row.clone.packageName)
                .putExtra(Shortcuts.EXTRA_SLOT, row.clone.slot)
        )
    }

    private fun menu(anchor: View, row: Engine.Row) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.clone, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.clone_rename -> CloneActions.renameDialog(this, row.clone) { refresh() }
                R.id.clone_shortcut -> CloneActions.addShortcut(this, row.clone)
                R.id.clone_delete -> CloneActions.confirmDelete(this, row.clone) { refresh() }
            }
            true
        }
        popup.show()
    }

    private inner class CloneAdapter : RecyclerView.Adapter<CloneAdapter.Holder>() {
        private var items: List<Engine.Row> = emptyList()

        fun submit(newItems: List<Engine.Row>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val badge: TextView = v.findViewById(R.id.badge)
            val title: TextView = v.findViewById(R.id.title)
            val status: TextView = v.findViewById(R.id.status)
            val google: TextView = v.findViewById(R.id.google)
            val more: View = v.findViewById(R.id.more)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_clone, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val row = items[position]
            val clone = row.clone
            h.title.text = clone.displayName
            h.badge.text = PersianDigits.toPersian(clone.number)
            h.icon.setImageDrawable(CloneActions.icon(this@MainActivity, clone.packageName))
            val statusText = getString(if (row.running) R.string.status_running else R.string.status_stopped)
            h.status.text = statusText
            h.status.setCompoundDrawablesRelativeWithIntrinsicBounds(
                if (row.running) R.drawable.dot_running else R.drawable.dot_stopped, 0, 0, 0
            )
            h.google.visibility = if (row.google) View.VISIBLE else View.GONE
            // Screen readers (and the emulator smoke test) also get the package name.
            h.itemView.contentDescription = getString(R.string.card_description, clone.displayName, statusText, clone.packageName)
            h.itemView.setOnClickListener { open(row) }
            h.itemView.setOnLongClickListener { CloneActions.renameDialog(this@MainActivity, clone) { refresh() }; true }
            h.more.setOnClickListener { menu(h.more, row) }
        }
    }
}
