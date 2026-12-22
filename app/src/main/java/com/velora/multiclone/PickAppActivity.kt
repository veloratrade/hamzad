package com.velora.multiclone

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.AppSearch
import com.velora.multiclone.core.CountInput
import com.velora.multiclone.core.PersianDigits

/** Lists the phone's apps; tapping one asks how many copies to add. */
class PickAppActivity : AppCompatActivity() {
    data class AppRow(val pkg: String, val label: String, val icon: Drawable?, val isGame: Boolean)

    private val adapter = AppAdapter()
    private var all: List<AppRow> = emptyList()
    private lateinit var loading: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_pick)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        loading = findViewById(R.id.loading)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = applyFilter(s?.toString().orEmpty())
        })
        loadApps()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    private fun loadApps() {
        loading.visibility = View.VISIBLE
        Thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val rows = pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
                .filter { AppSearch.isCloneable(it.packageName, packageName) }
                .map {
                    AppRow(
                        it.packageName,
                        pm.getApplicationLabel(it).toString(),
                        runCatching { pm.getApplicationIcon(it) }.getOrNull(),
                        isGame(it),
                    )
                }
                // Games first, then by name.
                .sortedWith(compareBy<AppRow>({ !it.isGame }, { it.label.lowercase() }))
            runOnUiThread {
                all = rows
                loading.visibility = View.GONE
                applyFilter(findViewById<EditText>(R.id.search).text?.toString().orEmpty())
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun isGame(ai: ApplicationInfo): Boolean =
        ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0

    private fun applyFilter(query: String) {
        adapter.submit(all.filter { AppSearch.matches(it.label, it.pkg, query) })
    }

    private fun askCount(row: AppRow) {
        val view = layoutInflater.inflate(R.layout.dialog_count, null)
        val layout = view.findViewById<TextInputLayout>(R.id.count_layout)
        val field = view.findViewById<EditText>(R.id.count)
        field.setText(PersianDigits.toPersian(1))
        fun current() = (CountInput.parse(field.text?.toString()) as? CountInput.Result.Ok)?.count ?: 1
        view.findViewById<MaterialButton>(R.id.minus).setOnClickListener {
            field.setText(PersianDigits.toPersian(CountInput.step(current(), -1)))
        }
        view.findViewById<MaterialButton>(R.id.plus).setOnClickListener {
            field.setText(PersianDigits.toPersian(CountInput.step(current(), +1)))
        }
        view.findViewById<TextView>(R.id.hint).text =
            getString(R.string.count_hint, PersianDigits.toPersian(CountInput.MAX_PER_ADD))
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.count_title, row.label))
            .setView(view)
            .setPositiveButton(R.string.add, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val r = CountInput.parse(field.text?.toString())) {
                    is CountInput.Result.Ok -> {
                        dialog.dismiss(); addClones(row, r.count)
                    }
                    is CountInput.Result.Error -> layout.error = CountInput.message(r.reason)
                }
            }
        }
        dialog.show()
    }

    private fun addClones(row: AppRow, count: Int) {
        val progress = AlertDialog.Builder(this)
            .setTitle(R.string.adding_title)
            .setMessage(getString(R.string.adding_message, PersianDigits.toPersian(count), row.label))
            .setCancelable(false)
            .show()
        progress.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val app = applicationContext
        Engine.run({ Engine.addClones(app, row.pkg, count) }) { result ->
            // Adding can take a while; the user may have left or rotated the screen meanwhile.
            runCatching { progress.dismiss() }
            val report = result.getOrNull()
            if (report == null) {
                EventStore.add(app, AppEvent.Kind.ERROR, app.getString(R.string.event_add_failed, row.label))
                Toast.makeText(app, app.getString(R.string.engine_error, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
                return@run
            }
            if (report.created.isNotEmpty()) {
                runCatching { com.velora.multiclone.backup.BackupWorker.afterAdd(app, report.created.size) }
                EventStore.add(app, AppEvent.Kind.CREATED, app.getString(R.string.event_created, PersianDigits.toPersian(report.created.size), row.label))
            }
            if (report.failed.isNotEmpty()) {
                EventStore.add(app, AppEvent.Kind.ERROR, app.getString(R.string.event_add_partial, PersianDigits.toPersian(report.failed.size), row.label))
            }
            if (isFinishing || isDestroyed) {
                Toast.makeText(app, report.message(), Toast.LENGTH_LONG).show()
                return@run
            }
            AlertDialog.Builder(this)
                .setTitle(if (report.allOk) R.string.added_title else R.string.added_partial_title)
                .setMessage(report.message())
                .setPositiveButton(R.string.ok) { _, _ -> if (report.created.isNotEmpty()) finish() }
                .setOnCancelListener { if (report.created.isNotEmpty()) finish() }
                .show()
                .window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
    }

    private inner class AppAdapter : RecyclerView.Adapter<AppAdapter.Holder>() {
        private var items: List<AppRow> = emptyList()

        fun submit(newItems: List<AppRow>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val title: TextView = v.findViewById(R.id.title)
            val subtitle: TextView = v.findViewById(R.id.subtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val row = items[position]
            h.title.text = row.label
            h.subtitle.text = if (row.isGame) getString(R.string.game_tag, row.pkg) else row.pkg
            h.icon.setImageDrawable(row.icon)
            h.itemView.setOnClickListener { askCount(row) }
        }
    }
}
