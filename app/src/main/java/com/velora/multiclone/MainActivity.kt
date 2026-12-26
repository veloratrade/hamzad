package com.velora.multiclone

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.ErrorReport
import com.velora.multiclone.core.HomeRules

/**
 * Home screen (0.2.8, design/mockups/hamzad-home-v2.png). Everything on it is real:
 * - stats: launchable apps that can be copied, number of copies, storage used by all copies;
 * - «ساخت کلون جدید» = pick an app; «کلون‌های من» = up to four copies, «مشاهده همه» = all;
 * - card: «اجرا», «مدیریت» (copy detail), ⋮ («تغییر نام» / «میانبر» / «حذف»), long-press = rename;
 * - 0.2.23: long-press + drag reorders the grid (saved), a copy dropped on another makes a folder;
 *   long-press without moving opens the copy's sheet; folders open as a sheet;
 * - tools: تنظیمات پیشرفته, آمار و گزارش‌ها, پاکسازی و مدیریت فضا, امنیت و حریم خصوصی;
 * - bottom bar: اعلان‌ها (in-app events, unread badge), خانه, پروفایل (= درباره); crown = درباره;
 * - ☰ = drawer with the same destinations.
 * A list that could not be read shows the error + «تلاش دوباره» + «گزارش خطا», never "no copies".
 */
class MainActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var loading: View
    private lateinit var listError: View
    private lateinit var drawer: DrawerLayout
    private lateinit var statInstalled: TextView
    private lateinit var statCopies: TextView
    private lateinit var statStorage: TextView
    private lateinit var badge: TextView
    private lateinit var seeAll: View
    // 0.2.23 «مدیریت کلون‌ها»: the grid keeps the user's order and folders (HomeGrid.kt)
    private val adapter by lazy { HomeGridAdapter(this, changed = { refresh() }, busy = { loading.visibility = View.VISIBLE }) }
    private var refreshGen = 0
    private var asking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        window.setBackgroundDrawable(HomeBackdropDrawable(resources))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        setContentView(R.layout.activity_main)
        // 0.2.9 final: «بازگردانی کامل حساب» on for every existing copy, once (flag files only)
        Thread({ runCatching { com.velora.multiclone.backup.BackupService.migrateFullRestoreDefault(applicationContext) } }, "hamzad-fr-default").start()
        if (savedInstanceState == null) offerBackupSignInOnce()
        // 0.2.22 «پشتیبان رمزدار»: first start after a reinstall with a backup found -> offer to restore
        if (savedInstanceState == null) runCatching { com.velora.multiclone.backup.SafeRestoreOffer.maybeOffer(this) }
            .onFailure { CrashLog.record("safe restore offer", it) }
        drawer = findViewById(R.id.main_root)
        // DrawerLayout paints the status bar itself (theme colour); the mockup shows the art there.
        drawer.setStatusBarBackgroundColor(Color.TRANSPARENT)
        drawer.setScrimColor(Color.argb(170, 0, 0, 0))
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        loading = findViewById(R.id.loading)
        listError = findViewById(R.id.list_error)
        statInstalled = findViewById(R.id.stat_installed)
        statCopies = findViewById(R.id.stat_copies)
        statStorage = findViewById(R.id.stat_storage)
        badge = findViewById(R.id.nav_badge)
        seeAll = findViewById(R.id.see_all)

        list.layoutManager = GridLayoutManager(this, 2)
        list.adapter = adapter
        list.isNestedScrollingEnabled = false
        // long-press + drag: move a card anywhere, or onto another to make a folder (0.2.23)
        HomeDrag(adapter, findViewById(R.id.home_scroll)).attach(list)

        styleViews()

        findViewById<View>(R.id.list_retry).setOnClickListener { refresh() }
        findViewById<View>(R.id.list_report).setOnClickListener { ReportDialog.open(this) }
        findViewById<View>(R.id.add).setOnClickListener { startActivity(Intent(this, PickAppActivity::class.java)) }
        seeAll.setOnClickListener { open(CopiesActivity::class.java) }
        findViewById<View>(R.id.menu).setOnClickListener { drawer.openDrawer(Gravity.LEFT) }
        findViewById<View>(R.id.crown).setOnClickListener { open(AboutActivity::class.java) }
        findViewById<View>(R.id.tool_settings).setOnClickListener { open(AdvancedSettingsActivity::class.java) }
        findViewById<View>(R.id.tool_stats).setOnClickListener { open(StatsActivity::class.java) }
        findViewById<View>(R.id.tool_cleanup).setOnClickListener { open(CleanupActivity::class.java) }
        findViewById<View>(R.id.tool_security).setOnClickListener { open(SecurityActivity::class.java) }
        findViewById<View>(R.id.nav_notifications).setOnClickListener { open(NotificationsActivity::class.java) }
        findViewById<View>(R.id.nav_profile).setOnClickListener { open(AboutActivity::class.java) }
        findViewById<View>(R.id.nav_home).setOnClickListener {
            findViewById<androidx.core.widget.NestedScrollView>(R.id.home_scroll).smoothScrollTo(0, 0)
        }
        buildDrawer()
        if (intent?.getBooleanExtra(EXTRA_OPEN_DRAWER, false) == true) drawer.post { drawer.openDrawer(Gravity.LEFT, false) }
        scrollToCopiesIfAsked(intent)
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

    private fun styleViews() {
        HzGold.goldText(findViewById(R.id.title))
        findViewById<View>(R.id.stats).background = GoldEdgeDrawable(radiusDp = 22f, strokeDp = 1.3f)
        findViewById<View>(R.id.tools).background = GoldEdgeDrawable(radiusDp = 22f, strokeDp = 1.3f)
        findViewById<View>(R.id.add).background = GoldPillDrawable()
        findViewById<View>(R.id.add_plus).background = GoldRingDrawable()
        findViewById<View>(R.id.crown).background = GoldRingDrawable(ringDp = 2f)
        findViewById<View>(R.id.see_all_circle).background = GoldRingDrawable(ringDp = 1.5f)
        findViewById<View>(R.id.bottom_nav).background = NavBarDrawable()
        findViewById<View>(R.id.list_retry).background = GoldPillDrawable()
        findViewById<View>(R.id.my_copies_line).background = GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(HzGold.LIGHT, HzGold.DEEP, Color.TRANSPARENT)
        )
        badge.background = GradientDrawable().apply { cornerRadius = HzGold.dp(10f); setColor(Color.parseColor("#FFE5383B")) }
        // the green «فعال» dot uses bg_dot tinted by the card; the title's glow
        findViewById<TextView>(R.id.title).setShadowLayer(HzGold.dp(10f), 0f, 0f, Color.argb(120, 240, 190, 80))
    }

    private fun buildDrawer() {
        val box = findViewById<LinearLayout>(R.id.drawer_items)
        HzGold.goldText(findViewById(R.id.drawer_title))
        fun item(icon: Int, label: Int, action: () -> Unit) {
            val row = layoutInflater.inflate(R.layout.item_drawer, box, false)
            row.findViewById<ImageView>(R.id.drawer_icon).setImageResource(icon)
            row.findViewById<TextView>(R.id.drawer_label).setText(label)
            row.setOnClickListener { drawer.closeDrawers(); action() }
            box.addView(row)
        }
        item(R.drawable.hz_ic_home, R.string.nav_home2) {}
        item(R.drawable.hz_ic_apps, R.string.my_copies) { open(CopiesActivity::class.java) }
        item(R.drawable.hz_ic_plus, R.string.cta_title) { startActivity(Intent(this, PickAppActivity::class.java)) }
        item(R.drawable.hz_ic_chart, R.string.stats_title) { open(StatsActivity::class.java) }
        item(R.drawable.hz_ic_broom, R.string.cleanup_title) { open(CleanupActivity::class.java) }
        item(R.drawable.hz_ic_shield, R.string.security_title) { open(SecurityActivity::class.java) }
        item(R.drawable.hz_ic_gear, R.string.settings_title) { open(AdvancedSettingsActivity::class.java) }
        item(R.drawable.hz_ic_bell, R.string.notifications_title) { open(NotificationsActivity::class.java) }
        item(R.drawable.hz_ic_bug, R.string.report) { ReportDialog.open(this) }
        item(R.drawable.hz_ic_info, R.string.about) { open(AboutActivity::class.java) }
    }

    private fun open(cls: Class<*>) = startActivity(Intent(this, cls))

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_DRAWER, false)) drawer.post { drawer.openDrawer(Gravity.LEFT, false) }
        scrollToCopiesIfAsked(intent)
    }

    /**
     * Debug builds only (emulator smoke «launchfg», 0.2.21): opens the home scrolled so the
     * «کلون‌های من» cards are on screen above the bottom bar (320x640 emulator: the first row sits
     * under it), so the smoke taps «اجرا» without a swipe gesture. Waits up to ~10 s for the cards.
     */
    private fun scrollToCopiesIfAsked(i: Intent?) {
        if (!BuildConfig.DEBUG || i?.getBooleanExtra(EXTRA_SCROLL_COPIES, false) != true) return
        val scroll = findViewById<androidx.core.widget.NestedScrollView>(R.id.home_scroll)
        var tries = 0
        fun attempt() {
            if (isFinishing || isDestroyed) return
            if ((adapter.itemCount == 0 || list.height == 0) && tries++ < 20) { list.postDelayed({ attempt() }, 500); return }
            val r = android.graphics.Rect()
            list.getDrawingRect(r)
            scroll.offsetDescendantRectToMyCoords(list, r)
            val y = (r.top - HzGold.dp(56f)).toInt().coerceAtLeast(0)
            scroll.scrollTo(0, y)
            android.util.Log.i("MultiCloneHome", "smoke: home scrolled to the copies (y=$y, cards=${adapter.itemCount})")
        }
        list.post { attempt() }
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
        if (AppLock.needed(this)) {
            drawer.visibility = View.INVISIBLE
            if (!asking) { asking = AppLock.ask(this); if (!asking) { AppLock.markUnlocked(); drawer.visibility = View.VISIBLE } }
            if (asking) return
        }
        drawer.visibility = View.VISIBLE
        refresh()
        bindBadge()
        // 0.2.21: an automatic restore after sign-in that did not finish (no network, app closed) goes on
        runCatching { com.velora.multiclone.backup.AutoRestore.resumeIfPending(this) }
            .onFailure { CrashLog.record("auto restore resume", it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == AppLock.REQUEST) {
            asking = false
            if (resultCode == RESULT_OK) AppLock.markUnlocked() else finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.isDrawerOpen(Gravity.LEFT)) drawer.closeDrawers() else super.onBackPressed()
    }

    private fun bindBadge() {
        val unread = EventStore.unread(this)
        val text = HomeRules.badge(unread)
        badge.visibility = if (text == null) View.GONE else View.VISIBLE
        badge.text = text ?: ""
        findViewById<View>(R.id.nav_notifications).contentDescription =
            if (text == null) getString(R.string.nav_notifications)
            else getString(R.string.nav_notifications) + "، " + getString(R.string.badge_unread, text)
    }

    private fun refresh() {
        val gen = ++refreshGen
        listError.visibility = View.GONE
        loadInstalledCount(gen)
        // 0.2.5/#4/#5: show the copies saved on disk at once (no engine server needed), then
        // replace them with the live list. A busy or restarting engine server no longer empties
        // the screen (phone, 0.2.4: copies vanished minutes after start). Same cards as the live list.
        var shownFromDisk = false
        if (adapter.itemCount == 0) loading.visibility = View.VISIBLE
        Thread({
            val disk = Engine.listClonesFromDisk(applicationContext)
            val gms = Engine.googleSlotsFromDisk()
            val infos = disk.map { CloneInfo(it, false, it.slot in gms) }
            runOnUiThread {
                if (gen != refreshGen || isFinishing || isDestroyed || infos.isEmpty()) return@runOnUiThread
                if (loading.visibility == View.VISIBLE || adapter.itemCount == 0) {
                    shownFromDisk = true
                    loading.visibility = View.GONE
                    empty.visibility = View.GONE
                    adapter.submit(HomeRules.homeCopies(CloneLook.ordered(infos)))
                    seeAll.visibility = View.VISIBLE
                    statCopies.text = HomeRules.count(infos.size)
                }
            }
        }, "multiclone-disk-list").start()
        Engine.read({ MissingApps.listed(applicationContext, Engine.listClones(applicationContext)) }) { result ->
            if (gen != refreshGen || isFinishing || isDestroyed) return@read
            loading.visibility = View.GONE
            val clones = result.getOrElse {
                if (shownFromDisk || adapter.itemCount > 0) {
                    // Keep the saved copies on screen; they can still be opened (launch
                    // recovers the engine server first).
                    empty.visibility = View.GONE
                    return@read
                }
                // The list could not be read: say so and offer a retry. Never show it as "no
                // copies" — they are still there (0.2.1 showed an empty list here).
                adapter.submit(emptyList())
                empty.visibility = View.GONE
                listError.visibility = View.VISIBLE
                statCopies.text = HomeRules.count(null)
                statStorage.text = HomeRules.storage(null)
                seeAll.visibility = View.INVISIBLE
                if (!listErrorLogged) { listErrorLogged = true; EventStore.add(this, AppEvent.Kind.ERROR, getString(R.string.event_list_error)); bindBadge() }
                return@read
            }
            val all = clones.map { it.clone }
            // also reported once in the notifications when a copy needs its phone app (listed «نیاز به برنامه»)
            noteHiddenCopies(clones.filter { !it.needsApp }.map { it.clone })
            adapter.submit(HomeRules.homeCopies(CloneLook.ordered(clones)))
            empty.visibility = if (clones.isEmpty()) View.VISIBLE else View.GONE
            seeAll.visibility = if (clones.isEmpty()) View.INVISIBLE else View.VISIBLE
            statCopies.text = HomeRules.count(clones.size)
            loadStorage(gen, all)
            // most-used copies on Hamzad's long-press menu, with their current names and colors
            Shortcuts.refreshDynamicAsync(this)
        }
    }

    private fun loadInstalledCount(gen: Int) {
        Thread({
            val n = runCatching { InstalledApps.count(applicationContext) }.getOrNull()
            runOnUiThread { if (gen == refreshGen && !isDestroyed) statInstalled.text = HomeRules.count(n) }
        }, "hamzad-apps-count").start()
    }

    private fun loadStorage(gen: Int, all: List<com.velora.multiclone.core.Clone>) {
        if (all.isEmpty()) { statStorage.text = HomeRules.storage(0L); return }
        Thread({
            var total = 0L; var ok = true
            for (c in all) { val b = CloneStatus.storageBytes(c); if (b == null) ok = false else total += b }
            runOnUiThread { if (gen == refreshGen && !isDestroyed) statStorage.text = HomeRules.storage(if (ok) total else null) }
        }, "hamzad-storage-total").start()
    }

    companion object {
        /** Opens the ☰ drawer on start (used by the debug screenshot hook). */
        const val EXTRA_OPEN_DRAWER = "hz_open_drawer"

        /** Debug builds: opens the home scrolled to the copy cards (emulator smoke). */
        const val EXTRA_SCROLL_COPIES = "hz_scroll_copies"

        /** One «فهرست خوانده نشد» event per app start, not one per retry. */
        private var listErrorLogged = false
    }

    /**
     * First launch (owner, 2026-12-22): optional Google sign-in that turns on automatic backup of
     * every copy, with «فعلاً نه». Shown once; never again after either answer. Only when the
     * Google part is configured in this build and no account is signed in yet.
     */
    private fun offerBackupSignInOnce() {
        val prefs = com.velora.multiclone.backup.BackupPrefs
        if (!com.velora.multiclone.core.SignInScreen.offerFirstRun(prefs.googleConfigured, prefs.account(this) != null,
                prefs.firstRunPromptShown(this), prefs.guest(this))) return
        // debug (emulator smoke) builds: not on top of the screens the smoke reads, unless asked
        if (BuildConfig.DEBUG && !intent.getBooleanExtra("first_run_offer", false)) return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.first_run_backup_title)
            .setMessage(R.string.first_run_backup_text)
            .setCancelable(false)
            .setPositiveButton(R.string.first_run_backup_sign_in) { _, _ ->
                prefs.setFirstRunPromptShown(this)
                startActivity(android.content.Intent(this, com.velora.multiclone.backup.BackupActivity::class.java)
                    .putExtra(com.velora.multiclone.backup.BackupActivity.EXTRA_SIGN_IN, true))
            }
            .setNegativeButton(R.string.first_run_backup_skip) { _, _ -> prefs.setFirstRunPromptShown(this) }
            .show()
    }

    /**
     * Owner 2026-12-22 ("copies suddenly vanished"): a copy saved on disk that the engine did not
     * load (its phone app uninstalled, archived by Android / Play auto-archive, or mid-update)
     * drops out of the live list although nothing of it was deleted. Each such copy is reported
     * once in the notifications with the reason, so it is not taken for lost. Files only.
     */
    private fun noteHiddenCopies(live: List<com.velora.multiclone.core.Clone>) {
        val app = applicationContext
        Thread({
            runCatching {
                val hidden = com.velora.multiclone.core.CloneList.hiddenOnDisk(live, Engine.listClonesFromDisk(app))
                val p = app.getSharedPreferences("hamzad_hidden_copies", MODE_PRIVATE)
                val noted = p.getStringSet("noted", emptySet()) ?: emptySet()
                val now = hidden.mapTo(HashSet()) { it.packageName + "@" + it.slot }
                for (c in hidden) {
                    val key = c.packageName + "@" + c.slot
                    if (key in noted) continue
                    val phoneHas = runCatching { app.packageManager.getApplicationInfo(c.packageName, 0); true }.getOrDefault(false)
                    val name = c.customName ?: c.appLabel
                    val text = if (phoneHas) getString(R.string.event_copy_hidden_engine, name, c.packageName)
                        else getString(R.string.event_copy_hidden_app_missing, name, c.packageName)
                    EventStore.add(app, AppEvent.Kind.ERROR, text)
                    android.util.Log.w("MultiCloneList", "copy on disk not loaded: $key phoneHasApp=$phoneHas")
                }
                // keep only the ones still hidden, so a copy that comes back and vanishes again is reported again
                p.edit().putStringSet("noted", now).apply()
                if (hidden.any { (it.packageName + "@" + it.slot) !in noted }) runOnUiThread { if (!isDestroyed) bindBadge() }
            }.onFailure { CrashLog.record("noteHiddenCopies", it) }
        }, "multiclone-hidden-copies").start()
    }
}
