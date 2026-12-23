package com.velora.multiclone

import android.app.ActivityManager
import android.content.ContentProviderClient
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.velora.multiclone.core.ProblemReports
import com.velora.multiclone.core.CopyProcesses
import com.velora.multiclone.core.EngineRecovery
import com.velora.multiclone.core.NativeCrash
import com.velora.multiclone.core.ErrorReport
import com.velora.multiclone.core.GmsPolicy
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.core.GmsCore
import top.niunaijun.blackbox.core.system.BProcessManagerService
import top.niunaijun.blackbox.core.system.ProcessRecord
import top.niunaijun.blackbox.core.system.am.BActivityManagerService

/**
 * 0.2.15, runs inside the engine server process (":black") only.
 *
 * - Keeps the list of copies whose main process runs (files/engine/running.txt), rewritten each
 *   time a copy process starts or ends.
 * - When ":black" starts again after it died (not after a force stop or an update; decided by
 *   [EngineRecovery.restoreAfter] from Android's exit history), starts those copies again
 *   without opening a screen, with the back-off of [EngineRecovery.backoff], and saves the log of
 *   the moment the engine stopped for «گزارش خطا».
 * - Holds a provider connection on each running copy, so a copy is as important to Android as
 *   ":black" (which the main process's «اجرای نسخه‌ها» service keeps important).
 *
 * The engine itself guarantees one process per copy (a copy that already runs is not started
 * again; see BProcessManagerService.restoreProcess and SlotAdoption).
 */
object EngineRestore {
    private const val TAG = "MultiCloneRestore"
    private const val PREFS = "engine_restore"
    private const val KEY_DEATHS = "deaths"

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "multiclone-restore").apply { isDaemon = true } }
    private val pins = HashMap<String, ContentProviderClient>()
    @Volatile private var ctx: Context? = null

    fun runningFile(context: Context) = File(context.applicationInfo.dataDir, "files/engine/running.txt")

    /** MultiCloneApp.onCreate in ":black", after the engine started. Never throws. */
    fun onServerCreate(context: Context) {
        ctx = context
        val before = runCatching { runningFile(context).takeIf { it.exists() }?.readText() }.getOrNull()
        val snapshotTime = runCatching { runningFile(context).lastModified().takeIf { it > 0 } }.getOrNull()
        val (written, list) = EngineRecovery.decode(before)
        // The list is read before anything can overwrite it; from now on it follows the engine.
        BProcessManagerService.sChangeListener = Runnable { writer.execute { sync() } }
        writer.execute {
            runCatching { restoreAfterDeath(context, written ?: snapshotTime, list) }
                .onFailure { CrashLog.record("engine restore", it) }
            sync()
        }
    }

    private fun restoreAfterDeath(context: Context, written: Long?, list: List<EngineRecovery.Running>) {
        val copies = list.filter { !isGoogle(it.packageName) }
        ExitHistory.save(context)
        if (copies.isEmpty()) return
        val now = System.currentTimeMillis()
        val exit = ExitHistory.lastServerExit(context)
        val restore = EngineRecovery.restoreAfter(exit?.reason, exit?.let { now - it.timestamp }, written?.let { now - it })
        val why = exit?.let { "${EngineRecovery.reasonPersian(it.reason)} (${it.reason}) ${(now - it.timestamp) / 1000}s ago" } ?: "exit unknown"
        if (!restore) {
            Log.i(TAG, "MultiCloneRestore SKIP previous engine exit: $why, copies=${copies.size}")
            return
        }
        saveDeathLog(context, why)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deaths = prefs.getString(KEY_DEATHS, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() } + now
        val kept = EngineRecovery.recent(deaths, now)
        prefs.edit().putString(KEY_DEATHS, kept.joinToString(",")).commit()
        val d = EngineRecovery.backoff(kept, now)
        if (!d.restore) {
            Log.w(TAG, "MultiCloneRestore GIVEUP deaths=${d.deathsInWindow} in 10 min")
            CrashLog.note("موتور همزاد در ۱۰ دقیقه ${d.deathsInWindow} بار متوقف شد؛ نسخه‌ها خودکار باز نشدند (با «اجرا» باز می‌شوند). علت آخر: $why")
            // 0.2.20: reported automatically (non-fatal)
            NonFatal.report(context, ProblemReports.Event.RESTORE_GAVE_UP,
                "engine restore gave up after ${d.deathsInWindow} engine stops in 10 min\nlast engine exit: $why\ncopies to restore: " +
                    copies.joinToString { "${it.packageName}@${it.userId}" })
            return
        }
        Log.i(TAG, "MultiCloneRestore START engine exit: $why, copies=${copies.joinToString { "${it.packageName}@${it.userId}" }} in ${d.delayMs}ms")
        SystemClock.sleep(d.delayMs)
        val done = ArrayList<String>()
        for (c in copies) {
            val pid = runCatching { BProcessManagerService.get().restoreProcess(c.packageName, c.userId) }
                .onFailure { Log.w(TAG, "restore ${c.packageName}@${c.userId} failed", it) }.getOrDefault(-1)
            val state = when {
                pid > 0 -> "RESTORED"
                pid == 0 -> "ALREADY"
                else -> "FAILED"
            }
            Log.i(TAG, "MultiCloneRestore $state pkg=${c.packageName} user=${c.userId} pid=$pid")
            done += "${c.packageName}@${c.userId}=$state"
        }
        CrashLog.note("موتور همزاد پس از توقف ($why) دوباره راه افتاد؛ نسخه‌ها: ${done.joinToString(", ")}")
        val failed = done.filter { it.endsWith("=FAILED") }
        if (failed.isNotEmpty()) {
            NonFatal.report(context, ProblemReports.Event.RESTORE_FAILED,
                "engine restore failed for ${failed.size} of ${done.size} copies\nlast engine exit: $why\n" + done.joinToString("\n"))
        }
    }

    /** Rewrites running.txt, procs.txt and the provider connections from the engine's live processes. */
    private fun sync() {
        val context = ctx ?: return
        runCatching {
            val all = BProcessManagerService.get().liveRecords()
            val live = all.filter { it.processName == it.getPackageName() && !isGoogle(it.getPackageName()) }
            val running = live.map { EngineRecovery.Running(it.userId, it.getPackageName()) }
            val f = runningFile(context)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "running.tmp")
            tmp.writeText(EngineRecovery.encode(running, System.currentTimeMillis()))
            tmp.renameTo(f)
            writeProcs(context, all)
            // 0.2.17: every process of a copy the user runs (also its ":push"-like extra
            // processes), not only its main one; Google Play services copies stay unpinned so
            // Android may cache and freeze them (battery).
            pinOnly(all.filter { it.pid > 0 && !isGoogle(it.getPackageName()) })
        }.onFailure { Log.w(TAG, "sync failed: $it") }
    }

    fun procsFile(context: Context) = File(context.applicationInfo.dataDir, "files/engine/procs.txt")

    /** 0.2.17: which app runs in which ":pN" pid, so «گزارش خطا» can name the copy that stopped. */
    private fun writeProcs(context: Context, all: List<ProcessRecord>) {
        val f = procsFile(context)
        val old = runCatching { if (f.exists()) f.readLines() else emptyList() }.getOrDefault(emptyList())
        val new = all.filter { it.pid > 0 }.map {
            CopyProcesses.Entry(it.pid, "p${it.bpid}", it.userId, it.getPackageName(), it.processName ?: it.getPackageName())
        }
        val merged = CopyProcesses.merge(old, new)
        if (merged == old) return
        val tmp = File(f.parentFile, "procs.tmp")
        tmp.writeText(merged.joinToString("\n", postfix = "\n"))
        tmp.renameTo(f)
    }

    private fun pinOnly(live: List<ProcessRecord>) {
        val want = live.associateBy { "${it.userId}/${it.getPackageName()}/${it.bpid}/${it.pid}" }
        val it = pins.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in want) {
                runCatching { e.value.close() }
                it.remove()
            }
        }
        for ((key, rec) in want) {
            if (key in pins) continue
            BActivityManagerService.pinProcess(rec)?.let { pins[key] = it }
        }
    }

    private fun isGoogle(pkg: String) = GmsPolicy.isGooglePackage(pkg) || runCatching { GmsCore.isGoogleAppOrService(pkg) }.getOrDefault(false)

    /** This app's own log at the moment the engine had stopped (logcat still holds it). */
    private fun saveDeathLog(context: Context, why: String) {
        runCatching {
            val dir = File(context.applicationInfo.dataDir, "files/logs")
            dir.mkdirs()
            val p = ProcessBuilder(ErrorReport.logcatArgs(1500)).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor(5, TimeUnit.SECONDS)
            File(dir, "engine-death-${System.currentTimeMillis()}.txt").writeText("علت: $why\n$text")
            EngineRecovery.deathLogsToDelete(dir.list()?.toList().orEmpty()).forEach { File(dir, it).delete() }
        }.onFailure { Log.w(TAG, "death log not saved: $it") }
    }

    /** Newest saved engine-death log, or null. Any process. */
    fun lastDeathLog(context: Context): String? = runCatching {
        File(context.applicationInfo.dataDir, "files/logs").listFiles()
            ?.filter { it.name.startsWith("engine-death-") && it.name.endsWith(".txt") }
            ?.maxByOrNull { it.name }?.readText()
    }.getOrNull()
}

/**
 * 0.2.15 «علت‌های توقف»: why processes of the app ended, from Android's own exit history
 * (ActivityManager.getHistoricalProcessExitReasons, Android 11+), kept in files/logs/exits.log so
 * older entries survive Android dropping them.
 */
object ExitHistory {
    data class Exit(val process: String, val reason: Int, val timestamp: Long)

    private fun file(context: Context) = File(context.applicationInfo.dataDir, "files/logs/exits.log")

    private fun fetch(context: Context): List<android.app.ApplicationExitInfo> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 0) }.getOrDefault(emptyList())
    }

    /** The previous ":black" exit (not this process), or null. */
    fun lastServerExit(context: Context): Exit? {
        if (Build.VERSION.SDK_INT < 30) return null
        val name = context.packageName + ":black"
        val me = android.os.Process.myPid()
        return fetch(context).filter { it.processName == name && it.pid != me }
            .maxByOrNull { it.timestamp }?.let { Exit(it.processName, it.reason, it.timestamp) }
    }

    /** Adds Android's current exit history to exits.log; returns the merged lines (oldest first). */
    @Synchronized
    fun save(context: Context): List<String> {
        val f = file(context)
        val old = runCatching { if (f.exists()) f.readLines() else emptyList() }.getOrDefault(emptyList())
        if (Build.VERSION.SDK_INT < 30) return old
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
        val procs = runCatching { EngineRestore.procsFile(context).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
        val infos = fetch(context).sortedBy { it.timestamp }
        val new = infos.map {
            val summary = runCatching { NativeCrash.readableSummary(it.processStateSummary) }.getOrNull()
            val app = if (it.processName.startsWith(context.packageName + ":p")) CopyProcesses.appFor(it.pid, procs)?.label else null
            EngineRecovery.exitLine(fmt.format(java.util.Date(it.timestamp)), it.processName, it.pid, it.reason,
                it.status, it.description, it.importance, summary, app)
        }
        runCatching { saveNativeCrashes(context, infos, procs) }
        val merged = EngineRecovery.mergeExitLines(old, new)
        runCatching { f.parentFile?.mkdirs(); f.writeText(merged.joinToString("\n", postfix = "\n")) }
        return merged
    }

    private fun logsDir(context: Context) = File(context.applicationInfo.dataDir, "files/logs")

    /**
     * 0.2.17: Android keeps the tombstone of a natively crashed process of this app; its digest
     * (signal, abort message, libraries on the stack) is saved once per crash (newest 3 kept).
     */
    private fun saveNativeCrashes(context: Context, infos: List<android.app.ApplicationExitInfo>, procs: List<String>) {
        if (Build.VERSION.SDK_INT < 30) return
        val dir = logsDir(context)
        dir.mkdirs()
        val fmt = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
        val shown = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US)
        for (it in infos.filter { e -> e.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE }.takeLast(3)) {
            val name = "native-${fmt.format(java.util.Date(it.timestamp))}-${it.pid}.txt"
            val out = File(dir, name)
            if (out.exists()) continue
            val bytes = runCatching { it.traceInputStream?.use { s -> s.readBytes() } }.getOrNull() ?: continue
            val app = CopyProcesses.appFor(it.pid, procs)?.label ?: "?"
            val lines = NativeCrash.digest(bytes)
            out.writeText("${shown.format(java.util.Date(it.timestamp))}  ${it.processName}  pid=${it.pid}  app=$app  tombstone=${bytes.size} B\n" +
                lines.joinToString("\n") + "\n")
            Log.w("MultiCloneRestore", "native crash digest saved: $name (${lines.size} lines)")
        }
        NativeCrash.filesToDelete(dir.list()?.toList().orEmpty()).forEach { File(dir, it).delete() }
    }

    /** The newest saved native-crash digest, or "" when none. */
    fun lastNativeCrash(context: Context): String = runCatching {
        logsDir(context).listFiles()?.filter { it.name.startsWith("native-") && it.name.endsWith(".txt") }
            ?.maxByOrNull { it.name }?.readText()
    }.getOrNull().orEmpty()

    /** Text for the report section (newest first). */
    fun reportText(context: Context): String = save(context).asReversed().joinToString("\n")
}
