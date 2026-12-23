package com.velora.multiclone.core

/**
 * 0.2.20 «ارسال گزارش» (owner approved): the user sends the current «گزارش خطا» from the report
 * screen as an issue in veloratrade/hamzad-reports (label [LABEL]), with the device model, Android
 * version, OS skin and Hamzad's version.
 *
 * Pure logic only (no Android types), table tests in ManualReportsTest:
 *  - [sanitize]: the same redaction as crash reports ([CrashReports.redact]) and, in the logcat
 *    section, only lines of Hamzad's own tags and of the system's process / package managers
 *    ([KEEP_TAGS]): a copy's own log lines (which can hold what the user does inside it) are
 *    dropped and counted. Package names stay.
 *  - [fit]: caps the report at [MAX_REPORT_CHARS]: the head sections (device lines, «علت‌های توقف»,
 *    «پردازش‌های نسخه‌ها», «آخرین کرش بومی», engine death log) are kept, and the log part after
 *    them («خطاهای ثبت‌شده» + logcat) is trimmed: its oldest lines go first, so the lines nearest
 *    the moment of sending stay. A head that alone is too long is clipped in the middle.
 *  - [title] / [body]: the issue text.
 *  - [buttonState] / [mayQueue]: at most [MAX_PER_DAY] manual reports per device per rolling day,
 *    counted when queued; one at a time.
 */
object ManualReports {
    const val LABEL = "manual"

    /** Manual reports per device per rolling [CrashReports.DAY_MS]. */
    const val MAX_PER_DAY = 3

    /** GitHub caps an issue body at 65 536 chars; the report part stays well below it. */
    const val MAX_REPORT_CHARS = 56_000
    const val MAX_BODY_CHARS = 60_000

    /** Where the report's log part starts (ErrorReport.build's section titles). */
    const val LOG_PART_TITLE = "== خطاهای ثبت‌شده =="
    const val LOGCAT_TITLE = "== logcat =="

    /** Logcat tags kept in a sent report: Hamzad's own (ErrorReport.LOG_TAGS) and system process/package lines. */
    val KEEP_TAGS: Set<String> = (ErrorReport.LOG_TAGS + listOf(
        "ActivityManager", "ActivityTaskManager", "PackageManager", "WindowManager", "Process",
        "Zygote", "libprocessgroup", "lowmemorykiller", "ProcessList", "AppOps", "JobScheduler",
        "WorkManager", "WM-WorkerWrapper", "MultiCloneReport",
    )).toSet()

    // threadtime: "12-23 23:14:48.123  1234  5678 W Tag     : message"
    private val THREADTIME = Regex("""^\s*\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+[VDIWEFA]\s+(.+?)\s*:\s?(.*)$""")

    /** The tag of one threadtime logcat line, or null when the line is not one. */
    fun tagOf(line: String): String? = THREADTIME.find(line)?.groupValues?.get(1)?.trim()

    /**
     * Logcat text with only lines whose tag is in [keep]; "--------- beginning of" markers stay;
     * every other line (other tags, unparsable lines) is dropped. Returns the kept text and the
     * number of dropped lines.
     */
    fun filterLogcat(text: String, keep: Set<String> = KEEP_TAGS): Pair<String, Int> {
        var dropped = 0
        val out = ArrayList<String>()
        for (l in text.lines()) {
            if (l.isBlank()) continue
            if (l.startsWith("--------- beginning of")) { out += l; continue }
            val tag = tagOf(l)
            if (tag != null && tag in keep) out += l else dropped++
        }
        return out.joinToString("\n") to dropped
    }

    /** The report as it is sent: logcat filtered to [KEEP_TAGS], then everything redacted. */
    fun sanitize(report: String): String {
        // the log part's front (titles included) may have been cut by ErrorReport: then everything
        // after its trim mark is filtered like logcat (dropping is safer than leaking a copy's lines)
        val i = report.indexOf(LOGCAT_TITLE)
        val start = when {
            i >= 0 -> i + LOGCAT_TITLE.length
            !report.contains(LOG_PART_TITLE) && report.contains(ErrorReport.TRIM_MARK) ->
                report.lastIndexOf(ErrorReport.TRIM_MARK) + ErrorReport.TRIM_MARK.length
            else -> -1
        }
        val text = if (start < 0) report else {
            val (kept, dropped) = filterLogcat(report.substring(start))
            val note = if (dropped > 0) "\n($dropped log lines of other apps or copies removed)" else ""
            report.substring(0, start) + "\n" + kept.ifEmpty { "(empty)" } + note + "\n"
        }
        return CrashReports.redact(text)
    }

    /**
     * [report] cut to [max] chars: head sections (everything before [LOG_PART_TITLE]) kept, the
     * log part trimmed from its oldest lines (cut at a line start), marked. If the head alone
     * leaves less than [minLog] chars for the log, the head is clipped in the middle to
     * [max] − [minLog].
     */
    fun fit(report: String, max: Int = MAX_REPORT_CHARS, minLog: Int = 4_000): String {
        if (report.length <= max) return report
        val split = logPartStart(report)
        var head = if (split < 0) "" else report.substring(0, split)
        var log = if (split < 0) report else report.substring(split)
        val logRoom = maxOf(minLog, max - head.length).coerceAtMost(max)
        if (head.length > max - logRoom) head = CrashReports.clip(head, max - logRoom)
        val room = max - head.length
        if (log.length > room) log = trimOldest(log, room)
        return head + log
    }

    /**
     * Where the log part of [report] starts: its «خطاهای ثبت‌شده» title, else the logcat title,
     * else (ErrorReport already trimmed the log part from its front, titles included) the last
     * trim mark ErrorReport.newest left, which sits right after the head sections; -1 if none.
     */
    fun logPartStart(report: String): Int {
        report.indexOf(LOG_PART_TITLE).let { if (it >= 0) return it }
        report.indexOf(LOGCAT_TITLE).let { if (it >= 0) return it }
        return report.lastIndexOf(ErrorReport.TRIM_MARK)
    }

    private const val CUT = "…(older log lines removed)…\n"

    /**
     * [log] in at most [max] chars: its first line (the section title) and its newest lines,
     * cut at a line start, with a mark between.
     */
    fun trimOldest(log: String, max: Int): String {
        if (log.length <= max) return log
        val nl = log.indexOf('\n')
        val title = if (nl in 0..200) log.substring(0, nl + 1) else ""
        val keep = max - title.length - CUT.length
        if (keep <= 0) return log.substring(log.length - max)
        var tail = log.substring(log.length - keep)
        val cut = tail.indexOf('\n')
        if (cut in 0 until tail.length - 1) tail = tail.substring(cut + 1)
        return title + CUT + tail
    }

    private fun clean(v: String): String = v.trim().filter { it in ' '..'~' }.take(60)

    fun title(d: CrashReports.Device, appVersion: String, timeUtc: String): String =
        "[manual] Hamzad ${clean(appVersion)} – ${clean(d.manufacturer)} ${clean(d.model)}, Android ${clean(d.androidRelease)} ($timeUtc UTC)"

    /** The issue body: device lines, then the sanitized and fitted report in a code block. */
    fun body(d: CrashReports.Device, appVersion: String, versionCode: Int, timeUtc: String, report: String): String {
        val text = fit(sanitize(report)).replace("```", "'''")
        val out = buildString {
            append("<!-- hamzad-manual -->\n")
            append("Report sent by the user from «گزارش خطا» (ارسال گزارش)\n\n")
            append("- Device: ").append(clean(d.manufacturer)).append(' ').append(clean(d.model)).append('\n')
            append("- Android: ").append(clean(d.androidRelease)).append(" (API ").append(d.sdk).append(")\n")
            append("- OS skin: ").append(d.skin.ifEmpty { "-" }).append('\n')
            append("- Hamzad: ").append(clean(appVersion)).append(" (").append(versionCode).append(")\n")
            append("- Time (UTC): ").append(timeUtc).append("\n\n")
            append("```\n").append(text.trimEnd()).append("\n```\n")
        }
        return if (out.length <= MAX_BODY_CHARS) out else out.substring(0, MAX_BODY_CHARS - 5) + "\n```\n"
    }

    /** The labels a manual report issue gets. */
    fun labels() = listOf(LABEL)

    // ---------------------------------------------------------------- rate limit / button

    /** Reports queued in the rolling day around [now]. */
    fun recent(queued: List<Long>, now: Long): List<Long> = CrashReports.recent(queued, now)

    fun mayQueue(queued: List<Long>, now: Long): Boolean = recent(queued, now).size < MAX_PER_DAY

    /** How many more may be sent today. */
    fun left(queued: List<Long>, now: Long): Int = (MAX_PER_DAY - recent(queued, now).size).coerceAtLeast(0)

    /** What the «ارسال گزارش» button shows. */
    enum class Button {
        /** Build without the reports token (debug / PR): «ارسال گزارش در این نسخه فعال نیست». */
        OFF_IN_BUILD,
        /** A report is waiting to be sent: button disabled, «در صف ارسال». */
        QUEUED,
        /** The day's [MAX_PER_DAY] are used: button disabled. */
        DAILY_LIMIT,
        READY,
    }

    fun buttonState(tokenPresent: Boolean, queuedNow: Boolean, queued: List<Long>, now: Long): Button = when {
        !tokenPresent -> Button.OFF_IN_BUILD
        queuedNow -> Button.QUEUED
        !mayQueue(queued, now) -> Button.DAILY_LIMIT
        else -> Button.READY
    }

    /** Saved queue times ("t1,t2,…"); bad entries dropped. */
    fun decodeTimes(s: String?): List<Long> = s.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }

    /** Queue times to keep: the rolling day only. */
    fun encodeTimes(queued: List<Long>, now: Long): String = recent(queued, now).joinToString(",")
}
