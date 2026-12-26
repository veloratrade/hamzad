package com.velora.multiclone

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.velora.multiclone.core.CrashReports
import com.velora.multiclone.core.ProblemReports
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * 0.2.18 automatic crash reports (owner decision; see [CrashReports] for what a report holds).
 *
 * - Every process (Hamzad's screens, the engine ":black", each copy's process) saves an uncaught
 *   crash as one small file per signature in Hamzad's own files dir ([save], called from CrashLog).
 * - Hamzad's main process schedules [SendWorker] at start ([schedule]); WorkManager runs it when a
 *   network is there. It files each report as an issue in veloratrade/hamzad-reports, or comments
 *   on the open issue with the same signature (0.2.20: at most once an hour per signature; the
 *   remembered signature → issue map avoids GitHub's list/search lag), within the per-phone abuse
 *   cap ([CrashReports.MAX_NEW_PER_DAY] new issues, [CrashReports.MAX_COMMENTS_PER_DAY] comments a
 *   day). 0.2.20: also ANR / native crash / kill exits ([ExitReports]) and non-fatal problems
 *   ([NonFatal]); an hourly job reads the exit history and sends what waits.
 * - Sending paths (0.2.22 owner decision): the owner's PRIVATE test build carries the reports
 *   token (BuildConfig.HAMZAD_REPORTS_TOKEN, injected by CI only for that artifact, never to be
 *   shared/published) and files issues directly. The PUBLIC release build carries no GitHub
 *   credential; it POSTs each queued report to the server-side relay
 *   (BuildConfig.HAMZAD_REPORTS_RELAY_URL, https only) when configured, and the relay — which
 *   holds the token server-side, rate-limits and dedupes by signature — files the issue.
 *   With neither, sending is off and reports stay queued locally.
 *
 * Works the same from API 26 up (plain HttpURLConnection, org.json, WorkManager); nothing here
 * needs unrestricted battery.
 *
 * 0.2.19 review:
 * - The crash handler ([save]) reads only the last [CrashReports.LOG_TAIL_BYTES] of the local log
 *   (not the whole 200 KB file), writes through a per-process temp file, and never throws
 *   (CrashLog's ThreadLocal guard stops a crash inside it from re-entering).
 * - Redaction is applied before anything is written ([CrashReports.pending]); sizes are capped
 *   (stack 16 000, log 8 000 chars, 10 files, a file over 64 KB is deleted unread).
 * - Dedupe: by the signature label; when the token could not set labels (silently dropped, or a
 *   422 on create, which is retried without labels) by the "(sig …)" mark in the title: the 100
 *   most recently updated open issues, then GitHub issue search.
 */
object CrashReporter {
    private const val TAG = "MultiCloneReport"
    private const val DIR = "files/crash-reports"
    private const val STATE = "sent.json"
    private const val WORK = "hamzad-crash-reports"

    val relayEnabled: Boolean get() = BuildConfig.HAMZAD_REPORTS_RELAY_URL.startsWith("https://")
    val enabled: Boolean get() = BuildConfig.HAMZAD_REPORTS_TOKEN.isNotEmpty() || relayEnabled

    private fun dir(dataDir: String) = File(dataDir, DIR)

    /** The end of the local crash log, read from its last bytes only (crash handler: cheap, never throws). */
    fun logTail(f: File?): String = try {
        if (f == null || !f.isFile) "" else java.io.RandomAccessFile(f, "r").use { r ->
            val len = r.length()
            val n = minOf(len, CrashReports.LOG_TAIL_BYTES).toInt()
            val b = ByteArray(n)
            r.seek(len - n); r.readFully(b)
            CrashReports.logTail(String(b, Charsets.UTF_8), fromStart = n.toLong() == len)
        }
    } catch (_: Throwable) {
        ""
    }

    private const val JAVA_PIDS = "java-pids"

    /** Saves one crash on the phone. Runs inside an uncaught-exception handler: never throws. */
    fun save(dataDir: String, e: Throwable, thread: String, process: String, crashLog: String) {
        try {
            val pid = android.os.Process.myPid()
            val p = CrashReports.pending(
                CrashLog.stack(e), crashLog, process, thread,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, System.currentTimeMillis(), pid,
            )
            write(dataDir, p)
            // 0.2.20: this pid's exit record (REASON_CRASH) is then not reported a second time
            val pids = File(dir(dataDir), JAVA_PIDS)
            pids.writeText(ProblemReports.addPid(if (pids.isFile && pids.length() < 4096) pids.readText() else null, pid))
        } catch (_: Throwable) {
        }
    }

    /** Pids whose Java crash was saved (newest 50). */
    fun javaCrashPids(dataDir: String): Set<Int> = runCatching {
        ProblemReports.pidsOf(File(dir(dataDir), JAVA_PIDS).takeIf { it.isFile }?.readText()).toSet()
    }.getOrDefault(emptySet())

    /**
     * 0.2.20: saves any pending report (exit, non-fatal) like a crash: one file per signature, a
     * repeat only counts. Any process; never throws.
     */
    fun saveReport(dataDir: String, p: CrashReports.Pending) {
        try { write(dataDir, p) } catch (_: Throwable) {}
    }

    private fun write(dataDir: String, p: CrashReports.Pending) {
        run {
            val d = dir(dataDir); d.mkdirs()
            val f = File(d, p.sig + ".txt")
            val old = if (f.isFile && f.length() <= CrashReports.MAX_FILE_BYTES) CrashReports.decode(f.readText()) else null
            if (old == null) {
                val count = d.listFiles { x -> x.name.endsWith(".txt") }?.size ?: 0
                if (count >= CrashReports.MAX_PENDING) return
            }
            val next = if (old != null) CrashReports.again(old, p.time) else p
            // per process: two processes of the app can crash with the same signature at once
            val tmp = File(d, p.sig + "." + android.os.Process.myPid() + ".tmp")
            tmp.writeText(CrashReports.encode(next))
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
        }
    }

    private fun pendingFiles(d: File, now: Long): List<Pair<File, CrashReports.Pending>> =
        d.listFiles().orEmpty().mapNotNull { f ->
            when (CrashReports.fileAction(f.name, f.length(), now - f.lastModified())) {
                CrashReports.FileAction.DELETE -> { f.delete(); null }
                CrashReports.FileAction.KEEP -> null
                CrashReports.FileAction.READ -> {
                    val p = runCatching { CrashReports.decode(f.readText()) }.getOrNull()
                    if (p == null) { f.delete(); null } else f to p
                }
            }
        }

    private const val PERIODIC = "hamzad-problem-reports"

    /**
     * Main process start: send what is waiting, once a network is there. 0.2.20: also keeps an
     * hourly job (network constraint) that reads Android's exit history ([ExitReports]) and sends
     * what waits (a report held by the hourly per-signature rule or the daily cap goes then).
     */
    fun schedule(context: Context) {
        if (!enabled) return
        val app = context.applicationContext
        runCatching {
            val periodic = PeriodicWorkRequestBuilder<SendWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        }
        val d = dir(app.applicationInfo.dataDir)
        if (d.listFiles { x -> x.name.endsWith(".txt") }.isNullOrEmpty()) return
        val req = OneTimeWorkRequestBuilder<SendWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req)
    }

    // ------------------------------------------------------------ device

    private fun prop(name: String): String = try {
        val c = Class.forName("android.os.SystemProperties")
        (c.getMethod("get", String::class.java).invoke(null, name) as? String).orEmpty()
    } catch (_: Throwable) {
        ""
    }

    fun device(): CrashReports.Device {
        val props = CrashReports.SKIN_PROPS.associateWith { prop(it) }.filterValues { it.isNotBlank() }
        return CrashReports.Device(
            Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), Build.VERSION.RELEASE.orEmpty(),
            Build.VERSION.SDK_INT, CrashReports.osSkin(props, Build.MANUFACTURER.orEmpty()),
        )
    }

    // ------------------------------------------------------------ sending

    /**
     * Sent state: this phone's new issues and comments in the last day (abuse cap), the last post
     * per signature (hourly rule) and the remembered signature → issue number map (0.2.20).
     */
    private class State(
        val issues: MutableList<Long>, val comments: MutableList<Long>,
        val lastBySig: MutableMap<String, Long>, var known: Map<String, CrashReports.Known>,
    )

    private fun readState(d: File): State = runCatching {
        val o = JSONObject(File(d, STATE).readText())
        fun longs(name: String): MutableList<Long> {
            val a = o.optJSONArray(name) ?: JSONArray()
            return MutableList(a.length()) { a.getLong(it) }
        }
        val m = o.optJSONObject("last") ?: JSONObject()
        // before 0.2.20 one "sent" list held issues and comments: counted as issues
        State(longs("issues").also { it += longs("sent") }, longs("comments"),
            m.keys().asSequence().associateWith { m.getLong(it) }.toMutableMap(),
            CrashReports.decodeIssueMap(o.optString("known")))
    }.getOrElse { State(mutableListOf(), mutableListOf(), mutableMapOf(), emptyMap()) }

    private fun writeState(d: File, s: State, now: Long) {
        val o = JSONObject()
        o.put("issues", JSONArray(CrashReports.recent(s.issues, now)))
        o.put("comments", JSONArray(CrashReports.recent(s.comments, now)))
        val last = JSONObject()
        for ((k, v) in s.lastBySig) if (now - v < 7 * CrashReports.DAY_MS) last.put(k, v)
        o.put("last", last)
        o.put("known", CrashReports.encodeIssueMap(s.known))
        runCatching { d.mkdirs(); File(d, STATE).writeText(o.toString()) }
    }

    /**
     * 0.2.20: one new issue of the per-phone cap for a manual report («ارسال گزارش»). false =
     * the day's [CrashReports.MAX_NEW_PER_DAY] are used (the manual report waits).
     */
    @Synchronized
    fun reserveNewIssue(context: Context): Boolean {
        val d = dir(context.applicationInfo.dataDir)
        val now = System.currentTimeMillis()
        val state = readState(d)
        if (!CrashReports.mayPost(state.issues, now, CrashReports.MAX_NEW_PER_DAY)) return false
        state.issues.add(now)
        writeState(d, state, now)
        return true
    }

    class HttpError(val code: Int) : IOException("HTTP $code")

    /** 0.2.20: also used by ManualReporter (same token, same repo). */
    internal fun http(method: String, url: String, body: JSONObject?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.setRequestProperty("Authorization", "Bearer " + BuildConfig.HAMZAD_REPORTS_TOKEN)
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "Hamzad/" + BuildConfig.VERSION_NAME)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            if (code !in 200..299) throw HttpError(code)
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }

    /** Anonymous per-install id for relay rate limiting (random, no account/device identity). */
    internal fun installId(context: Context): String {
        val f = File(dir(context.applicationInfo.dataDir), "install-id")
        val existing = runCatching { f.readText().trim() }.getOrDefault("")
        if (existing.length in 16..64) return existing
        val id = java.util.UUID.randomUUID().toString()
        runCatching { f.parentFile?.mkdirs(); f.writeText(id) }
        return id
    }

    /**
     * POSTs one report payload to the relay (public build). No credential leaves the phone;
     * the relay authenticates to GitHub server-side. Throws [HttpError] on non-2xx.
     */
    internal fun relayPost(context: Context, payload: JSONObject) {
        val c = URL(BuildConfig.HAMZAD_REPORTS_RELAY_URL).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("User-Agent", "Hamzad/" + BuildConfig.VERSION_NAME)
            c.setRequestProperty("X-Hamzad-Install", installId(context))
            c.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) throw HttpError(code)
            runCatching { c.inputStream.use { it.readBytes() } }
        } finally {
            c.disconnect()
        }
    }

    private val ISO = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun parseTime(s: String?): Long? = runCatching { synchronized(ISO) { ISO.parse(s!!)!!.time } }.getOrNull()

    internal fun utc(ms: Long) = synchronized(ISO) { ISO.format(Date(ms)) }.replace('T', ' ').removeSuffix("Z")

    private fun firstTitleMatch(a: JSONArray?, sig: String): JSONObject? {
        if (a == null) return null
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (CrashReports.titleMatches(o.optString("title"), o.has("pull_request"), sig)) return o
        }
        return null
    }

    /**
     * The open issue for [sig]: by its label (the label-filtered list); else (labels not set by
     * the token) by the mark in its title among the 100 most recently updated open issues; else
     * by issue search (a search that fails is ignored: its index can lag; the remembered issue map
     * and the hourly rule still hold).
     */
    private fun findOpen(sig: String): JSONObject? {
        val byLabel = JSONArray(http("GET", CrashReports.ISSUES_URL + "?state=open&per_page=5&labels=" + CrashReports.sigLabel(sig), null))
        if (byLabel.length() > 0) return byLabel.getJSONObject(0)
        val recent = JSONArray(http("GET", CrashReports.ISSUES_URL + "?state=open&per_page=100&sort=updated", null))
        firstTitleMatch(recent, sig)?.let { return it }
        val found = try {
            val q = java.net.URLEncoder.encode(CrashReports.searchQuery(sig), "UTF-8")
            JSONObject(http("GET", "https://api.github.com/search/issues?per_page=5&q=$q", null)).optJSONArray("items")
        } catch (e: HttpError) {
            if (e.code == 401) throw e
            null
        }
        return firstTitleMatch(found, sig)
    }

    /** The remembered issue [number] if it is still an open issue (a direct GET does not lag), else null. */
    private fun openByNumber(number: Int): JSONObject? = try {
        val o = JSONObject(http("GET", CrashReports.ISSUES_URL + "/" + number, null))
        o.takeIf { it.optString("state") == "open" && !it.has("pull_request") }
    } catch (e: HttpError) {
        if (e.code == 401 || e.code == 403) throw e
        null // 404 / 410: gone
    }

    /** Creates the issue; returns its number (0 if the answer had none). */
    private fun create(p: CrashReports.Pending, device: CrashReports.Device): Int {
        val body = JSONObject()
            .put("title", CrashReports.title(p))
            .put("body", CrashReports.issueBody(device, p, utc(p.time)))
            .put("labels", JSONArray(CrashReports.labels(p.kind, p.sig)))
        val out = try {
            http("POST", CrashReports.ISSUES_URL, body)
        } catch (e: HttpError) {
            if (!CrashReports.retryWithoutLabels(e.code)) throw e
            // labels refused: the issue is still found by the signature mark in its title
            body.remove("labels")
            http("POST", CrashReports.ISSUES_URL, body)
        }
        return runCatching { JSONObject(out).optInt("number") }.getOrDefault(0)
    }

    /**
     * Sends the waiting reports. true = done for now, false = try again later (network).
     * A report that may not go now (posted for its signature within the hour, or the day's cap
     * reached) stays on the phone; repeats only raise its count; the hourly job sends it later as
     * one post with that count.
     */
    @Synchronized
    fun sendAll(context: Context): Boolean {
        if (!enabled) return true
        if (BuildConfig.HAMZAD_REPORTS_TOKEN.isEmpty()) return sendAllViaRelay(context)
        val d = dir(context.applicationInfo.dataDir)
        val now = System.currentTimeMillis()
        val files = pendingFiles(d, now)
        val drop = CrashReports.toDrop(files.map { it.second }, now)
        val state = readState(d)
        val device = device()
        try {
            for ((f, p) in files.sortedBy { it.second.time }) {
                if (p.sig in drop) { f.delete(); continue }
                val canCreate = CrashReports.mayPost(state.issues, now, CrashReports.MAX_NEW_PER_DAY)
                val canComment = CrashReports.mayPost(state.comments, now, CrashReports.MAX_COMMENTS_PER_DAY)
                if (!canCreate && !canComment) break // the day's cap is used; everything waits
                val route = CrashReports.route(state.known, p.sig, state.lastBySig[p.sig], now)
                if (route == CrashReports.Route.WAIT) continue
                var issue: JSONObject? = null
                if (route == CrashReports.Route.KNOWN_ISSUE) {
                    issue = openByNumber(CrashReports.knownIssue(state.known, p.sig, now)!!)
                    if (issue == null) state.known = CrashReports.forget(state.known, p.sig)
                }
                if (issue == null) issue = findOpen(p.sig)
                val action = CrashReports.decide(issue != null, parseTime(issue?.optString("updated_at")), state.lastBySig[p.sig], now)
                if (action == CrashReports.Action.SKIP) continue
                if (action == CrashReports.Action.CREATE && !canCreate) continue
                if (action == CrashReports.Action.COMMENT && !canComment) continue
                var number = 0
                try {
                    if (action == CrashReports.Action.CREATE) {
                        number = create(p, device)
                        state.issues.add(now)
                    } else {
                        number = issue!!.getInt("number")
                        http("POST", CrashReports.ISSUES_URL + "/" + number + "/comments",
                            JSONObject().put("body", CrashReports.commentBody(device, p, utc(p.time))))
                        state.comments.add(now)
                    }
                } catch (e: HttpError) {
                    if (e.code == 401 || e.code == 403 || e.code == 404) throw e
                    Log.w(TAG, "report ${p.sig} refused: ${e.code}") // malformed: dropped
                    f.delete(); continue
                }
                state.lastBySig[p.sig] = now
                if (number > 0) state.known = CrashReports.remember(state.known, p.sig, number, now)
                f.delete()
                Log.i(TAG, "report ${p.kind} ${p.sig} sent: $action #$number")
            }
        } catch (e: HttpError) {
            // token revoked/rotated or the repo is unreachable for it: keep the files (bounded),
            // a later build's token sends them
            Log.w(TAG, "reports not accepted: ${e.code}")
            return true
        } catch (e: IOException) {
            Log.w(TAG, "reports not sent (network): ${e.javaClass.simpleName}")
            return false
        } catch (e: org.json.JSONException) {
            Log.w(TAG, "reports: unexpected answer: ${e.message}")
            return true
        } finally {
            writeState(d, state, now)
        }
        return true
    }

    /**
     * Public build: one POST per queued report to the relay; the relay dedupes by signature
     * and files/comments the GitHub issue. Same on-phone caps and hourly rule as the direct
     * path; 429/5xx/network keeps the file for the WorkManager retry, other 4xx drops it.
     */
    @Synchronized
    private fun sendAllViaRelay(context: Context): Boolean {
        val d = dir(context.applicationInfo.dataDir)
        val now = System.currentTimeMillis()
        val files = pendingFiles(d, now)
        val drop = CrashReports.toDrop(files.map { it.second }, now)
        val state = readState(d)
        val device = device()
        try {
            for ((f, p) in files.sortedBy { it.second.time }) {
                if (p.sig in drop) { f.delete(); continue }
                if (!CrashReports.mayPost(state.issues, now, CrashReports.MAX_NEW_PER_DAY)) break
                if (CrashReports.route(state.known, p.sig, state.lastBySig[p.sig], now) == CrashReports.Route.WAIT) continue
                val payload = JSONObject()
                    .put("schemaVersion", 1)
                    .put("idempotencyKey", installId(context) + ":" + p.sig + ":" + p.count + ":" + p.time)
                    .put("manual", false)
                    .put("kind", p.kind)
                    .put("sig", p.sig)
                    .put("title", CrashReports.title(p))
                    .put("body", CrashReports.issueBody(device, p, utc(p.time)))
                    .put("labels", JSONArray(CrashReports.labels(p.kind, p.sig)))
                    .put("versionName", BuildConfig.VERSION_NAME)
                    .put("versionCode", BuildConfig.VERSION_CODE)
                try {
                    relayPost(context, payload)
                } catch (e: HttpError) {
                    // 429/5xx and relay misconfiguration (401/403/404) keep the report queued;
                    // only a malformed payload (400/413/422) is dropped.
                    if (e.code == 429 || e.code >= 500 || e.code in intArrayOf(401, 403, 404)) return false
                    Log.w(TAG, "relay refused report ${p.sig}: ${e.code}")
                    f.delete(); continue
                }
                state.issues.add(now)
                state.lastBySig[p.sig] = now
                f.delete()
                Log.i(TAG, "report ${p.kind} ${p.sig} sent via relay")
            }
        } catch (e: IOException) {
            Log.w(TAG, "reports not sent via relay (network): ${e.javaClass.simpleName}")
            return false
        } finally {
            writeState(d, state, now)
        }
        return true
    }

    class SendWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = try {
            // 0.2.20: Android's exit history first (ANR, native crash, kills), then send
            runCatching { ExitReports.scan(applicationContext) }.onFailure { Log.w(TAG, "exit scan failed", it) }
            if (sendAll(applicationContext)) Result.success()
            else if (runAttemptCount < 5) Result.retry() else Result.success()
        } catch (t: Throwable) {
            Log.w(TAG, "crash report worker failed", t)
            // 0.2.21: saved as a report of its own (sent by the next run of this worker)
            NonFatal.report(applicationContext, com.velora.multiclone.core.ProblemReports.Event.WORKER_FAILED,
                "crash report worker threw ${t.javaClass.name}\n" + CrashLog.stack(t))
            Result.success()
        }
    }
}
