package com.velora.multiclone

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.velora.multiclone.core.CopyProcesses
import com.velora.multiclone.core.NativeCrash
import com.velora.multiclone.core.ProblemReports
import java.io.InputStream

/**
 * 0.2.20 (owner: every problem is reported automatically). On each start of Hamzad's main process
 * and in the hourly report job, Android's exit history (ActivityManager.getHistoricalProcessExitReasons,
 * Android 11+; nothing on 8-10) is read; the exits newer than the last one handled that
 * [ProblemReports.classify] reports (ANR, native crash, crash, initialization failure, excessive
 * resource use, low-memory / other kills of ":black" or of a foreground copy process) are saved as
 * pending reports and sent like crashes ([CrashReporter]): with the ANR trace's main thread or the
 * native tombstone's digest, redacted. A crash whose Java stack the crash handler already saved is
 * not reported twice.
 */
object ExitReports {
    private const val TAG = "MultiCloneReport"
    private const val PREFS = "problem_reports"
    private const val KEY_LAST = "exits_last_seen"
    private const val MAX_TRACE_BYTES = 512 * 1024

    @Synchronized
    fun scan(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val infos: List<ApplicationExitInfo> = runCatching { am.getHistoricalProcessExitReasons(app.packageName, 0, 0) }
            .getOrDefault(emptyList())
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = if (prefs.contains(KEY_LAST)) prefs.getLong(KEY_LAST, 0L) else null
        val exits = infos.map {
            ProblemReports.Exit(it.pid, it.processName, it.reason, it.importance, it.timestamp, it.description, it.status)
        }
        val dataDir = app.applicationInfo.dataDir
        val now = System.currentTimeMillis()
        val todo = ProblemReports.newExits(exits, last, now, app.packageName, CrashReporter.javaCrashPids(dataDir))
        if (todo.isNotEmpty()) {
            val procs = runCatching { EngineRestore.procsFile(app).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
            val log = CrashLog.read()
            for ((e, kind) in todo) {
                runCatching {
                    val info = infos.firstOrNull { it.pid == e.pid && it.timestamp == e.timestamp }
                    val copyApp = if (ProblemReports.role(e.processName, app.packageName) == ProblemReports.Role.COPY)
                        CopyProcesses.appFor(e.pid, procs)?.packageName else null
                    var trace: String? = null
                    var digest: List<String> = emptyList()
                    when (kind) {
                        ProblemReports.Kind.ANR -> trace = read { info?.traceInputStream }
                            ?.let { ProblemReports.anrExcerpt(String(it, Charsets.UTF_8)) }
                        ProblemReports.Kind.NATIVE -> {
                            digest = read { info?.traceInputStream }?.let { NativeCrash.digest(it) }.orEmpty()
                            trace = digest.joinToString("\n").ifEmpty { null }
                        }
                        else -> Unit
                    }
                    val p = ProblemReports.exitPending(kind, e, app.packageName, copyApp, trace, digest,
                        CrashReporter.utc(e.timestamp), log, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                    CrashReporter.saveReport(dataDir, p)
                    Log.i(TAG, "exit report saved: ${kind.label} ${e.processName} reason=${e.reason} sig=${p.sig}")
                }.onFailure { Log.w(TAG, "exit report failed", it) }
            }
        }
        ProblemReports.nextLastSeen(exits, last)?.let { prefs.edit().putLong(KEY_LAST, it).commit() }
    }

    /** At most [MAX_TRACE_BYTES] of a trace (an ANR trace can be megabytes). */
    private fun read(open: () -> InputStream?): ByteArray? = runCatching {
        open()?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (out.size() < MAX_TRACE_BYTES) {
                val n = input.read(buf, 0, minOf(buf.size, MAX_TRACE_BYTES - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()
}

/**
 * 0.2.20: non-fatal problems (engine restore failed / gave up, a copy that does not launch, the app
 * picker empty after the engine answered) are reported automatically like crashes, label
 * `nonfatal`. Any process; never throws.
 */
object NonFatal {
    fun report(context: Context, event: String, detail: String) {
        runCatching {
            val app = context.applicationContext
            Log.w("MultiCloneReport", "non-fatal $event: ${detail.lineSequence().firstOrNull()}")
            val p = ProblemReports.nonFatalPending(event, detail, CrashLog.processName(), System.currentTimeMillis(),
                CrashLog.read(), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            CrashReporter.saveReport(app.applicationInfo.dataDir, p)
            // WorkManager lives in the main process; elsewhere the hourly job picks it up
            if (CrashLog.processName() == app.packageName) CrashReporter.schedule(app)
        }
    }
}
