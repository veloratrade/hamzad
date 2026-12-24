package com.velora.multiclone.core

import java.security.MessageDigest

/**
 * 0.2.20 (owner): every problem the app has is reported automatically, not only Java crashes.
 * Pure part (no Android types; table tests in ProblemReportsTest):
 *
 *  - Android's exit history (ApplicationExitInfo, Android 11+): which exits are reported
 *    ([classify] / [newExits]): ANR, native crash, crash, initialization failure, excessive
 *    resource use; low-memory / "other" kills only of the engine ":black" or of a copy process
 *    that was in the foreground (importance ≤ [FOREGROUND_IMPORTANCE]). User stops, package
 *    updates (killDueToPackageUpdate) and empty / cached-process kills are never reported. A crash
 *    whose Java stack was already saved by the crash handler (same pid) is not reported twice.
 *  - last-seen tracking ([newExits] / [nextLastSeen]): only exits newer than the newest one already
 *    handled; on the first run, the last [FIRST_RUN_WINDOW_MS] only.
 *  - signatures ([exitSignature], [nonFatalSignature]): stable across phones and builds (no pids,
 *    numbers, addresses); ANR by the main thread's top frames, native crash by the libraries /
 *    functions of its tombstone digest, kills by process role + reason + normalized description.
 *  - the report text ([exitPending], [nonFatalPending]), redacted with [CrashReports.redact].
 *
 * Sending, dedupe (label / title mark → comment, at most one per signature per hour) and the
 * per-phone abuse cap are the same as for crashes ([CrashReports]).
 */
object ProblemReports {
    // ApplicationExitInfo.REASON_*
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

    fun reasonName(reason: Int): String = when (reason) {
        REASON_EXIT_SELF -> "EXIT_SELF"; REASON_SIGNALED -> "SIGNALED"; REASON_LOW_MEMORY -> "LOW_MEMORY"
        REASON_CRASH -> "CRASH"; REASON_CRASH_NATIVE -> "CRASH_NATIVE"; REASON_ANR -> "ANR"
        REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"; REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"; REASON_USER_REQUESTED -> "USER_REQUESTED"
        REASON_USER_STOPPED -> "USER_STOPPED"; REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"; REASON_OTHER -> "OTHER"
        else -> "UNKNOWN"
    }

    /** Report kinds = issue labels and title prefixes. */
    enum class Kind(val label: String) {
        CRASH("crash"), ANR("anr"), NATIVE("native"), KILLED("killed"), NONFATAL("nonfatal"), MANUAL("manual")
    }

    enum class Role { MAIN, ENGINE, COPY, OTHER }

    /** ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE (125) and VISIBLE (200) included. */
    const val FOREGROUND_IMPORTANCE = 200

    /** 0.2.21: a process in use: foreground, visible, perceptible or running a service (SERVICE = 300). */
    const val IN_USE_IMPORTANCE = 300

    /** First run (nothing seen yet): only exits of the last day. */
    const val FIRST_RUN_WINDOW_MS = CrashReports.DAY_MS

    /** Descriptions of exits that are never problems (case-insensitive substrings). */
    val IGNORED_DESCRIPTIONS = listOf(
        "killDueToPackageUpdate", "package update", "pkg update", "installPackage", "replace package",
        "too many empty", "empty #", "too many cached", "cached #", "trim empty", "excessive empty",
        "remove task", "user request", "stop user", "force stop", "forceStop",
    )

    /** One exit record as Android gives it (ApplicationExitInfo). */
    data class Exit(
        val pid: Int,
        val processName: String,
        val reason: Int,
        val importance: Int,
        val timestamp: Long,
        val description: String? = null,
        val status: Int = 0,
    )

    private val COPY_SLOT = Regex("""p\d+""")

    fun role(processName: String, hostPackage: String): Role = when {
        processName == hostPackage -> Role.MAIN
        processName == "$hostPackage:black" -> Role.ENGINE
        processName.startsWith("$hostPackage:") && COPY_SLOT.matches(processName.removePrefix("$hostPackage:")) -> Role.COPY
        else -> Role.OTHER
    }

    /** The kind an exit is reported as, or null when it is not reported. */
    fun classify(e: Exit, hostPackage: String): Kind? {
        val d = e.description.orEmpty().lowercase()
        if (IGNORED_DESCRIPTIONS.any { d.contains(it.lowercase()) }) return null
        return when (e.reason) {
            REASON_ANR -> Kind.ANR
            REASON_CRASH_NATIVE -> Kind.NATIVE
            REASON_CRASH, REASON_INITIALIZATION_FAILURE -> Kind.CRASH
            REASON_EXCESSIVE_RESOURCE_USAGE -> Kind.KILLED
            // 0.2.21 (owner: every unexpected shutdown of Hamzad, the engine or a copy): Hamzad's
            // own process and copies are reported while in use (foreground, visible or running a
            // service: importance <= 300); cached ones being trimmed are normal.
            REASON_LOW_MEMORY, REASON_OTHER -> when (role(e.processName, hostPackage)) {
                Role.ENGINE -> Kind.KILLED
                Role.MAIN, Role.COPY -> if (e.importance in 1..IN_USE_IMPORTANCE) Kind.KILLED else null
                else -> null
            }
            // killed by a signal (an OEM task killer / "deep sleep"): the engine and Hamzad in use.
            // Not copies: the engine itself stops copies this way («توقف», delete, restart).
            REASON_SIGNALED -> when (role(e.processName, hostPackage)) {
                Role.ENGINE, Role.MAIN -> if (e.importance in 1..IN_USE_IMPORTANCE) Kind.KILLED else null
                else -> null
            }
            else -> null
        }
    }

    /**
     * Exits to report now, oldest first: newer than [lastSeen] (first run: the last
     * [FIRST_RUN_WINDOW_MS]), reported kinds only, and not a crash whose Java stack the crash
     * handler already saved ([javaCrashPids]).
     */
    fun newExits(exits: List<Exit>, lastSeen: Long?, now: Long, hostPackage: String, javaCrashPids: Set<Int> = emptySet()): List<Pair<Exit, Kind>> {
        val since = lastSeen ?: (now - FIRST_RUN_WINDOW_MS)
        return exits.filter { it.timestamp > since }.sortedBy { it.timestamp }.mapNotNull { e ->
            val k = classify(e, hostPackage) ?: return@mapNotNull null
            if (k == Kind.CRASH && e.reason == REASON_CRASH && e.pid in javaCrashPids) null else e to k
        }
    }

    /** The newest exit time handled ([lastSeen] or later; never back in time). */
    fun nextLastSeen(exits: List<Exit>, lastSeen: Long?): Long? {
        val newest = exits.maxOfOrNull { it.timestamp }
        return listOfNotNull(lastSeen, newest).maxOrNull()
    }

    // ---------------------------------------------------------------- traces

    private val FRAME = Regex("""^\s*at\s+([^\s(]+)""")

    /** The "main" thread's frames of an ANR trace (Android's traces.txt format). */
    fun anrMainFrames(trace: String): List<String> {
        val lines = trace.lines()
        val start = lines.indexOfFirst { it.startsWith("\"main\"") }
        if (start < 0) return emptyList()
        val out = ArrayList<String>()
        for (i in start + 1 until lines.size) {
            val l = lines[i]
            if (l.isBlank()) break
            FRAME.find(l)?.let { out += it.groupValues[1] }
        }
        return out
    }

    /**
     * The part of an ANR trace that matters, at most [max] chars: its head (until the first
     * thread, "Subject:" etc.) and the "main" thread block, then the other threads clipped.
     */
    fun anrExcerpt(trace: String, max: Int = 12_000): String {
        val lines = trace.lines()
        val firstThread = lines.indexOfFirst { it.startsWith("\"") }.let { if (it < 0) lines.size else it }
        val head = lines.take(minOf(firstThread, 40)).joinToString("\n")
        val main = lines.indexOfFirst { it.startsWith("\"main\"") }
        val mainBlock = if (main < 0) "" else lines.drop(main).takeWhile { it.isNotBlank() }.take(120).joinToString("\n")
        val rest = if (main < 0) lines.drop(firstThread).joinToString("\n") else ""
        val text = listOf(head, mainBlock, rest).filter { it.isNotBlank() }.joinToString("\n\n")
        return CrashReports.clip(text, max)
    }

    private val LIB = Regex("""([\w.\-]+\.(?:so|oat|odex|apk))(?:\s*\(([^+\s()]+(?:\(\))?))?""")

    /** "lib.so!function" (or the library alone) for each library frame of a native-crash digest, in order, distinct. */
    fun nativeFrames(digest: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (l in digest) {
            for (m in LIB.findAll(l)) {
                val fn = m.groupValues[2]
                out += if (fn.isEmpty()) m.groupValues[1] else m.groupValues[1] + "!" + fn
            }
        }
        return out.toList()
    }

    private val DIGITS = Regex("""\d+""")
    private val HEX = Regex("""\b0x[0-9a-fA-F]+\b|\b[0-9a-fA-F]{8,}\b""")
    private val SPACES = Regex("""\s+""")

    /** A description without numbers, hex ids and extra spaces (the same problem on any phone). */
    fun normalize(text: String?): String =
        text.orEmpty().replace(HEX, "#").replace(DIGITS, "#").replace(SPACES, " ").trim().take(160)

    private fun sha12(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }

    /**
     * Signature of an exit: kind, process role, the copy's app (if known), reason, and — ANR: the
     * main thread's top 5 frames; native: the top 5 library frames; otherwise (or when the trace
     * gives none) the normalized description.
     */
    fun exitSignature(kind: Kind, e: Exit, hostPackage: String, app: String?, anrTrace: String? = null, nativeDigest: List<String> = emptyList()): String {
        val where = when (kind) {
            Kind.ANR -> anrMainFrames(anrTrace.orEmpty()).take(5).map(CrashReports::normalizeFrame)
            Kind.NATIVE -> nativeFrames(nativeDigest).take(5)
            else -> emptyList()
        }.ifEmpty { listOf(normalize(e.description)) }
        val key = listOf("exit", kind.label, role(e.processName, hostPackage).name, app.orEmpty(), reasonName(e.reason)) + where
        return sha12(key.joinToString("\n"))
    }

    fun nonFatalSignature(event: String, detail: String): String =
        sha12(listOf("nonfatal", event, normalize(detail.lineSequence().firstOrNull())).joinToString("\n"))

    private fun processLabel(e: Exit, hostPackage: String, app: String?): String = when (role(e.processName, hostPackage)) {
        Role.MAIN -> "app"
        Role.ENGINE -> "engine :black"
        Role.COPY -> "copy " + (app ?: e.processName.removePrefix(hostPackage))
        Role.OTHER -> e.processName.removePrefix(hostPackage)
    }

    /** One title line: "ANR in engine :black at a.B.c", "killed: copy com.x (LOW_MEMORY)". */
    fun exitSubject(kind: Kind, e: Exit, hostPackage: String, app: String?, anrTrace: String? = null, nativeDigest: List<String> = emptyList()): String {
        val who = processLabel(e, hostPackage, app)
        return when (kind) {
            Kind.ANR -> "ANR in $who" + (anrMainFrames(anrTrace.orEmpty()).firstOrNull()?.let { " at " + CrashReports.normalizeFrame(it).split('.').takeLast(2).joinToString(".") } ?: "")
            Kind.NATIVE -> "native crash in $who" + (nativeFrames(nativeDigest).firstOrNull()?.let { " in $it" } ?: "")
            Kind.CRASH -> "${reasonName(e.reason).lowercase().replace('_', ' ')} in $who"
            else -> "$who stopped (${reasonName(e.reason)})" + (normalize(e.description).takeIf { it.isNotEmpty() }?.let { ": " + it.take(60) } ?: "")
        }
    }

    /** The details block of an exit report (before redaction). */
    fun exitDetails(kind: Kind, e: Exit, hostPackage: String, app: String?, timeUtc: String, trace: String?): String = buildString {
        append("Exit reason: ").append(reasonName(e.reason)).append(" (").append(e.reason).append(")  status=").append(e.status).append('\n')
        append("Process: ").append(e.processName.removePrefix(hostPackage).ifEmpty { "(main)" })
            .append("  role=").append(role(e.processName, hostPackage).name.lowercase())
        if (app != null) append("  app=").append(app)
        append('\n')
        append("Importance: ").append(e.importance).append('\n')
        append("Exit time (UTC): ").append(timeUtc).append('\n')
        append("Description: ").append(e.description.orEmpty().ifEmpty { "-" }).append('\n')
        if (!trace.isNullOrBlank()) {
            append('\n').append(if (kind == Kind.ANR) "ANR trace (main thread first):" else "Tombstone digest:").append('\n')
            append(trace.trimEnd()).append('\n')
        }
    }

    /**
     * The pending report of an exit: [trace] = ANR excerpt or native digest text (already trimmed),
     * everything redacted. [log] = end of Hamzad's local log.
     */
    fun exitPending(
        kind: Kind, e: Exit, hostPackage: String, app: String?, trace: String?, nativeDigest: List<String>,
        timeUtc: String, log: String, appVersion: String, versionCode: Int,
    ): CrashReports.Pending {
        val sig = exitSignature(kind, e, hostPackage, app, if (kind == Kind.ANR) trace else null, nativeDigest)
        val details = CrashReports.redact(CrashReports.clip(exitDetails(kind, e, hostPackage, app, timeUtc, trace), CrashReports.MAX_STACK_CHARS))
        return CrashReports.Pending(
            sig, e.timestamp, CrashReports.redact(e.processName), "-", appVersion, versionCode, 1, details,
            CrashReports.redact(CrashReports.logTail(log, fromStart = true)),
            kind = kind.label,
            subject = CrashReports.redact(exitSubject(kind, e, hostPackage, app, if (kind == Kind.ANR) trace else null, nativeDigest)),
            pid = e.pid,
        )
    }

    /** Known non-fatal events (subject words). */
    object Event {
        const val RESTORE_FAILED = "engine-restore-failed"
        const val RESTORE_GAVE_UP = "engine-restore-gave-up"
        const val LAUNCH_FAILED = "copy-launch-failed"
        const val PICKER_EMPTY = "picker-empty"
        /** 0.2.21: «اجرا» on a copy ended with Hamzad's own screen in front, the copy never shown (LaunchCheck). */
        const val LAUNCH_SHOWED_HOST = "copy-launch-showed-host"
        /** 0.2.21: the automatic backup to Drive did not finish (not for lack of network). */
        const val AUTO_BACKUP_FAILED = "auto-backup-failed"
        /** 0.2.21: the automatic restore after sign-in did not finish (not for lack of network). */
        const val AUTO_RESTORE_FAILED = "auto-restore-failed"
        /** 0.2.21: Google sign-in / Drive permission failed (not cancelled by the user). */
        const val SIGN_IN_FAILED = "sign-in-failed"
        /** 0.2.21: a background job (WorkManager worker) threw. */
        const val WORKER_FAILED = "worker-failed"
        /** 0.2.21: deleting a copy failed in the engine. */
        const val DELETE_FAILED = "copy-delete-failed"
    }

    /** The pending report of a non-fatal event ([detail]: first line = what happened, rest = context). */
    fun nonFatalPending(
        event: String, detail: String, process: String, time: Long, log: String, appVersion: String, versionCode: Int,
    ): CrashReports.Pending {
        val d = CrashReports.redact(CrashReports.clip(detail, CrashReports.MAX_STACK_CHARS))
        val first = d.lineSequence().firstOrNull().orEmpty().take(100)
        return CrashReports.Pending(
            nonFatalSignature(event, d), time, CrashReports.redact(process), "-", appVersion, versionCode, 1,
            "Event: $event\n$d", CrashReports.redact(CrashReports.logTail(log, fromStart = true)),
            kind = Kind.NONFATAL.label, subject = "$event: $first".trimEnd(':', ' '),
        )
    }

    // ---------------------------------------------------------------- java-crash pids

    const val MAX_JAVA_PIDS = 50

    /** The saved list of crashed pids after [pid] crashed (newest [MAX_JAVA_PIDS], one per line). */
    fun addPid(saved: String?, pid: Int): String =
        (pidsOf(saved) - pid + pid).takeLast(MAX_JAVA_PIDS).joinToString("\n")

    fun pidsOf(saved: String?): List<Int> = saved.orEmpty().lines().mapNotNull { it.trim().toIntOrNull()?.takeIf { p -> p > 0 } }
}
