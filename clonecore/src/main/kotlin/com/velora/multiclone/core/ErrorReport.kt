package com.velora.multiclone.core

/** Builds the plain-text «گزارش خطا» the user can copy or share. */
object ErrorReport {
    /** Logcat tags always kept at every level; everything else only at warning or above. */
    val LOG_TAGS = listOf(
        "MultiCloneEngine", "MultiCloneApp", "MultiCloneCrash", "BlackBoxCore", "GmsCore",
        "AndroidRuntime", "DEBUG", "libc",
    )

    /** Arguments for `logcat` reading this app's own recent log. */
    fun logcatArgs(lines: Int = 3000): List<String> =
        listOf("logcat", "-d", "-v", "threadtime", "-t", lines.toString()) +
            LOG_TAGS.map { "$it:V" } + "*:W"

    const val MAX_CHARS = 120_000

    fun build(
        header: Map<String, String>,
        initError: String?,
        crashLog: String?,
        logcat: String?,
        maxChars: Int = MAX_CHARS,
    ): String {
        val sb = StringBuilder()
        sb.append("گزارش خطای چندتایی\n")
        for ((k, v) in header) sb.append(k).append(": ").append(v).append('\n')
        if (!initError.isNullOrBlank()) {
            sb.append("\n== خطای راه‌اندازی موتور ==\n").append(initError.trim()).append('\n')
        }
        sb.append("\n== خطاهای ثبت‌شده ==\n")
        sb.append(crashLog?.trim()?.ifEmpty { null } ?: "(خطایی ثبت نشده)").append('\n')
        sb.append("\n== logcat ==\n")
        sb.append(logcat?.trim()?.ifEmpty { null } ?: "(خالی)").append('\n')
        return tail(sb.toString(), maxChars)
    }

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
