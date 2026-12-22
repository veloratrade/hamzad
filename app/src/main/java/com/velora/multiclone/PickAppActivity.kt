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
import android.widget.ImageButton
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
import com.velora.multiclone.core.AppPicker
import com.velora.multiclone.core.AppSearch
import com.velora.multiclone.core.CountInput
import com.velora.multiclone.core.PersianDigits

/**
 * 0.2.13 «انتخاب برنامه» (owner: «انتخاب برنامه‌ها حرفه‌ای نیست»): the phone's apps in sections —
 * «مورد علاقه» (starred), «برنامه‌ها» (user apps), «برنامه‌های سیستمی» — each in Persian alphabet
 * order, filtered by the search box, with the real icon, «N نسخه» on apps that already have copies
 * and a ☆ to star an app. Loading, «no apps» and «nothing matches» are shown as such. Rules:
 * [AppPicker] (clonecore, unit-tested). Tapping an app asks how many copies to add (unchanged).
 */
class PickAppActivity : AppCompatActivity() {
    data class AppRow(val pkg: String, val label: String, val icon: Drawable?, val isGame: Boolean, val isSystem: Boolean)

    private val adapter = AppAdapter()
    private var all: List<AppRow> = emptyList()
    private var copies: Map<String, Int> = emptyMap()
    private var loadingApps = true
    private lateinit var loading: View
    private lateinit var empty: TextView
    private lateinit var search: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_pick)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        loading = findViewById(R.id.loading)
        empty = findViewById(R.id.empty)
        search = findViewById(R.id.search)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = applyFilter()
        })
        loadApps()
        loadCopies()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    private fun loadApps() {
        loadingApps = true
        applyFilter()
        Thread {
            val pm = packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val rows = runCatching {
                pm.queryIntentActivities(launcher, 0)
                    .map { it.activityInfo.applicationInfo }
                    .distinctBy { it.packageName }
                    .filter { AppSearch.isCloneable(it.packageName, packageName) }
                    .map {
                        AppRow(
                            it.packageName,
                            pm.getApplicationLabel(it).toString(),
                            runCatching { pm.getApplicationIcon(it) }.getOrNull(),
                            isGame(it),
                            (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                        )
                    }
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                all = rows
                loadingApps = false
                applyFilter()
            }
        }.start()
    }

    /** «N نسخه» badges: how many copies each app has (engine list; no badge if it cannot be read). */
    private fun loadCopies() {
        Engine.read({ Engine.listClones(applicationContext).map { it.packageName } }) { result ->
            if (isFinishing || isDestroyed) return@read
            copies = AppPicker.copiesByPackage(result.getOrDefault(emptyList()))
            applyFilter()
        }
    }

    @Suppress("DEPRECATION")
    private fun isGame(ai: ApplicationInfo): Boolean =
        ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0

    private fun applyFilter() {
        val query = search.text?.toString().orEmpty()
        val favs = FavoriteStore.all(this)
        val byPkg = all.associateBy { it.pkg }
        val apps = all.map { AppPicker.App(it.pkg, it.label, it.isSystem, it.isGame, copies[it.pkg] ?: 0, it.pkg in favs) }
        val items = AppPicker.build(apps, query)
        adapter.submit(items, byPkg)
        when (AppPicker.state(loadingApps, apps, items)) {
            AppPicker.State.LOADING -> { loading.visibility = View.VISIBLE; empty.visibility = View.GONE }
            AppPicker.State.NO_APPS -> showEmpty(getString(R.string.pick_no_apps))
            AppPicker.State.NO_RESULTS -> showEmpty(getString(R.string.pick_no_results, query.trim()))
            AppPicker.State.LIST -> { loading.visibility = View.GONE; empty.visibility = View.GONE }
        }
    }

    private fun showEmpty(message: String) {
        loading.visibility = View.GONE
        empty.text = message
        empty.visibility = View.VISIBLE
    }

    private fun toggleFavorite(row: AppRow) {
        val on = FavoriteStore.toggle(applicationContext, row.pkg)
        Toast.makeText(this, getString(if (on) R.string.favorite_done else R.string.unfavorite_done, row.label), Toast.LENGTH_SHORT).show()
        applyFilter()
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

    private inner class AppAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<AppPicker.Item> = emptyList()
        private var rows: Map<String, AppRow> = emptyMap()

        fun submit(newItems: List<AppPicker.Item>, byPkg: Map<String, AppRow>) {
            items = newItems
            rows = byPkg
            notifyDataSetChanged()
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val title: TextView = v.findViewById(R.id.title)
            val subtitle: TextView = v.findViewById(R.id.subtitle)
            val cloned: TextView = v.findViewById(R.id.cloned)
            val star: ImageButton = v.findViewById(R.id.star)
        }

        inner class HeaderHolder(v: View) : RecyclerView.ViewHolder(v) {
            val text: TextView = v as TextView
        }

        override fun getItemViewType(position: Int) = if (items[position] is AppPicker.Item.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) HeaderHolder(inflater.inflate(R.layout.item_app_header, parent, false))
            else Holder(inflater.inflate(R.layout.item_app, parent, false))
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is AppPicker.Item.Header -> {
                    val title = getString(
                        when (item.section) {
                            AppPicker.Section.FAVORITES -> R.string.pick_section_favorites
                            AppPicker.Section.APPS -> R.string.pick_section_apps
                            AppPicker.Section.SYSTEM -> R.string.pick_section_system
                        }
                    )
                    (holder as HeaderHolder).text.text = "$title · ${PersianDigits.toPersian(item.count)}"
                }
                is AppPicker.Item.Row -> {
                    val h = holder as Holder
                    val app = item.app
                    val row = rows[app.pkg] ?: return
                    h.title.text = app.label
                    val kind = when {
                        app.game -> getString(R.string.pick_game_tag) + " · "
                        app.system -> getString(R.string.pick_system_tag) + " · "
                        else -> ""
                    }
                    h.subtitle.text = kind + app.pkg
                    h.icon.setImageDrawable(row.icon ?: getDrawable(R.mipmap.ic_launcher))
                    if (app.copies > 0) {
                        h.cloned.text = getString(R.string.pick_cloned, PersianDigits.toPersian(app.copies))
                        h.cloned.visibility = View.VISIBLE
                    } else {
                        h.cloned.visibility = View.GONE
                    }
                    h.star.setImageResource(if (app.favorite) R.drawable.hz_ic_star else R.drawable.hz_ic_star_outline)
                    h.star.contentDescription = getString(if (app.favorite) R.string.favorite_remove else R.string.favorite_off)
                    h.star.setOnClickListener { toggleFavorite(row) }
                    h.itemView.setOnClickListener { askCount(row) }
                    h.itemView.setOnLongClickListener { toggleFavorite(row); true }
                }
            }
        }
    }
}
