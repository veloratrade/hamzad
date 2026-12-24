package com.velora.multiclone.core

import java.security.MessageDigest

/**
 * 0.2.18: automatic crash reports (owner decision: sent without asking each time). A crash of
 * Hamzad or of a copy is saved on the phone; on a later launch, when there is a network, it is
 * filed as an issue in the private repository veloratrade/hamzad-reports.
 *
 * A report holds ONLY: device manufacturer and model, Android version, the OS skin's version
 * (HyperOS/MIUI, One UI, ...), Hamzad's version, the stack trace and the local crash log, all
 * passed through [redact]. No account names, no personal data, nothing from inside a copy's data.
 *
 * Pure logic only (no Android types): signature, redaction, OS-skin parsing, rate limit,
 * create/comment/skip decision, issue text and the pending-file format. Table tests in
 * CrashReportsTest.
 */
object CrashReports {
    const val REPO = "veloratrade/hamzad-reports"
    const val ISSUES_URL = "https://api.github.com/repos/$REPO/issues"

    /**
     * 0.2.20 abuse cap per device (owner: every problem is reported; the cap only keeps a crash
     * loop from getting the shared token rate-limited by GitHub): at most this many NEW issues per
     * rolling [DAY_MS] (automatic + «ارسال گزارش») ...
     */
    const val MAX_NEW_PER_DAY = 30
    /** ... and this many comments. What cannot be posted waits on the phone and is counted. */
    const val MAX_COMMENTS_PER_DAY = 60
    const val DAY_MS = 24L * 60 * 60 * 1000
    const val HOUR_MS = 60L * 60 * 1000

    /** One comment per signature per this interval (any phone); more occurrences are counted meanwhile. */
    const val COMMENT_INTERVAL_MS = HOUR_MS

    /** Frames of the root cause that make the signature. */
    const val SIG_FRAMES = 5

    /** Reports waiting on the phone at most (one file per signature). */
    const val MAX_PENDING = 40

    /** A pending report older than this is dropped unsent. */
    const val MAX_PENDING_AGE_MS = 30L * DAY_MS

    const val MAX_STACK_CHARS = 16_000
    const val MAX_LOG_CHARS = 8_000

    const val LABEL = "crash"
    fun sigLabel(sig: String) = "sig-$sig"
    fun titleMark(sig: String) = "(sig $sig)"

    /** The labels a new crash issue gets (the CI self-test in the release job uses the same). */
    fun labels(sig: String) = listOf(LABEL, sigLabel(sig))

    /** 0.2.20: labels by kind (crash, anr, native, killed, nonfatal; manual reports: "manual"). */
    fun labels(kind: String, sig: String) = listOf(kind.ifEmpty { LABEL }, sigLabel(sig))

    /**
     * 0.2.19 dedupe without labels: if the reports token cannot set labels (GitHub drops them
     * silently for a token without push rights, or answers 422), an issue is still found by the
     * signature mark in its title. true for an issue (not a pull request) whose title holds the
     * exact mark "(sig <sig>)".
     */
    fun titleMatches(title: String, isPullRequest: Boolean, sig: String): Boolean =
        !isPullRequest && SIG_RE.matches(sig) && title.contains(titleMark(sig))

    /** GitHub issue search for the open issue whose title holds the signature mark. */
    fun searchQuery(sig: String): String =
        "repo:$REPO is:issue is:open in:title \"${titleMark(sig)}\""

    /** An issue create refused with this HTTP code is tried once more without labels. */
    fun retryWithoutLabels(code: Int): Boolean = code == 422

    /** The issue a create made has every label the app asked for (else dedupe runs on titles). */
    fun labelsApplied(asked: List<String>, got: List<String>): Boolean = got.containsAll(asked)

    private val SIG_RE = Regex("[0-9a-f]{12}")

    // ---------------------------------------------------------------- on-phone limits (0.2.19)

    /** A pending file larger than this is not read (damaged or not ours) and is deleted. */
    const val MAX_FILE_BYTES = 64 * 1024L

    /** How much of the local crash log's end a crash handler reads (bytes; UTF-8 ≤ 3 per char here). */
    const val LOG_TAIL_BYTES = MAX_LOG_CHARS * 3L

    /** Pending-file names this reporter reads, and its own temporary files. */
    fun isPendingName(name: String) = name.endsWith(".txt") && SIG_RE.matches(name.removeSuffix(".txt"))
    fun isTmpName(name: String) = name.endsWith(".tmp")

    /** What to do with one file in the reports folder at send time. */
    enum class FileAction { READ, DELETE, KEEP }

    /**
     * [sizeBytes] and [ageMs] of a file named [name] in the reports folder: a pending report is
     * read unless it is too big; a temporary file left by a process that died while writing is
     * deleted after an hour; anything else is kept (state file).
     */
    fun fileAction(name: String, sizeBytes: Long, ageMs: Long): FileAction = when {
        isPendingName(name) -> if (sizeBytes in 1..MAX_FILE_BYTES) FileAction.READ else FileAction.DELETE
        isTmpName(name) -> if (ageMs > 60L * 60 * 1000 || ageMs < 0) FileAction.DELETE else FileAction.KEEP
        name.endsWith(".txt") -> FileAction.DELETE
        else -> FileAction.KEEP
    }

    /**
     * The end of the local crash log as read from its last [LOG_TAIL_BYTES] bytes: the first,
     * possibly cut line is dropped when the read did not start at the file's beginning, then at
     * most [max] chars are kept.
     */
    fun logTail(text: String, fromStart: Boolean, max: Int = MAX_LOG_CHARS): String {
        var t = text
        if (!fromStart) {
            val nl = t.indexOf('\n')
            t = if (nl >= 0) t.substring(nl + 1) else ""
        }
        return newestTail(t, max)
    }

    // ---------------------------------------------------------------- signature

    private val FRAME = Regex("""^\s*at\s+([^\s(]+)""")
    private val HEAD = Regex("""^(?:Caused by:\s*)?([A-Za-z_$][\w$]*(?:\.[\w$]+)+)(?::|\s*$)""")
    private val LAMBDA_NO = Regex("""(Lambda|lambda)\$?\d+""")
    private val SYNTH_NO = Regex("\\$\\\$ExternalSynthetic\\w*?(\\d+)")

    /** The exception class and the frames of the root cause (the last "Caused by:" block). */
    fun rootCause(stack: String): Pair<String, List<String>> {
        val lines = stack.lines()
        var start = -1
        for (i in lines.indices) {
            val l = lines[i].trim()
            if (l.startsWith("Caused by:")) start = i
        }
        if (start < 0) start = lines.indexOfFirst { HEAD.containsMatchIn(it.trim()) && !it.trim().startsWith("at ") }
        if (start < 0) return "" to lines.mapNotNull { FRAME.find(it)?.groupValues?.get(1) }
        val cls = HEAD.find(lines[start].trim())?.groupValues?.get(1).orEmpty()
        val frames = ArrayList<String>()
        for (i in start + 1 until lines.size) {
            val l = lines[i].trim()
            if (l.startsWith("Caused by:") || l.startsWith("Suppressed:")) break
            FRAME.find(l)?.let { frames.add(it.groupValues[1]) }
        }
        return cls to frames
    }

    /** One frame without its line number and generated-class numbers (stable across builds). */
    fun normalizeFrame(frame: String): String =
        frame.replace(SYNTH_NO) { it.value.dropLast(it.groupValues[1].length) }
            .replace(LAMBDA_NO) { it.groupValues[1] }

    /**
     * 12 hex chars: SHA-256 of the root cause's exception class and its top [SIG_FRAMES] frames
     * (no messages, no line numbers). The same crash on any phone and any later build gives the
     * same signature.
     */
    fun signature(stack: String): String {
        val (cls, frames) = rootCause(stack)
        val key = (listOf(cls) + frames.take(SIG_FRAMES).map(::normalizeFrame)).joinToString("\n")
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return d.take(6).joinToString("") { "%02x".format(it) }
    }

    // ---------------------------------------------------------------- redaction

    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val URL = Regex("""\b(https?|content|file)://([^\s/?#"'<>]*)[^\s"'<>]*""")
    private val IPV4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val PLUS_NUMBER = Regex("""\+\d{7,}""")
    private val LONG_NUMBER = Regex("""(?<![\w.])\d{9,}(?![\w])""")
    private val FA_NUMBER = Regex("""[۰-۹٠-٩]{6,}""")
    private val LONG_HEX = Regex("""\b[0-9a-fA-F]{16,}\b""")
    private val ACCOUNT = Regex("""(Account\s*\{\s*name=)[^,}]*""")
    private val NAME_KV = Regex("""\b(accountName|account_name|authAccount|userName|username|user|email|phone|password|token)=([^\s,;&}]+)""", RegexOption.IGNORE_CASE)
    private val SHARED = Regex("""(/(?:storage/emulated/\d+|sdcard|storage/[0-9A-F]{4}-[0-9A-F]{4}))/[^\s:'")\]]+""")

    /**
     * Removes what could identify a person from a stack trace or log line: e-mail addresses
     * (account names), Account{name=...}, key=value pairs of accounts/users/tokens, URL paths and
     * queries (host kept), IP addresses, long digit runs (phone numbers, IMEI, ids, Latin and
     * Persian digits), long hex ids, and file names in shared storage (folder root kept).
     */
    fun redact(text: String): String {
        var s = text
        s = ACCOUNT.replace(s) { it.groupValues[1] + "[account]" }
        s = EMAIL.replace(s, "[email]")
        s = URL.replace(s) { "${it.groupValues[1]}://${it.groupValues[2]}/[…]" }
        s = NAME_KV.replace(s) { it.groupValues[1] + "=[redacted]" }
        s = SHARED.replace(s) { it.groupValues[1] + "/[file]" }
        s = IPV4.replace(s, "[ip]")
        s = PLUS_NUMBER.replace(s, "[number]")
        s = LONG_NUMBER.replace(s, "[number]")
        s = FA_NUMBER.replace(s, "[number]")
        s = LONG_HEX.replace(s, "[hex]")
        return s
    }

    /** [text] cut to [max] chars: its head and its tail, marked in the middle. */
    fun clip(text: String, max: Int): String {
        if (text.length <= max) return text
        val mark = "\n…(cut)…\n"
        val head = (max - mark.length) * 2 / 3
        val tail = max - mark.length - head
        return text.substring(0, head) + mark + text.substring(text.length - tail)
    }

    // ---------------------------------------------------------------- OS skin

    /**
     * The OS skin and its version from system properties (as `getprop` prints them), or "" when
     * the phone shows none (stock Android, emulators). Manufacturer decides between names that
     * share a property (ColorOS / realme UI / OxygenOS).
     */
    fun osSkin(props: Map<String, String>, manufacturer: String): String {
        fun p(k: String) = clean(props[k])
        val m = manufacturer.trim().lowercase()
        // Xiaomi / Redmi / POCO: HyperOS (2023+) replaced MIUI
        val hyper = p("ro.mi.os.version.incremental").ifEmpty { p("ro.mi.os.version.name") }
        if (hyper.isNotEmpty()) return "HyperOS $hyper"
        val miui = p("ro.miui.ui.version.name")
        if (miui.isNotEmpty()) {
            val inc = p("ro.build.version.incremental")
            return if (inc.startsWith("V")) "MIUI $miui ($inc)" else "MIUI $miui"
        }
        // Samsung: ro.build.version.oneui = 60100 -> 6.1, 50101 -> 5.1.1
        val oneUi = p("ro.build.version.oneui").toIntOrNull()
        if (oneUi != null && oneUi > 0) {
            val major = oneUi / 10000; val minor = (oneUi / 100) % 100; val patch = oneUi % 100
            return "One UI $major.$minor" + if (patch > 0) ".$patch" else ""
        }
        // Huawei / Honor
        val harmony = p("hw_sc.build.platform.version")
        if (harmony.isNotEmpty()) return "HarmonyOS $harmony"
        val magic = p("ro.build.version.magic")
        if (magic.isNotEmpty()) return magic.replace("MagicUI_", "MagicUI ").replace("MagicOS_", "MagicOS ")
        val emui = p("ro.build.version.emui")
        if (emui.isNotEmpty()) return emui.replace("EmotionUI_", "EMUI ").replace("MagicUI_", "MagicUI ")
        // Oppo / realme / OnePlus
        val realme = p("ro.build.version.realmeui")
        if (realme.isNotEmpty()) return "realme UI ${realme.removePrefix("V")}"
        val oplus = p("ro.build.version.oplusrom").ifEmpty { p("ro.build.version.opporom") }
        if (oplus.isNotEmpty()) {
            val name = when {
                m.contains("realme") -> "realme UI"
                m.contains("oneplus") -> "OxygenOS"
                else -> "ColorOS"
            }
            return "$name ${oplus.removePrefix("V")}"
        }
        // Tecno / Infinix / itel (Transsion): HiOS, XOS, itel OS
        val tranType = p("ro.tranos.type").lowercase()
        val tranVer = p("ro.tranos.version")
        if (tranType.isNotEmpty() || tranVer.isNotEmpty()) {
            val name = when (tranType) {
                "hios" -> "HiOS"; "xos" -> "XOS"; "itel" -> "itel OS"; "" -> "Transsion OS"
                else -> tranType.uppercase()
            }
            return listOf(name, tranVer).filter { it.isNotEmpty() }.joinToString(" ")
        }
        // vivo / iQOO
        val vivo = p("ro.vivo.os.build.display.id")
        if (vivo.isNotEmpty()) return vivo.replace('_', ' ')
        val vivoName = p("ro.vivo.os.name"); val vivoVer = p("ro.vivo.os.version")
        if (vivoName.isNotEmpty()) return listOf(vivoName, vivoVer).filter { it.isNotEmpty() }.joinToString(" ")
        return ""
    }

    /** The system properties [osSkin] reads. */
    val SKIN_PROPS = listOf(
        "ro.mi.os.version.incremental", "ro.mi.os.version.name", "ro.miui.ui.version.name",
        "ro.build.version.incremental", "ro.build.version.oneui", "hw_sc.build.platform.version",
        "ro.build.version.magic", "ro.build.version.emui", "ro.build.version.realmeui",
        "ro.build.version.oplusrom", "ro.build.version.opporom", "ro.tranos.type", "ro.tranos.version",
        "ro.vivo.os.build.display.id", "ro.vivo.os.name", "ro.vivo.os.version",
    )

    private fun clean(v: String?): String =
        v.orEmpty().trim().filter { it in ' '..'~' }.take(60)

    // ---------------------------------------------------------------- rate limit / decision

    /** Sends in the window around [now] (a time far in the future after a clock change counts too). */
    fun recent(sent: List<Long>, now: Long, windowMs: Long = DAY_MS): List<Long> =
        sent.filter { it > now - windowMs && it < now + windowMs }

    /** May one more be sent now ([sent]: this phone's issues, or its comments, with [max] for that list)? */
    fun mayPost(sent: List<Long>, now: Long, max: Int = MAX_NEW_PER_DAY, windowMs: Long = DAY_MS): Boolean =
        recent(sent, now, windowMs).size < max

    enum class Action { CREATE, COMMENT, SKIP }

    /**
     * What to do with a pending report. [openIssue]: an open issue with the same signature exists;
     * [issueUpdatedAt]: its last change (any device), [lastPostedHere]: this phone's last issue or
     * comment for the signature. 0.2.20: a comment at most once per [COMMENT_INTERVAL_MS] per
     * signature; SKIP = not now (the report stays on the phone, its count grows, it is posted later).
     */
    fun decide(openIssue: Boolean, issueUpdatedAt: Long?, lastPostedHere: Long?, now: Long): Action {
        if (!openIssue) return Action.CREATE
        val last = listOfNotNull(issueUpdatedAt, lastPostedHere).maxOrNull() ?: return Action.COMMENT
        return if (now - last >= COMMENT_INTERVAL_MS || last > now + DAY_MS) Action.COMMENT else Action.SKIP
    }

    /** This phone posted for the signature less than [COMMENT_INTERVAL_MS] ago: wait, without asking GitHub. */
    fun waitLocally(lastPostedHere: Long?, now: Long): Boolean =
        lastPostedHere != null && now - lastPostedHere in 0 until COMMENT_INTERVAL_MS

    // ---------------------------------------------------------------- local issue map (0.2.20)

    /**
     * 0.2.20: GitHub's issue list and search can lag right after an issue is created (the 0.2.19
     * release self-test found nothing at once). So the phone remembers signature → issue number
     * for the issues it created or commented on, and a repeat goes straight to that issue (one
     * GET of the issue itself, which does not lag, to check it is still open); only an unknown or
     * closed signature is looked up by label, title mark, then search.
     */
    data class Known(val number: Int, val at: Long)

    /** A remembered issue is trusted this long after it was last used. */
    const val ISSUE_MAP_TTL_MS = 30 * DAY_MS
    const val MAX_ISSUE_MAP = 200

    /** The remembered issue for [sig], or null (none, expired, or its time is from the future). */
    fun knownIssue(map: Map<String, Known>, sig: String, now: Long): Int? =
        map[sig]?.takeIf { now - it.at in 0 until ISSUE_MAP_TTL_MS && it.number > 0 }?.number

    /** [map] after posting to issue [number] for [sig]: expired entries dropped, newest [MAX_ISSUE_MAP] kept. */
    fun remember(map: Map<String, Known>, sig: String, number: Int, now: Long): Map<String, Known> {
        val next = (map - sig).filterValues { now - it.at in 0 until ISSUE_MAP_TTL_MS } + (sig to Known(number, now))
        return next.entries.sortedByDescending { it.value.at }.take(MAX_ISSUE_MAP).associate { it.key to it.value }
    }

    /** [map] without [sig] (its issue was closed or is gone). */
    fun forget(map: Map<String, Known>, sig: String): Map<String, Known> = map - sig

    /** One "sig<TAB>number<TAB>time" line per entry. */
    fun encodeIssueMap(map: Map<String, Known>): String =
        map.entries.joinToString("\n") { "${it.key}\t${it.value.number}\t${it.value.at}" }

    fun decodeIssueMap(text: String?): Map<String, Known> = text.orEmpty().lines().mapNotNull { l ->
        val f = l.split('\t')
        if (f.size != 3 || !SIG_RE.matches(f[0])) return@mapNotNull null
        val n = f[1].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val at = f[2].toLongOrNull() ?: return@mapNotNull null
        f[0] to Known(n, at)
    }.toMap()

    /** Where a pending report goes now. */
    enum class Route { WAIT, KNOWN_ISSUE, LOOK_UP }

    /**
     * WAIT: this phone posted for [sig] within the hour (no GitHub call); KNOWN_ISSUE: check and use
     * the remembered issue; LOOK_UP: find the open issue by label / title / search.
     */
    fun route(map: Map<String, Known>, sig: String, lastPostedHere: Long?, now: Long): Route = when {
        waitLocally(lastPostedHere, now) -> Route.WAIT
        knownIssue(map, sig, now) != null -> Route.KNOWN_ISSUE
        else -> Route.LOOK_UP
    }

    // ---------------------------------------------------------------- issue text

    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val skin: String,
    )

    fun title(report: Pending): String {
        if (report.kind != LABEL) {
            val t = "[${report.kind}] ${report.subject.ifEmpty { report.kind }.replace('\n', ' ')} ${titleMark(report.sig)}"
            return if (t.length <= 200) t else t.take(200 - titleMark(report.sig).length - 2) + "… " + titleMark(report.sig)
        }
        val (cls, frames) = rootCause(report.stack)
        val ex = cls.substringAfterLast('.').ifEmpty { "Crash" }
        val at = frames.firstOrNull()?.let { normalizeFrame(it).split('.').takeLast(2).joinToString(".") }
        val t = "[crash] $ex" + (at?.let { " at $it" } ?: "") + " " + titleMark(report.sig)
        return if (t.length <= 200) t else t.take(200 - titleMark(report.sig).length - 2) + "… " + titleMark(report.sig)
    }

    private fun deviceLines(d: Device, r: Pending): String = buildString {
        append("- Device: ").append(clean(d.manufacturer)).append(' ').append(clean(d.model)).append('\n')
        append("- Android: ").append(clean(d.androidRelease)).append(" (API ").append(d.sdk).append(")\n")
        append("- OS skin: ").append(d.skin.ifEmpty { "-" }).append('\n')
        append("- Hamzad: ").append(clean(r.appVersion)).append(" (").append(r.versionCode).append(")\n")
        append("- Process: ").append(clean(r.process)).append("  thread: ").append(clean(r.thread)).append('\n')
        append("- ").append(if (r.kind == LABEL) "Crashes" else "Occurrences").append(" on this phone since the last report: ").append(r.count).append('\n')
    }

    fun issueBody(d: Device, r: Pending, timeUtc: String): String = buildString {
        append("<!-- hamzad-crash sig=").append(r.sig).append(" -->\n")
        append("Automatic ").append(r.kind).append(" report, signature `").append(r.sig).append("`\n\n")
        append(deviceLines(d, r))
        append("- Time (UTC): ").append(timeUtc).append("\n\n")
        append(if (r.kind == LABEL) "### Stack trace\n```\n" else "### Details\n```\n").append(redact(clip(r.stack, MAX_STACK_CHARS)).trimEnd()).append("\n```\n")
        if (r.log.isNotBlank()) {
            append("\n### Crash log (newest)\n```\n").append(redact(clip(r.log, MAX_LOG_CHARS)).trimEnd()).append("\n```\n")
        }
    }

    fun commentBody(d: Device, r: Pending, timeUtc: String): String = buildString {
        append("Again (signature `").append(r.sig).append("`)\n\n")
        append(deviceLines(d, r))
        append("- Time (UTC): ").append(timeUtc).append("\n\n")
        val top = r.stack.lines().take(30).joinToString("\n")
        append("```\n").append(redact(clip(top, 4000)).trimEnd()).append("\n```\n")
    }

    // ---------------------------------------------------------------- pending file

    /** A crash saved on the phone, waiting to be sent (already redacted when saved). */
    data class Pending(
        val sig: String,
        val time: Long,
        val process: String,
        val thread: String,
        val appVersion: String,
        val versionCode: Int,
        val count: Int,
        val stack: String,
        val log: String,
        /** 0.2.20: crash | anr | native | killed | nonfatal (label and title prefix). */
        val kind: String = LABEL,
        /** 0.2.20: one line for the title of non-crash kinds. */
        val subject: String = "",
        /** 0.2.20: pid of the crashed process (0 = unknown), so its exit record is not reported twice. */
        val pid: Int = 0,
    )

    private const val SEP = "\n\u0000--8<--\n"

    /** The pending report for a crash now: redacted, clipped, signed. */
    fun pending(
        stack: String, log: String, process: String, thread: String,
        appVersion: String, versionCode: Int, time: Long, pid: Int = 0,
    ): Pending {
        val st = redact(clip(stack, MAX_STACK_CHARS))
        return Pending(signature(st), time, redact(process), redact(thread), appVersion, versionCode, 1, st,
            redact(newestTail(log, MAX_LOG_CHARS)), pid = pid)
    }

    /** The same signature crashed again before it was sent: count it, keep the first stack. */
    fun again(old: Pending, time: Long): Pending = old.copy(count = old.count + 1, time = maxOf(old.time, time))

    fun encode(p: Pending): String = buildString {
        append("v=1\n")
        append("sig=").append(p.sig).append('\n')
        append("time=").append(p.time).append('\n')
        append("process=").append(oneLine(p.process)).append('\n')
        append("thread=").append(oneLine(p.thread)).append('\n')
        append("app=").append(oneLine(p.appVersion)).append('\n')
        append("code=").append(p.versionCode).append('\n')
        append("count=").append(p.count).append('\n')
        append("kind=").append(oneLine(p.kind)).append('\n')
        append("subject=").append(oneLine(p.subject)).append('\n')
        append("pid=").append(p.pid)
        append(SEP).append(p.stack).append(SEP).append(p.log)
    }

    fun decode(text: String): Pending? = runCatching {
        val parts = text.split(SEP)
        if (parts.size != 3) return null
        val kv = parts[0].lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        if (kv["v"] != "1") return null
        val sig = kv["sig"]?.takeIf { Regex("[0-9a-f]{12}").matches(it) } ?: return null
        Pending(sig, kv["time"]!!.toLong(), kv["process"].orEmpty(), kv["thread"].orEmpty(), kv["app"].orEmpty(),
            kv["code"]?.toIntOrNull() ?: 0, kv["count"]?.toIntOrNull() ?: 1, parts[1], parts[2],
            kv["kind"]?.takeIf { KIND_RE.matches(it) } ?: LABEL, kv["subject"].orEmpty(), kv["pid"]?.toIntOrNull() ?: 0)
    }.getOrNull()

    private val KIND_RE = Regex("[a-z]{3,12}")

    private fun oneLine(s: String) = s.replace('\n', ' ').replace('\r', ' ').replace("\u0000", "")

    private fun newestTail(text: String, max: Int) = if (text.length <= max) text else text.substring(text.length - max)

    /** Which pending files to drop: over the age limit, then the oldest beyond [MAX_PENDING]. */
    fun toDrop(pending: List<Pending>, now: Long): Set<String> {
        val old = pending.filter { now - it.time > MAX_PENDING_AGE_MS }.map { it.sig }.toSet()
        val rest = pending.filter { it.sig !in old }.sortedByDescending { it.time }
        return old + rest.drop(MAX_PENDING).map { it.sig }
    }
}
