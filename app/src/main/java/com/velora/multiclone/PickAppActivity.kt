package com.velora.multiclone

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.AppPicker
import com.velora.multiclone.core.AppSearch
import com.velora.multiclone.core.CountInput
import com.velora.multiclone.core.PersianDigits

/**
 * «انتخاب برنامه» — 0.2.14 redesign (owner chose mockup A «فهرست طلایی شیشه‌ای», production
 * polish): gold title and a list ⇄ grid toggle (choice saved), subtitle, rounded gold search, filter
 * chips همه / پیام‌رسان / شبکه اجتماعی / سیستمی, then «★ مورد علاقه» and «همه‌ی برنامه‌ها» with
 * Persian counts. Each app shows its own launcher icon (loaded off the main thread, cached, faded
 * in over a shimmer), its name and «آماده‌ی کپی» / «کپی فعال دارد», «N نسخه» and an animated ☆.
 * Package names are not shown (owner). Skeleton rows while the apps are read; illustrated empty /
 * no-result states. Edge-to-edge. Rules: [AppPicker] (clonecore, unit-tested). Tapping an app asks
 * how many copies to add (unchanged).
 */
class PickAppActivity : AppCompatActivity() {
    data class AppRow(val pkg: String, val label: String, val info: ApplicationInfo, val isGame: Boolean, val isSystem: Boolean, val kind: AppPicker.Kind)

    /** What the list draws: section headers, apps (row or tile by [mode]) and skeleton rows. */
    sealed class PickItem {
        data class Header(val section: AppPicker.Section, val count: Int) : PickItem()
        data class AppItem(val app: AppPicker.App) : PickItem()
        data class Skeleton(val n: Int) : PickItem()
        /** 0.2.20: «در حال بارگذاری برنامه‌ها…» line above the skeleton rows. */
        object Loading : PickItem()
    }

    companion object {
        private const val PREFS = "multiclone_settings"
        private const val KEY_LAYOUT = "picker_layout"
        private const val TYPE_HEADER = 0
        private const val TYPE_ROW = 1
        private const val TYPE_TILE = 2
        private const val TYPE_SKELETON = 3
        private const val PAYLOAD_FAV = "fav"
        /** Debug builds only: keep the loading state for the smoke's screenshot (ScreenSmokeActivity pickloading). */
        const val EXTRA_SMOKE_HOLD_LOADING = "smoke_hold_loading"
    }

    private val adapter = AppAdapter()
    private var all: List<AppRow> = emptyList()
    private var rowsByPkg: Map<String, AppRow> = emptyMap()
    private var copies: Map<String, Int> = emptyMap()
    private var loadingApps = true
    // 0.2.20: the engine may still be restarting (e.g. right after an update); see AppPicker.state
    private var engine = AppPicker.EngineWait.WAITING
    private var loadAttempt = 0
    private var engineAttempt = 0
    private var emptyReported = false
    private var chip = AppPicker.Chip.ALL
    private var mode = AppPicker.LayoutMode.LIST
    private lateinit var list: RecyclerView
    private lateinit var grid: GridLayoutManager
    private lateinit var empty: View
    private lateinit var emptyArt: ImageView
    private lateinit var emptyTitle: TextView
    private lateinit var emptyText: TextView
    private lateinit var search: EditText
    private lateinit var toggle: ImageButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_pick)
        mode = AppPicker.decodeLayout(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAYOUT, null))

        findViewById<View>(R.id.pick_glow).background = RadialGlowDrawable(Color.argb(70, 201, 163, 90))
        findViewById<TextView>(R.id.pick_title).let { HzGold.goldText(it) }
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        empty = findViewById(R.id.empty)
        emptyArt = findViewById(R.id.empty_art)
        emptyTitle = findViewById(R.id.empty_title)
        emptyText = findViewById(R.id.empty_text)
        search = findViewById(R.id.search)
        toggle = findViewById(R.id.layout_toggle)
        list = findViewById(R.id.list)

        grid = GridLayoutManager(this, columns())
        grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val item = adapter.currentList.getOrNull(position) ?: return grid.spanCount
                return if (mode == AppPicker.LayoutMode.LIST || item !is PickItem.AppItem) grid.spanCount else 1
            }
        }
        list.layoutManager = grid
        list.adapter = adapter
        list.setHasFixedSize(true)
        (list.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.apply {
            moveDuration = 220; changeDuration = 160; addDuration = 180; removeDuration = 140
        }
        bindToggle()
        toggle.setOnClickListener { switchLayout() }
        buildChips()
        applyInsets()

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { applyFilter() }
        })
        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_SMOKE_HOLD_LOADING, false)) {
            applyFilter()
            return
        }
        loadApps()
        loadCopies()
    }

    private fun columns(): Int {
        val cfg = resources.configuration
        return AppPicker.columnsFor(mode, cfg.screenWidthDp, cfg.fontScale)
    }

    /** Edge-to-edge: header under the status bar, list above the navigation bar / keyboard. */
    private fun applyInsets() {
        val header = findViewById<View>(R.id.pick_header)
        val root = findViewById<View>(R.id.pick_root)
        val listBottom = list.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            header.updatePadding(top = bars.top)
            root.updatePadding(left = bars.left, right = bars.right)
            list.updatePadding(bottom = listBottom + maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private fun buildChips() {
        val group = findViewById<ChipGroup>(R.id.chips)
        val labels = mapOf(
            AppPicker.Chip.ALL to R.string.pick_chip_all,
            AppPicker.Chip.MESSENGER to R.string.pick_chip_messenger,
            AppPicker.Chip.SOCIAL to R.string.pick_chip_social,
            AppPicker.Chip.SYSTEM to R.string.pick_chip_system,
        )
        for (c in AppPicker.Chip.values()) {
            val view = (layoutInflater.inflate(R.layout.item_chip, group, false) as Chip).apply {
                text = getString(labels.getValue(c))
                id = View.generateViewId()
                tag = c
                isChecked = c == chip
            }
            group.addView(view)
        }
        group.setOnCheckedStateChangeListener { g, ids ->
            val picked = ids.firstOrNull()?.let { g.findViewById<View>(it)?.tag as? AppPicker.Chip } ?: AppPicker.Chip.ALL
            if (picked != chip) { chip = picked; applyFilter(scrollTop = true) }
        }
    }

    private fun bindToggle() {
        val toGrid = mode == AppPicker.LayoutMode.LIST
        toggle.setImageResource(if (toGrid) R.drawable.hz_ic_grid else R.drawable.hz_ic_list)
        toggle.contentDescription = getString(if (toGrid) R.string.pick_layout_to_grid else R.string.pick_layout_to_list)
    }

    /** List ⇄ grid: the list fades out, changes layout and fades back in; the choice is saved. */
    private fun switchLayout() {
        toggle.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        // half a turn: both icons look the same upside down, so the icon never rests sideways
        toggle.animate().rotationBy(180f).setDuration(240).start()
        list.animate().alpha(0f).scaleX(0.98f).scaleY(0.98f).setDuration(120).withEndAction {
            mode = AppPicker.toggle(mode)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_LAYOUT, AppPicker.encodeLayout(mode)).apply()
            bindToggle()
            val first = grid.findFirstVisibleItemPosition()
            grid.spanCount = columns()
            adapter.notifyDataSetChanged()
            if (first > 0) grid.scrollToPositionWithOffset(first, 0)
            list.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
        }.start()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        grid.spanCount = columns()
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
                            it,
                            isGame(it),
                            (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                            AppPicker.categoryOf(it.packageName, it.category),
                        )
                    }
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // 0.2.20: nothing found (or the read failed) -> stay on «در حال بارگذاری…» and read again
                loadAttempt++
                val retry = AppPicker.retryDelayMs(loadAttempt, rows.size)
                if (retry != null) {
                    list.postDelayed({ if (!isFinishing && !isDestroyed) loadApps() }, retry)
                    return@runOnUiThread
                }
                all = rows
                rowsByPkg = rows.associateBy { it.pkg }
                loadingApps = false
                val shown = applyFilter()
                // icons of the first screenful, in the order they will be shown
                val first = shown.mapNotNull { (it as? PickItem.AppItem)?.app?.pkg?.let(rowsByPkg::get)?.info }
                AppIcons.prefetch(this, first)
            }
        }.start()
    }

    /** «N نسخه» badges: how many copies each app has (engine list; no badge if it cannot be read). */
    private fun loadCopies() {
        Engine.read({ Engine.listClones(applicationContext).map { it.packageName } }) { result ->
            if (isFinishing || isDestroyed) return@read
            copies = AppPicker.copiesByPackage(result.getOrDefault(emptyList()))
            // 0.2.20: the engine's first answer; if no apps were found while it was restarting, read them again
            engineAttempt++
            engine = AppPicker.engineAfter(engineAttempt, result.isSuccess)
            when {
                engine == AppPicker.EngineWait.WAITING -> list.postDelayed({ if (!isFinishing && !isDestroyed) loadCopies() }, 1500)
                engine == AppPicker.EngineWait.READY && AppPicker.reloadOnEngineReady(all.size, loadingApps) -> {
                    loadAttempt = 0
                    loadApps()
                    return@read
                }
            }
            applyFilter()
        }
    }

    @Suppress("DEPRECATION")
    private fun isGame(ai: ApplicationInfo): Boolean =
        ai.category == ApplicationInfo.CATEGORY_GAME || (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0

    private fun applyFilter(scrollTop: Boolean = false): List<PickItem> {
        val query = search.text?.toString().orEmpty()
        val favs = FavoriteStore.all(this)
        val apps = all.map { AppPicker.App(it.pkg, it.label, it.isSystem, it.isGame, copies[it.pkg] ?: 0, it.pkg in favs, it.kind) }
        val items = AppPicker.build(apps, query, chip)
        val state = AppPicker.state(loadingApps, engine, apps, items)
        val shown: List<PickItem> = when (state) {
            AppPicker.State.LOADING -> listOf<PickItem>(PickItem.Loading) + (0 until 8).map { PickItem.Skeleton(it) }
            AppPicker.State.LIST -> items.map {
                when (it) {
                    is AppPicker.Item.Header -> PickItem.Header(it.section, it.count)
                    is AppPicker.Item.Row -> PickItem.AppItem(it.app)
                }
            }
            else -> emptyList()
        }
        adapter.submitList(shown) { if (scrollTop) list.scrollToPosition(0) }
        when (state) {
            AppPicker.State.LOADING, AppPicker.State.LIST -> hideEmpty()
            AppPicker.State.NO_APPS -> {
                // 0.2.20: empty although the engine answered: reported automatically (non-fatal), once
                if (engine == AppPicker.EngineWait.READY && !emptyReported) {
                    emptyReported = true
                    NonFatal.report(this, com.velora.multiclone.core.ProblemReports.Event.PICKER_EMPTY,
                        "app picker empty after the engine answered\nreads=$loadAttempt engineReads=$engineAttempt sdk=${android.os.Build.VERSION.SDK_INT}")
                }
                showEmpty(R.drawable.hz_ill_apps, getString(R.string.pick_no_apps_title), getString(R.string.pick_no_apps))
            }
            AppPicker.State.NO_RESULTS -> if (query.isBlank()) {
                showEmpty(R.drawable.hz_ill_apps, getString(R.string.pick_empty_chip_title), getString(R.string.pick_empty_chip))
            } else {
                showEmpty(R.drawable.hz_ill_search, getString(R.string.pick_no_results_title),
                    getString(R.string.pick_no_results, query.trim()) + "\n" + getString(R.string.pick_no_results_hint))
            }
        }
        return shown
    }

    private fun hideEmpty() {
        if (empty.visibility != View.GONE) empty.animate().alpha(0f).setDuration(120).withEndAction { empty.visibility = View.GONE }.start()
    }

    private fun showEmpty(art: Int, title: String, message: String) {
        emptyArt.setImageResource(art)
        emptyTitle.text = title
        emptyText.text = message
        if (empty.visibility != View.VISIBLE) {
            empty.alpha = 0f; empty.translationY = HzGold.dp(8f)
            empty.visibility = View.VISIBLE
            empty.animate().alpha(1f).translationY(0f).setDuration(220).start()
        }
        findViewById<AppBarLayout>(R.id.pick_appbar).setExpanded(true, true)
    }

    private fun toggleFavorite(row: AppRow) {
        val on = FavoriteStore.toggle(applicationContext, row.pkg)
        // the star animates and the app moves between the sections; TalkBack hears it
        list.announceForAccessibility(getString(if (on) R.string.favorite_done else R.string.unfavorite_done, row.label))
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

    private inner class AppAdapter : ListAdapter<PickItem, RecyclerView.ViewHolder>(Diff) {
        inner class AppHolder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ShapeableImageView = v.findViewById(R.id.icon)
            val title: TextView = v.findViewById(R.id.title)
            val subtitle: TextView? = v.findViewById(R.id.subtitle)
            val dot: View? = v.findViewById(R.id.status_dot)
            val cloned: TextView = v.findViewById(R.id.cloned)
            val star: ImageButton = v.findViewById(R.id.star)
            init {
                v.background = HzUi.glassCard(20f)
                v.foreground = HzUi.goldRipple(20f)
                cloned.background = HzUi.badge()
                dot?.background = dot?.background?.mutate()
            }
        }

        inner class HeaderHolder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: View = v.findViewById(R.id.header_icon)
            val title: TextView = v.findViewById(R.id.header_title)
            val count: TextView = v.findViewById(R.id.header_count)
        }

        inner class SkeletonHolder(v: View) : RecyclerView.ViewHolder(v) {
            init {
                v.background = HzUi.glassCard(20f)
                v.alpha = 0.7f
                v.findViewById<View>(R.id.sk_icon).background = ShimmerDrawable(12f)
                v.findViewById<View>(R.id.sk_line1).background = ShimmerDrawable(6f)
                v.findViewById<View>(R.id.sk_line2).background = ShimmerDrawable(5f)
            }
        }

        override fun getItemViewType(position: Int) = when (getItem(position)) {
            is PickItem.Header, PickItem.Loading -> TYPE_HEADER
            is PickItem.Skeleton -> TYPE_SKELETON
            is PickItem.AppItem -> if (mode == AppPicker.LayoutMode.GRID) TYPE_TILE else TYPE_ROW
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.item_app_header, parent, false))
                TYPE_SKELETON -> SkeletonHolder(inflater.inflate(R.layout.item_app_skeleton, parent, false))
                TYPE_TILE -> AppHolder(inflater.inflate(R.layout.item_app_tile, parent, false))
                else -> AppHolder(inflater.inflate(R.layout.item_app, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            val item = getItem(position)
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_FAV } && holder is AppHolder && item is PickItem.AppItem) {
                bindStar(holder, item.app, animate = true)
                return
            }
            onBindViewHolder(holder, position)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is PickItem.Header -> {
                    val h = holder as HeaderHolder
                    val fav = item.section == AppPicker.Section.FAVORITES
                    h.icon.visibility = if (fav) View.VISIBLE else View.GONE
                    h.title.setText(if (fav) R.string.pick_section_favorites else R.string.pick_section_all)
                    h.count.text = PersianDigits.toPersian(item.count)
                }
                PickItem.Loading -> {
                    val h = holder as HeaderHolder
                    h.icon.visibility = View.GONE
                    h.title.setText(R.string.pick_loading_apps)
                    h.count.text = ""
                }
                is PickItem.Skeleton -> Unit
                is PickItem.AppItem -> bindApp(holder as AppHolder, item.app)
            }
        }

        private fun bindApp(h: AppHolder, app: AppPicker.App) {
            val row = rowsByPkg[app.pkg] ?: return
            h.title.text = app.label
            val status = AppPicker.status(app)
            val statusText = getString(if (status == AppPicker.Status.HAS_COPY) R.string.pick_status_has_copy else R.string.pick_status_ready)
            h.subtitle?.text = statusText
            h.subtitle?.setTextColor(getColor(if (status == AppPicker.Status.HAS_COPY) R.color.hz_gold_light else R.color.hz_text_secondary))
            h.dot?.background?.setTint(if (status == AppPicker.Status.HAS_COPY) HzGold.GREEN else Color.argb(110, 255, 255, 255))
            if (app.copies > 0) {
                h.cloned.text = getString(R.string.pick_cloned, PersianDigits.toPersian(app.copies))
                h.cloned.visibility = View.VISIBLE
            } else {
                h.cloned.visibility = View.GONE
            }
            h.itemView.contentDescription = getString(R.string.pick_row_desc, app.label, statusText)
            bindStar(h, app, animate = false)
            bindIcon(h.icon, row)
            h.itemView.setOnClickListener { askCount(row) }
            h.itemView.setOnLongClickListener { it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); toggleFavorite(row); true }
        }

        private fun bindStar(h: AppHolder, app: AppPicker.App, animate: Boolean) {
            h.star.setImageResource(if (app.favorite) R.drawable.hz_ic_star else R.drawable.hz_ic_star_outline)
            h.star.alpha = if (app.favorite) 1f else 0.7f
            h.star.contentDescription = getString(if (app.favorite) R.string.favorite_remove else R.string.favorite_off)
            h.star.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                rowsByPkg[app.pkg]?.let(::toggleFavorite)
            }
            if (animate) {
                h.star.animate().cancel()
                h.star.scaleX = 0.5f; h.star.scaleY = 0.5f
                h.star.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(320).start()
            }
        }

        /** The app's own icon: cached = at once; otherwise a shimmer, then a 200 ms fade-in. */
        private fun bindIcon(view: ShapeableImageView, row: AppRow) {
            view.tag = row.pkg
            view.animate().cancel()
            val cached = AppIcons.cached(row.pkg)
            if (cached != null) { view.setImageBitmap(cached); view.alpha = 1f; return }
            view.setImageDrawable(ShimmerDrawable(14f))
            view.alpha = 1f
            AppIcons.load(this@PickAppActivity, row.info) { bmp: Bitmap? ->
                if (view.tag != row.pkg) return@load
                if (bmp != null) view.setImageBitmap(bmp) else view.setImageDrawable(packageManager.defaultActivityIcon)
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(200).start()
            }
        }
    }

    private object Diff : DiffUtil.ItemCallback<PickItem>() {
        override fun areItemsTheSame(a: PickItem, b: PickItem): Boolean = when {
            a is PickItem.Header && b is PickItem.Header -> a.section == b.section
            a is PickItem.AppItem && b is PickItem.AppItem -> a.app.pkg == b.app.pkg
            a is PickItem.Skeleton && b is PickItem.Skeleton -> a.n == b.n
            a === PickItem.Loading && b === PickItem.Loading -> true
            else -> false
        }

        override fun areContentsTheSame(a: PickItem, b: PickItem): Boolean = a == b

        override fun getChangePayload(a: PickItem, b: PickItem): Any? =
            if (a is PickItem.AppItem && b is PickItem.AppItem && a.app.copy(favorite = b.app.favorite) == b.app) PAYLOAD_FAV else null
    }
}
