package com.velora.multiclone

import android.content.Context
import android.util.Log
import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.HomeLayout
import com.velora.multiclone.core.HomeLayouts

/**
 * 0.2.23 «مدیریت کلون‌ها»: the home grid's order and folders, in Hamzad's own settings only
 * (SharedPreferences "hamzad_home_layout"; never in the clone engine or a copy's data). Written
 * with commit() so an order survives the app being force-stopped right after a drag. Goes into the
 * encrypted backup (BackupService.writeBackup) and comes back on restore ([HomeLayouts.restore]).
 * Rules are in [HomeLayouts] (clonecore, unit-tested). Never throws.
 */
object HomeLayoutStore {
    private const val PREFS = "hamzad_home_layout"
    private const val KEY = "layout_v1"
    private const val TAG = "HamzadHome"
    @Volatile private var cache: HomeLayout? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(c: Context): HomeLayout =
        cache ?: runCatching { HomeLayouts.decode(prefs(c).getString(KEY, null)) }.getOrDefault(HomeLayouts.EMPTY).also { cache = it }

    /** Applies [change] to the stored layout and saves it; returns the saved layout. */
    fun update(c: Context, change: (HomeLayout) -> HomeLayout): HomeLayout = synchronized(this) {
        val before = get(c)
        val after = runCatching { change(before) }.onFailure { CrashLog.record("home layout change", it) }.getOrDefault(before)
        if (after != before) {
            val ok = runCatching { prefs(c).edit().putString(KEY, HomeLayouts.encode(after)).commit() }.getOrDefault(false)
            if (!ok) CrashLog.note("home layout: not saved")
            cache = after
            Log.i(TAG, "layout saved=$ok top=${after.top.size} folders=${after.folders.size}")
        }
        after
    }

    /** A copy was deleted (to «کلون‌های حذف‌شده»), restored, or its slot got a new copy: it leaves every folder. */
    fun forget(c: Context, packageName: String, slot: Int) {
        update(c) { HomeLayouts.remove(it, CloneIdentity.key(packageName, slot)) }
    }

    /** Debug (emulator smoke) only. */
    fun clear(c: Context) = synchronized(this) {
        prefs(c).edit().remove(KEY).commit()
        cache = HomeLayouts.EMPTY
    }

    fun key(info: CloneInfo) = CloneIdentity.key(info.clone.packageName, info.clone.slot)
}
