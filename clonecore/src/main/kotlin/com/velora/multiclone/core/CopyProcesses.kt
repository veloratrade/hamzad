package com.velora.multiclone.core

/**
 * 0.2.17: which app ran in which copy process, for «گزارش خطا».
 *
 * Android's exit history names only the slot process (":p13"), so a 0.2.15 phone report could not
 * say which copy was ended for memory or crashed natively. The engine server writes one line per
 * copy process it starts (files/engine/procs.txt); the report joins it by pid.
 */
object CopyProcesses {
    data class Entry(val pid: Int, val slot: String, val userId: Int, val packageName: String, val processName: String) {
        /** "com.whatsapp/com.whatsapp:push@3" */
        val label: String get() = "$processName@$userId".let { if (processName.startsWith(packageName)) it else "$packageName/$it" }
    }

    const val MAX_ENTRIES = 300

    fun encode(e: Entry): String = listOf(e.pid, e.slot, e.userId, e.packageName, e.processName).joinToString("\t")

    fun decode(line: String): Entry? {
        val f = line.split('\t')
        if (f.size != 5) return null
        val pid = f[0].toIntOrNull() ?: return null
        val user = f[2].toIntOrNull() ?: return null
        if (f[3].isBlank() || f[4].isBlank()) return null
        return Entry(pid, f[1], user, f[3], f[4])
    }

    /** Existing lines plus [new] ones not there yet (same pid + process), newest [MAX_ENTRIES] kept. */
    fun merge(existing: List<String>, new: List<Entry>, max: Int = MAX_ENTRIES): List<String> {
        val out = LinkedHashMap<String, String>()
        for (l in existing) decode(l)?.let { out["${it.pid}/${it.processName}"] = l }
        for (e in new) {
            val k = "${e.pid}/${e.processName}"
            if (k !in out) out[k] = encode(e)
        }
        return out.values.toList().takeLast(max)
    }

    /** The newest entry for [pid] (pids are reused; the newest line wins). */
    fun appFor(pid: Int, lines: List<String>): Entry? = lines.asReversed().firstNotNullOfOrNull { l -> decode(l)?.takeIf { it.pid == pid } }

    /** One running process of the app for the report section «پردازش‌های نسخه‌ها». */
    data class Running(val processName: String, val pid: Int, val importance: Int)

    /**
     * Lines of «پردازش‌های نسخه‌ها»: a Persian summary line (count, how many Android ranks as
     * cached = importance >= 400, which it may end any time), then one line per copy process.
     */
    fun reportLines(hostPackage: String, running: List<Running>, map: List<String>): String {
        val copies = running.filter { it.processName.startsWith("$hostPackage:p") }.sortedBy { it.processName.removePrefix("$hostPackage:p").toIntOrNull() ?: 999 }
        val cached = copies.count { it.importance >= 400 }
        val sb = StringBuilder()
        sb.append("پردازش نسخه‌ها: ").append(PersianDigits.toPersian(copies.size))
            .append("، در حالت کش (قابل بستن): ").append(PersianDigits.toPersian(cached)).append('\n')
        for (r in copies) {
            val app = appFor(r.pid, map)
            sb.append(r.processName.removePrefix(hostPackage)).append("  pid=").append(r.pid)
                .append("  importance=").append(r.importance)
            if (app != null) sb.append("  app=").append(app.label)
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }
}

/**
 * 0.2.17: a readable digest of a native crash's tombstone. Android 11+ hands the app the tombstone
 * of its own natively crashed process (ApplicationExitInfo.getTraceInputStream, a protobuf on
 * Android 12+, text before). The digest keeps the printable strings that say where it crashed:
 * the signal / abort message and the library frames.
 */
object NativeCrash {
    private val INTERESTING = listOf(".so", ".apk", ".oat", ".odex", "signal", "SIG", "Abort", "abort", "Cause", "fault", "webview", "WebView", "chromium")

    /** Printable ASCII/UTF-8 runs of at least [minLen] characters, in order. */
    fun strings(bytes: ByteArray, minLen: Int = 6): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun end() {
            if (cur.length >= minLen) out += cur.toString()
            cur.setLength(0)
        }
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) cur.append(c.toChar()) else end()
        }
        end()
        return out
    }

    /** At most [max] distinct interesting lines, first ones first. */
    fun digest(bytes: ByteArray, max: Int = 30): List<String> {
        val seen = LinkedHashSet<String>()
        for (s in strings(bytes)) {
            val t = s.trim()
            if (t.length > 300) continue
            if (INTERESTING.any { t.contains(it) }) seen += t
            if (seen.size >= max) break
        }
        return seen.toList()
    }

    /** native-<time>-<pid>.txt files to delete so only the newest [keep] stay. */
    fun filesToDelete(names: List<String>, keep: Int = 3): List<String> =
        names.filter { it.startsWith("native-") && it.endsWith(".txt") }.sorted().dropLast(keep)

    /** Process state summary bytes as text, or null when they are not readable text (WebView writes binary there). */
    fun readableSummary(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        val printable = bytes.count { val c = it.toInt() and 0xff; c in 0x20..0x7e || c >= 0x80 }
        if (printable * 10 < bytes.size * 9) {
            val s = strings(bytes, 4).joinToString(" ").take(100)
            return s.ifEmpty { null }
        }
        return String(bytes, Charsets.UTF_8).filter { !it.isISOControl() }.take(100).ifEmpty { null }
    }
}
