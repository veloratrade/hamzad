package com.velora.multiclone.core

/**
 * 0.2.21 (owner, Samsung A26 / Android 17, 0.2.20: "tapping a copy opens Hamzad itself"). After a
 * copy launch that the engine reported as started, Hamzad watches for [WATCH_MS]: whether any
 * process of that copy came to the foreground, and whether Hamzad's own screen is in front again.
 * Ending on Hamzad's screen without the copy ever in front is reported automatically as a
 * non-fatal event ([ProblemReports.Event.LAUNCH_SHOWED_HOST]) with the launch details. Pure;
 * table test in LaunchCheckTest.
 */
object LaunchCheck {
    const val WATCH_MS = 8_000L
    const val POLL_MS = 400L

    /** ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND. */
    const val IMPORTANCE_FOREGROUND = 100

    enum class Verdict {
        /** The copy was in front at some point: launched (the user may have come back since). */
        OK,
        /** Hamzad's own screen is in front and the copy never was: the reported case. */
        SHOWED_HOST,
        /** Neither (e.g. the user went to the launcher): nothing is reported. */
        UNKNOWN,
    }

    /**
     * [copyWasForeground]: a process of the copy was IMPORTANCE_FOREGROUND during the watch;
     * [hostResumedAfterLaunch]: one of Hamzad's own screens was resumed after the launch call;
     * [hostInFrontNow]: one of them is resumed at the end of the watch.
     */
    fun verdict(copyWasForeground: Boolean, hostResumedAfterLaunch: Boolean, hostInFrontNow: Boolean): Verdict = when {
        copyWasForeground -> Verdict.OK
        hostResumedAfterLaunch && hostInFrontNow -> Verdict.SHOWED_HOST
        else -> Verdict.UNKNOWN
    }

    /**
     * Whether the running process [pid] belongs to the copy [pkg]@[userId], by the engine's
     * process map (procs.txt lines). A pid not in the map is not the copy's.
     */
    fun isCopyProcess(pid: Int, pkg: String, userId: Int, map: List<String>): Boolean {
        val e = CopyProcesses.appFor(pid, map) ?: return false
        return e.packageName == pkg && e.userId == userId
    }

    /** The redacted detail of the report: first line = the signature. */
    fun detail(
        pkg: String, userId: Int, launchComponent: String?, launchResult: String, sdk: Int, source: String,
        copyProcesses: List<String>, hostTop: String?, proxyFallback: List<String>, elapsedMs: Long,
        extra: List<String> = emptyList(),
    ): String = buildString {
        append("copy launch showed Hamzad instead of the copy (source=").append(source).append(")\n")
        append("app=").append(pkg).append(" slot=").append(userId).append(" sdk=").append(sdk).append('\n')
        append("launch component=").append(launchComponent ?: "?").append(" result=").append(launchResult).append('\n')
        append("watched ms=").append(elapsedMs).append('\n')
        append("Hamzad screen in front=").append(hostTop ?: "?").append('\n')
        append("copy processes seen=").append(if (copyProcesses.isEmpty()) "none" else copyProcesses.joinToString(", ")).append('\n')
        append("proxy fallback in copy=").append(if (proxyFallback.isEmpty()) "none" else proxyFallback.takeLast(5).joinToString(" | "))
        for (l in extra) append('\n').append(l)
    }
}
