package com.velora.multiclone

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.ErrorReport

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

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.menu_google)?.isChecked = Settings.googleServices(this)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.menu_google -> {
            val on = !Settings.googleServices(this)
            Settings.setGoogleServices(this, on)
            item.isChecked = on
            Toast.makeText(
                this, if (on) R.string.google_services_on else R.string.google_services_off, Toast.LENGTH_LONG
            ).show()
            true
        }
        R.id.menu_report -> {
            ReportDialog.open(this); true
        }
        R.id.menu_about -> {
            startActivity(Intent(this, AboutActivity::class.java)); true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        loading.visibility = View.VISIBLE
        listError.visibility = View.GONE
        Engine.read({ Engine.listClones(applicationContext) }) { result ->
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

    private fun launch(clone: Clone) {
        Toast.makeText(this, getString(R.string.launching, clone.displayName), Toast.LENGTH_SHORT).show()
        Engine.run({ Engine.launch(applicationContext, clone) }) { result ->
            val error = result.exceptionOrNull()
            if (error != null) {
                ReportDialog.showError(
                    this, getString(R.string.error_title),
                    getString(R.string.launch_error, ErrorReport.userMessage(error.message)),
                )
            } else if (result.getOrNull() != true) {
                ReportDialog.showError(this, getString(R.string.error_title), getString(R.string.launch_failed))
            }
        }
    }

    private fun addShortcut(clone: Clone) {
        if (!Shortcuts.supported(this)) {
            Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show(); return
        }
        val ok = Shortcuts.request(this, clone)
        Toast.makeText(
            this, if (ok) R.string.shortcut_requested else R.string.shortcut_failed, Toast.LENGTH_LONG
        ).show()
    }

    /** «تغییر نام»: long-press a copy. Empty = back to the default name. */
    private fun rename(clone: Clone) {
        val view = layoutInflater.inflate(R.layout.dialog_rename, null)
        val field = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.name)
        val layout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.name_layout)
        val defaultName = CloneNaming.defaultLabel(clone.appLabel, clone.slot)
        layout.helperText = getString(R.string.rename_hint, defaultName)
        layout.placeholderText = defaultName
        field.setText(clone.customName ?: "")
        field.setSelection(field.text?.length ?: 0)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.rename_title, clone.displayName))
            .setView(view)
            .setPositiveButton(R.string.rename_save) { _, _ ->
                val input = field.text?.toString()
                Engine.run({
                    val renamed = Engine.rename(clone, input)
                    Shortcuts.update(applicationContext, renamed)
                    renamed
                }) { result ->
                    result.onSuccess {
                        Toast.makeText(this, getString(R.string.renamed, it.displayName), Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(this, getString(R.string.rename_failed, it.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                    refresh()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(clone: Clone) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.delete_title, clone.displayName))
            .setMessage(R.string.delete_message)
            .setPositiveButton(R.string.delete) { _, _ -> delete(clone) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun delete(clone: Clone) {
        loading.visibility = View.VISIBLE
        Engine.run({ Engine.delete(applicationContext, clone) }) { result ->
            if (result.isSuccess) {
                Shortcuts.remove(this, clone)
                Toast.makeText(this, getString(R.string.deleted, clone.displayName), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.delete_failed, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
            }
            refresh()
        }
    }

    private inner class CloneAdapter : RecyclerView.Adapter<CloneAdapter.Holder>() {
        private var items: List<Clone> = emptyList()

        fun submit(newItems: List<Clone>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val title: TextView = v.findViewById(R.id.title)
            val subtitle: TextView = v.findViewById(R.id.subtitle)
            val launch: MaterialButton = v.findViewById(R.id.launch)
            val shortcut: MaterialButton = v.findViewById(R.id.shortcut)
            val delete: MaterialButton = v.findViewById(R.id.delete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_clone, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val clone = items[position]
            h.title.text = clone.displayName
            h.subtitle.text = clone.packageName
            h.icon.setImageDrawable(
                runCatching { packageManager.getApplicationIcon(clone.packageName) }
                    .getOrElse { getDrawable(R.mipmap.ic_launcher) }
            )
            h.itemView.setOnClickListener { launch(clone) }
            h.itemView.setOnLongClickListener { rename(clone); true }
            h.launch.setOnClickListener { launch(clone) }
            h.shortcut.setOnClickListener { addShortcut(clone) }
            h.delete.setOnClickListener { confirmDelete(clone) }
        }
    }
}
