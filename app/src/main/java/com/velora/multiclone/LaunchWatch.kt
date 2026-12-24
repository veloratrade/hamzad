package com.velora.multiclone

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.LaunchCheck
import com.velora.multiclone.core.ProblemReports
import java.io.File

/**
 * 0.2.21 (owner, Samsung A26 / Android 17 on 0.2.20: "tapping a copy opens Hamzad itself"). After
 * a launch the engine reported as started («اجرا», a home-screen shortcut, the copy sheet), Hamzad
 * watches for [LaunchCheck.WATCH_MS]: is a process of that copy ever in the foreground, and is one
 * of Hamzad's own screens in front again at the end? Hamzad in front with the copy never shown is
 * reported automatically (non-fatal [ProblemReports.Event.LAUNCH_SHOWED_HOST]) with the launch
 * component, the engine's answer, the copy's processes and the proxy fallback lines the copy
 * process wrote (ProxyActivity, Bcore). Main process only; never throws; nothing is shown.
 */
object LaunchWatch {
    private const val TAG = "MultiCloneLaunch"

    /** Hamzad's own activities currently resumed (main process), and when one last resumed. */
    @Volatile private var resumed = 0
    @Volatile private var lastResumeAt = 0L
    @Volatile private var top: String? = null

    object Tracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed++; lastResumeAt = SystemClock.elapsedRealtime(); top = activity.javaClass.simpleName
        }
        override fun onActivityPaused(activity: Activity) { if (resumed > 0) resumed-- }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    fun fallbackFile(context: Context) = File(context.applicationInfo.dataDir, "files/launch-fallback.txt")

    /**
     * Call right after the engine's launch call answered [started] (any thread). [component] is the
     * launch intent's component the engine resolved, [source] where the tap came from.
     */
    fun watch(context: Context, clone: Clone, started: Boolean, component: String?, source: String) {
        if (!started) return
        val app = context.applicationContext
        val launchAt = SystemClock.elapsedRealtime()
        val fallbackBefore = runCatching { fallbackFile(app).length() }.getOrDefault(0L)
        Thread({
            runCatching { check(app, clone, launchAt, fallbackBefore, component, source) }
                .onFailure { Log.w(TAG, "launch watch failed", it) }
        }, "hamzad-launch-watch").start()
    }

    private fun check(app: Context, clone: Clone, launchAt: Long, fallbackBefore: Long, component: String?, source: String) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        var copyFg = false
        val seen = LinkedHashSet<String>()
        while (SystemClock.elapsedRealtime() - launchAt < LaunchCheck.WATCH_MS && !copyFg) {
            Thread.sleep(LaunchCheck.POLL_MS)
            val map = runCatching { EngineRestore.procsFile(app).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
            for (p in am.runningAppProcesses.orEmpty()) {
                // a copy process: «<host>:pN». The engine's map may not list a brand-new process yet,
                // so any copy process in the foreground counts (Hamzad's own screen is not in it).
                if (!p.processName.startsWith(app.packageName + ":p")) continue
                val mine = LaunchCheck.isCopyProcess(p.pid, clone.packageName, clone.slot, map)
                if (mine) seen += "${p.processName.substringAfterLast(':')}(${p.importance})"
                if (p.importance == LaunchCheck.IMPORTANCE_FOREGROUND) {
                    copyFg = true
                    if (!mine) seen += "${p.processName.substringAfterLast(':')}(${p.importance},unmapped)"
                }
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - launchAt
        val v = LaunchCheck.verdict(copyFg, lastResumeAt > launchAt, resumed > 0)
        Log.i(TAG, "launch watch ${clone.packageName}@${clone.slot}: verdict=$v copyFg=$copyFg hostTop=$top seen=$seen")
        if (v != LaunchCheck.Verdict.SHOWED_HOST) return
        val fallback = runCatching {
            val f = fallbackFile(app)
            if (!f.isFile) emptyList() else f.readText().let { t -> if (t.length > fallbackBefore) t.substring(fallbackBefore.toInt().coerceAtMost(t.length)) else t }
                .lines().filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
        NonFatal.report(app, ProblemReports.Event.LAUNCH_SHOWED_HOST, LaunchCheck.detail(
            clone.packageName, clone.slot, component, "started", android.os.Build.VERSION.SDK_INT, source,
            seen.toList(), top, fallback, elapsed,
        ))
    }
}
