package com.velora.multiclone.core

/**
 * 0.2.15: what Hamzad does after its engine server (":black") died, and how «گزارش خطا» names
 * why a process of the app stopped. Plain logic, unit tested (EngineRecoveryTest).
 *
 * Phone reports 0.2.13/0.2.14 (Galaxy A26, Android 17): copies stopped silently. When ":black"
 * dies every copy process ends itself (a copy must never run against a server that does not know
 * it), and nothing started them again. Now the new ":black" restores the copies that were
 * running, without opening a screen, unless the server was stopped on purpose (force stop,
 * update) or keeps dying (then it stops trying and says so in the report).
 */
object EngineRecovery {
    // android.app.ApplicationExitInfo.REASON_* (values fixed by the platform).
    const val REASON_UNKNOWN = 0
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_DEPENDENCY_DIED = 12
    const val REASON_OTHER = 13
    const val REASON_FREEZER = 14
    const val REASON_PACKAGE_STATE_CHANGE = 15
    const val REASON_PACKAGE_UPDATED = 16

    /** Wait before the n-th restore within [WINDOW_MS] (1st waits 1 s, 5th and later 60 s). */
    val DELAYS_MS = listOf(1_000L, 3_000L, 10_000L, 30_000L, 60_000L)
    /** More server deaths than this within [WINDOW_MS]: stop restoring until it is calm again. */
    const val MAX_DEATHS = 5
    const val WINDOW_MS = 10 * 60_000L
    /** An exit (or a snapshot) older than this is not "just now": nothing is restored for it. */
    const val MAX_EXIT_AGE_MS = 10 * 60_000L

    /** Stops that the user or the system meant: never undone by a restore. */
    private val ON_PURPOSE = setOf(
        REASON_USER_REQUESTED, REASON_USER_STOPPED, REASON_PACKAGE_UPDATED,
        REASON_PACKAGE_STATE_CHANGE, REASON_PERMISSION_CHANGE,
    )

    /**
     * Whether the copies that were running when the previous server stopped are started again.
     * [reason]/[exitAgeMs]: the previous ":black" exit (null = not known, e.g. Android < 11).
     * [snapshotAgeMs]: age of the running-copies list (null = none).
     */
    fun restoreAfter(reason: Int?, exitAgeMs: Long?, snapshotAgeMs: Long?): Boolean {
        if (snapshotAgeMs == null) return false
        if (reason == null || exitAgeMs == null) return snapshotAgeMs in 0..MAX_EXIT_AGE_MS
        if (reason in ON_PURPOSE) return false
        return exitAgeMs in 0..MAX_EXIT_AGE_MS
    }

    data class Decision(val restore: Boolean, val delayMs: Long, val deathsInWindow: Int)

    /** [deaths]: times (ms) of server deaths, the current one included. */
    fun backoff(deaths: List<Long>, now: Long): Decision {
        val n = recent(deaths, now).size
        if (n == 0) return Decision(true, DELAYS_MS.first(), 0)
        if (n > MAX_DEATHS) return Decision(false, 0, n)
        return Decision(true, DELAYS_MS[minOf(n - 1, DELAYS_MS.size - 1)], n)
    }

    /** The deaths still worth keeping (inside the window, newest last). */
    fun recent(deaths: List<Long>, now: Long): List<Long> =
        deaths.filter { now - it in 0..WINDOW_MS }.sorted().takeLast(MAX_DEATHS + 1)

    // ---- running copies, written by ":black" whenever a copy process starts or ends

    data class Running(val userId: Int, val packageName: String)

    fun encode(running: Collection<Running>, timeMs: Long): String = buildString {
        append("t=").append(timeMs).append('\n')
        for (r in running.distinct()) append(r.userId).append('\t').append(r.packageName).append('\n')
    }

    /** (time written, copies); unreadable lines are skipped. */
    fun decode(text: String?): Pair<Long?, List<Running>> {
        if (text.isNullOrBlank()) return null to emptyList()
        var time: Long? = null
        val out = ArrayList<Running>()
        for (line in text.lines()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            if (l.startsWith("t=")) { time = l.substring(2).toLongOrNull(); continue }
            val parts = l.split('\t')
            if (parts.size != 2) continue
            val user = parts[0].toIntOrNull() ?: continue
            val pkg = parts[1].trim()
            if (user < 0 || !PKG.matches(pkg)) continue
            out += Running(user, pkg)
        }
        return time to out.distinct()
    }

    private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")

    /** «اجرای نسخه‌ها» notification: stop after this many checks in a row found no copy running. */
    fun keepAliveShouldStop(emptyChecksInARow: Int): Boolean = emptyChecksInARow >= 2

    /**
     * 0.2.21: the service is now started at the user's «اجرا» tap, while Hamzad is in front
     * (phone report 2026-12-24: started after a slow launch, from the background, Android refused
     * it with ForegroundServiceStartNotAllowedException). A copy can take a while to start, so it
     * is not stopped for an empty check during the first [KEEP_START_GRACE_MS] after a start.
     */
    const val KEEP_START_GRACE_MS = 90_000L

    fun keepAliveShouldStop(emptyChecksInARow: Int, sinceStartMs: Long): Boolean =
        keepAliveShouldStop(emptyChecksInARow) && sinceStartMs >= KEEP_START_GRACE_MS

    /**
     * 0.2.21 phone reports (Galaxy A26, 2026-12-24 16:20 +0330): ":black" was gone, the main
     * process bound it again and gave up ~2 s later ("engine server not answering after ...
     * restart:black(pids=[]), rebind, poke=false, poke=false"); the restarted server came up and
     * restored 11 copies about a minute later, while the copy launches had already failed.
     * After a restart or rebind, keep asking a server that is still starting: up to
     * [NEW_SERVER_WAIT_MS] once its process exists and is younger than [NEW_SERVER_AGE_MS], and up
     * to [NO_SERVER_WAIT_MS] for Android to start the process at all. [serverAgeMs] null = no
     * ":black" process found. Never longer, so a hung server is still reported.
     */
    const val NEW_SERVER_WAIT_MS = 20_000L
    const val NO_SERVER_WAIT_MS = 8_000L
    const val NEW_SERVER_AGE_MS = 60_000L

    fun keepWaitingForNewServer(serverAgeMs: Long?, waitedMs: Long): Boolean = when {
        waitedMs < 0 -> true
        serverAgeMs == null -> waitedMs < NO_SERVER_WAIT_MS
        serverAgeMs < 0 || serverAgeMs > NEW_SERVER_AGE_MS -> false
        else -> waitedMs < NEW_SERVER_WAIT_MS
    }

    // ---- 0.2.22: bringing a hung or missing ":black" back (EngineLink.ensureServer)

    /**
     * Phone reports #14/#15 (Galaxy A26, Android 17, 0.2.21): every restart logged
     * "restart:black(pids=[])" and "age=none" (64 times across all reports, never a pid), yet the
     * rebind was "connected" 3 ms later and no exit of ":black" was recorded: the server process was
     * alive and hung, but the /proc scan could not see it, so nothing was ever killed. The pids now
     * come from ActivityManager's list of this app's processes, merged with the /proc scan.
     * [processes]: (pid, process name) from any source.
     */
    fun serverPids(processes: List<Pair<Int, String>>, hostPackage: String, myPid: Int): List<Int> =
        processes.filter { (pid, name) -> pid > 0 && pid != myPid && name == "$hostPackage:black" }
            .map { it.first }.distinct().sorted()

    /** After the hung ":black" was killed: how long its pid may still show while it exits. */
    const val OLD_EXIT_WAIT_MS = 5_000L
    /** No ":black" at all: how long to keep starting it (bind + provider call) before giving up. */
    const val START_WAIT_MS = 15_000L

    /**
     * Whether to keep waiting (and keep starting the engine) after a restart. [killed]: pids just
     * killed; [now]: ":black" pids seen now. A new pid gets [NEW_SERVER_WAIT_MS] to load.
     */
    fun keepWaitingAfterRestart(killed: Collection<Int>, now: Collection<Int>, waitedMs: Long): Boolean = when {
        waitedMs < 0 -> true
        now.isEmpty() -> waitedMs < START_WAIT_MS
        now.all { it in killed } -> waitedMs < OLD_EXIT_WAIT_MS + START_WAIT_MS
        else -> waitedMs < NEW_SERVER_WAIT_MS
    }

    /** Restart rounds before the engine is reported unreachable, and the pause before each. */
    val RESTART_BACKOFF_MS = listOf(0L, 3_000L)

    /** Automatic report when recovery failed: at most one per [RECOVERY_REPORT_GAP_MS] from this process. */
    const val EVENT_RECOVERY_FAILED = "engine-recovery-failed"
    const val RECOVERY_REPORT_GAP_MS = 15 * 60_000L

    fun recoveryReportDue(lastReportAt: Long?, now: Long): Boolean =
        lastReportAt == null || now < lastReportAt || now - lastReportAt >= RECOVERY_REPORT_GAP_MS

    /** One-time «بدون توقف» prompt on the user's «اجرا»; only when something is still missing. */
    fun shouldAskStability(alreadyAsked: Boolean, ignoringBattery: Boolean, notificationsAllowed: Boolean): Boolean =
        !alreadyAsked && !(ignoringBattery && notificationsAllowed)

    // ---- «علت‌های توقف» in the report

    fun reasonPersian(code: Int): String = when (code) {
        REASON_UNKNOWN -> "نامشخص"
        REASON_EXIT_SELF -> "خودش بسته شد"
        REASON_SIGNALED -> "با سیگنال بسته شد"
        REASON_LOW_MEMORY -> "اندروید برای کمبود حافظه بست"
        REASON_CRASH -> "خطا (کرش)"
        REASON_CRASH_NATIVE -> "خطای بخش بومی (کرش native)"
        REASON_ANR -> "پاسخ نداد (ANR)"
        REASON_INITIALIZATION_FAILURE -> "راه‌اندازی نشد"
        REASON_PERMISSION_CHANGE -> "تغییر مجوز"
        REASON_EXCESSIVE_RESOURCE_USAGE -> "مصرف زیاد باتری/منابع"
        REASON_USER_REQUESTED -> "کاربر بست (توقف اجباری یا حذف از اخیرها)"
        REASON_USER_STOPPED -> "کاربر متوقف کرد"
        REASON_DEPENDENCY_DIED -> "وابسته‌اش بسته شد"
        REASON_OTHER -> "سیستم بست (دلیل دیگر)"
        REASON_FREEZER -> "فریزر اندروید بست"
        REASON_PACKAGE_STATE_CHANGE -> "تغییر وضعیت برنامه"
        REASON_PACKAGE_UPDATED -> "به‌روزرسانی برنامه"
        else -> "کد $code"
    }

    /** One exit, one line: "time  process  pid  reason (code) [status]  description  summary". */
    fun exitLine(
        time: String, process: String, pid: Int, reason: Int, status: Int,
        description: String?, importance: Int, summary: String?, app: String? = null,
    ): String = buildString {
        append(time).append("  ").append(process).append("  pid=").append(pid)
        append("  ").append(reasonPersian(reason)).append(" (").append(reason)
        if (reason == REASON_SIGNALED || reason == REASON_EXIT_SELF) append(", status=").append(status)
        append(")  importance=").append(importance)
        description?.trim()?.takeIf { it.isNotEmpty() }?.let { append("  «").append(it.replace('\n', ' ').take(200)).append('»') }
        summary?.trim()?.takeIf { it.isNotEmpty() }?.let { append("  summary=").append(it.take(100)) }
        // 0.2.17: which copy ran in that process (from the engine's process list)
        app?.trim()?.takeIf { it.isNotEmpty() }?.let { append("  app=").append(it) }
    }

    /** Keeps the saved stop history: old lines first, new ones appended once, newest [max] kept. */
    fun mergeExitLines(existing: List<String>, new: List<String>, max: Int = 200): List<String> {
        val seen = LinkedHashSet<String>()
        for (l in existing) if (l.isNotBlank()) seen += l
        for (l in new) if (l.isNotBlank()) seen += l
        return seen.toList().takeLast(max)
    }

    /** engine-death-<time>.txt files to delete so only the newest [keep] stay. */
    fun deathLogsToDelete(names: List<String>, keep: Int = 2): List<String> =
        names.filter { it.startsWith("engine-death-") && it.endsWith(".txt") }.sorted().dropLast(keep)
}
