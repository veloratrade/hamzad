package com.velora.multiclone

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.AppEvents
import com.velora.multiclone.core.AppSearch
import com.velora.multiclone.core.Clone

/**
 * «اعلان‌ها» (0.2.8): what happened in Hamzad — copies created, deleted, renamed, cleaned, and
 * errors — kept on this phone only (host preferences). The home bell shows the unread count.
 */
object EventStore {
    private const val PREFS = "hamzad_events"
    private const val KEY = "events"
    private const val SEEN = "last_seen"

    @Synchronized
    fun add(context: Context, kind: AppEvent.Kind, text: String) {
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val list = AppEvents.add(AppEvents.decode(p.getString(KEY, null)), AppEvent(System.currentTimeMillis(), kind, text))
            p.edit().putString(KEY, AppEvents.encode(list)).apply()
        }
    }

    fun all(context: Context): List<AppEvent> =
        AppEvents.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    fun unread(context: Context): Int {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return AppEvents.unread(AppEvents.decode(p.getString(KEY, null)), p.getLong(SEEN, 0L))
    }

    fun markRead(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(SEEN, System.currentTimeMillis()).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).putLong(SEEN, System.currentTimeMillis()).apply()
    }
}

/** When each copy was last opened from Hamzad and how often (for «آمار و گزارش‌ها»). */
object LaunchLog {
    private const val PREFS = "hamzad_launches"
    private fun key(c: Clone) = "${c.packageName}@${c.slot}"

    fun record(context: Context, c: Clone) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putLong("t:" + key(c), System.currentTimeMillis()).putInt("n:" + key(c), p.getInt("n:" + key(c), 0) + 1).apply()
    }

    fun last(context: Context, c: Clone): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("t:" + key(c), 0L).takeIf { it > 0 }

    fun count(context: Context, c: Clone): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("n:" + key(c), 0)

    fun forget(context: Context, c: Clone) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("t:" + key(c)).remove("n:" + key(c)).apply()
    }
}

/** «برنامه نصب‌شده»: the phone's apps that can be copied (same list as «انتخاب برنامه»). Call off the UI thread. */
object InstalledApps {
    fun count(context: Context): Int {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo.packageName }
            .distinct()
            .count { AppSearch.isCloneable(it, context.packageName) }
    }
}

/**
 * «قفل برنامه» (امنیت و حریم خصوصی): optional, off by default. When on, Hamzad's own screens ask
 * for the phone's screen lock (PIN, pattern, password or fingerprint as the phone offers) on
 * start and after Hamzad was in the background for [RELOCK_MS]. Copies started from a home-screen
 * shortcut are not locked (they are other apps). Only offered when the phone has a screen lock.
 */
object AppLock {
    private const val PREFS = "hamzad_security"
    private const val KEY = "app_lock"
    const val REQUEST = 4711
    private const val RELOCK_MS = 30_000L
    private var unlockedAt = 0L
    private var backgroundSince = 0L
    private var locked = false
    private var started = 0

    /** Counts Hamzad's started activities: 0 = in the background since [backgroundSince]. */
    object Tracker : android.app.Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(a: Activity) {
            if (started++ == 0 && backgroundSince != 0L &&
                SystemClock.elapsedRealtime() - backgroundSince > RELOCK_MS) locked = true
        }
        override fun onActivityStopped(a: Activity) {
            if (--started <= 0) { started = 0; backgroundSince = SystemClock.elapsedRealtime() }
        }
        override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        if (on) markUnlocked()
    }

    fun deviceSecure(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    fun markUnlocked() { unlockedAt = SystemClock.elapsedRealtime(); locked = false }

    fun needed(context: Context): Boolean {
        if (!enabled(context) || !deviceSecure(context)) return false
        return unlockedAt == 0L || locked
    }

    /** Starts the phone's own lock screen; true when it was shown (result comes to onActivityResult). */
    @Suppress("DEPRECATION")
    fun ask(activity: Activity): Boolean {
        val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val i = km.createConfirmDeviceCredentialIntent(activity.getString(R.string.app_name), activity.getString(R.string.lock_prompt))
            ?: return false
        activity.startActivityForResult(i, REQUEST)
        return true
    }
}
