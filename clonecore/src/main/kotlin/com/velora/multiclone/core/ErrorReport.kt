package com.velora.multiclone.core

/** Builds the plain-text «گزارش خطا» the user can copy or share. */
object ErrorReport {
    /** Logcat tags always kept at every level; everything else only at warning or above. */
    val LOG_TAGS = listOf(
        "MultiCloneEngine", "MultiCloneApp", "MultiCloneCrash", "BlackBoxCore", "GmsCore",
        "AndroidRuntime", "DEBUG", "libc",
        // 0.2.15: engine link, restore and keep-alive lines (info level).
        "MultiCloneLink", "MultiCloneRestore", "MultiCloneKeep", "MultiCloneProc",
        // 0.2.21: copy launch path (proxy fallback in a copy, launch watch in Hamzad).
        "MultiCloneLaunch", "ProxyActivity",
    )

    /** Arguments for `logcat` reading this app's own recent log. */
    fun logcatArgs(lines: Int = 3000): List<String> =
        listOf("logcat", "-d", "-v", "threadtime", "-t", lines.toString()) +
            LOG_TAGS.map { "$it:V" } + "*:W"

    const val MAX_CHARS = 120_000

    /** 0.2.15: caps of the stop-cause sections, which stay whole when the report is trimmed. */
    const val MAX_EXITS_CHARS = 12_000
    const val MAX_DEATH_LOG_CHARS = 30_000

    /**
     * [exits]: «علت‌های توقف» (why processes of the app stopped, from Android's exit history),
     * [engineDeathLog]: «لاگ لحظه‌ی توقف موتور» (log saved when the engine server last died).
     * Both sit right after the header and are never cut by the length limit; the error log and
     * logcat after them are trimmed from their oldest part.
     */
    fun build(
        header: Map<String, String>,
        initError: String?,
        crashLog: String?,
        logcat: String?,
        maxChars: Int = MAX_CHARS,
        exits: String? = null,
        engineDeathLog: String? = null,
        processes: String? = null,
        nativeCrash: String? = null,
    ): String {
        val head = StringBuilder()
        head.append("گزارش خطای همزاد\n")
        for ((k, v) in header) head.append(k).append(": ").append(v).append('\n')
        if (!initError.isNullOrBlank()) {
            head.append("\n== خطای راه‌اندازی موتور ==\n").append(initError.trim()).append('\n')
        }
        if (exits != null) {
            head.append("\n== علت‌های توقف ==\n")
            head.append(firstLines(exits.trim(), MAX_EXITS_CHARS).ifEmpty { "(اندروید توقفی ثبت نکرده)" }).append('\n')
        }
        // 0.2.17: copy processes running now (count, cached ones, app in each) and the digest of
        // the newest native crash of a copy
        if (processes != null) {
            head.append("\n== پردازش‌های نسخه‌ها ==\n")
            head.append(newest(processes.trim(), MAX_EXITS_CHARS).ifEmpty { "(هیچ)" }).append('\n')
        }
        if (nativeCrash != null) {
            head.append("\n== آخرین کرش بومی ==\n")
            head.append(newest(nativeCrash.trim(), MAX_EXITS_CHARS).ifEmpty { "(کرش بومی ثبت نشده)" }).append('\n')
        }
        if (engineDeathLog != null) {
            head.append("\n== لاگ لحظه‌ی توقف موتور ==\n")
            head.append(newest(engineDeathLog.trim(), MAX_DEATH_LOG_CHARS).ifEmpty { "(توقفی از موتور ثبت نشده)" }).append('\n')
        }
        val body = StringBuilder()
        body.append("\n== خطاهای ثبت‌شده ==\n")
        body.append(crashLog?.trim()?.ifEmpty { null } ?: "(خطایی ثبت نشده)").append('\n')
        body.append("\n== logcat ==\n")
        body.append(logcat?.trim()?.ifEmpty { null } ?: "(خالی)").append('\n')
        if (exits == null && engineDeathLog == null) return tail(head.toString() + body, maxChars)
        val room = maxChars - head.length
        if (room <= 200) return tail(head.toString() + body, maxChars)
        return head.toString() + newest(body.toString(), room)
    }

    /** The mark [newest] puts where it dropped the oldest part (0.2.20: also read by ManualReports.fit). */
    const val TRIM_MARK = "…(بخشی حذف شد)…"

    /** The newest [maxChars] of [text], marked when something was dropped. */
    fun newest(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val mark = TRIM_MARK + "\n"
        return mark + text.substring(text.length - (maxChars - mark.length))
    }

    /**
     * 0.2.21: for a section listed newest first («علت‌های توقف»): keeps its first lines (cut at a
     * line end) and marks the older ones as removed. 0.2.20 kept the end of this section, which
     * dropped the newest exits (owner's issue #3 / #4 showed only 2026-12-23 exits).
     */
    fun firstLines(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val mark = "\n" + OLDER_REMOVED
        var cut = text.lastIndexOf('\n', maxChars - mark.length)
        if (cut <= 0) cut = maxChars - mark.length
        return text.substring(0, cut) + mark
    }

    const val OLDER_REMOVED = "…(قدیمی‌ترها حذف شد)…"

    /** Keeps the head (device info) and the newest part when the text is too long. */
    fun tail(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val head = text.substring(0, minOf(2_000, maxChars / 4))
        val keep = maxChars - head.length - 40
        return head + "\n…(بخشی حذف شد)…\n" + text.substring(text.length - keep)
    }

    /** Trims a rolling log file's content to its newest [maxChars]. */
    fun rotate(existing: String, maxChars: Int): String =
        if (existing.length <= maxChars) existing else existing.substring(existing.length - maxChars)

    /** One crash entry for the local log. */
    fun crashEntry(time: String, process: String, thread: String, stack: String): String =
        "---- $time  process=$process  thread=$thread\n${stack.trimEnd()}\n"

    /** Persian one-liner for an error shown on screen. */
    fun userMessage(t: String?): String {
        val m = t?.trim().orEmpty()
        return if (m.isEmpty()) "خطای نامشخص" else m.take(200)
    }
}
