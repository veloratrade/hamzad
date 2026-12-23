package com.velora.multiclone

import android.content.Context
import android.os.Build
import android.util.Log
import com.velora.multiclone.core.ErrorReport
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local crash log. Every process of this app writes here: the main UI, the engine's ":black" server and each copy's ":pN" process, so a copy's own crash stack
 * ends up in «گزارش خطا» too. 0.2.18: an uncaught crash is also saved for the automatic crash
 * report (CrashReporter; only the release build from main sends it; CrashReports says what it holds).
 */
object CrashLog {
    private const val TAG = "MultiCloneCrash"
    private const val MAX_FILE_CHARS = 200_000
    @Volatile private var file: File? = null
    @Volatile private var dataDir: String? = null
    @Volatile private var lastLogged: Throwable? = null
    private val handler = Thread.UncaughtExceptionHandler { t, e -> onCrash(t, e) }
    @Volatile private var chained: Thread.UncaughtExceptionHandler? = null

    /** Call as early as possible, with the host's own base context. */
    fun init(base: Context) {
        runCatching {
            dataDir = base.applicationInfo.dataDir
            val dir = File(base.applicationInfo.dataDir, "files/logs")
            dir.mkdirs()
            file = File(dir, "crash.log")
        }
        install()
    }

    private val inHandler = ThreadLocal<Boolean>()

    /**
     * Installed once, before the engine loads: the engine's own handlers then chain to this one,
     * and this one chains to the system's (which ends the process as usual).
     */
    private fun install() {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current === handler) return
        chained = current
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    private fun onCrash(t: Thread, e: Throwable) {
        if (inHandler.get() == true) return
        inHandler.set(true)
        try {
            if (lastLogged !== e) {
                lastLogged = e
                runCatching { record("uncaught", e, t.name) }
                // 0.2.18: kept for the automatic crash report (sent later by the main process)
                // (0.2.19: only the end of the local log is read here, not the whole file)
                dataDir?.let { d -> runCatching { CrashReporter.save(d, e, t.name, processName(), CrashReporter.logTail(file)) } }
            }
        } finally {
            inHandler.set(false)
        }
        val next = chained
        if (next != null && next !== handler) next.uncaughtException(t, e)
    }

    fun record(what: String, e: Throwable, thread: String = Thread.currentThread().name) {
        Log.e(TAG, "$what in ${processName()}", e)
        append(ErrorReport.crashEntry(now(), processName(), thread, "$what: " + stack(e)))
    }

    fun note(message: String) {
        Log.w(TAG, message)
        append("---- ${now()}  process=${processName()}\n$message\n")
    }

    @Synchronized
    private fun append(entry: String) {
        val f = file ?: return
        runCatching {
            val old = if (f.exists()) f.readText() else ""
            f.writeText(ErrorReport.rotate(old + entry, MAX_FILE_CHARS))
        }
    }

    fun read(): String = runCatching { file?.takeIf { it.exists() }?.readText() }.getOrNull().orEmpty()

    fun clear() {
        runCatching { file?.delete() }
    }

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    private fun now() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date())

    fun processName(): String = if (Build.VERSION.SDK_INT >= 28) {
        runCatching { android.app.Application.getProcessName() }.getOrNull() ?: "?"
    } else "?"
}
