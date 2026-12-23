package com.velora.multiclone

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.velora.multiclone.core.CrashReports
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
 *   network is there. It files each crash as an issue in veloratrade/hamzad-reports, or comments
 *   on the open issue with the same signature at most once a day, at most
 *   [CrashReports.MAX_PER_DAY] posts a day from one phone.
 * - Sending is on only in the release build from main (BuildConfig.HAMZAD_REPORTS_TOKEN, set by
 *   CI); debug and PR builds have no token and send nothing.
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

    val enabled: Boolean get() = BuildConfig.HAMZAD_REPORTS_TOKEN.isNotEmpty()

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

    /** Saves one crash on the phone. Runs inside an uncaught-exception handler: never throws. */
    fun save(dataDir: String, e: Throwable, thread: String, process: String, crashLog: String) {
        try {
            val d = dir(dataDir); d.mkdirs()
            val p = CrashReports.pending(
                CrashLog.stack(e), crashLog, process, thread,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, System.currentTimeMillis(),
            )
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
        } catch (_: Throwable) {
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

    /** Main process start: send what is waiting, once a network is there. */
    fun schedule(context: Context) {
        if (!enabled) return
        val d = dir(context.applicationInfo.dataDir)
        if (d.listFiles { x -> x.name.endsWith(".txt") }.isNullOrEmpty()) return
        val req = OneTimeWorkRequestBuilder<SendWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req)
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

    private class State(val sent: MutableList<Long>, val lastBySig: MutableMap<String, Long>)

    private fun readState(d: File): State = runCatching {
        val o = JSONObject(File(d, STATE).readText())
        val a = o.optJSONArray("sent") ?: JSONArray()
        val sent = MutableList(a.length()) { a.getLong(it) }
        val m = o.optJSONObject("last") ?: JSONObject()
        State(sent, m.keys().asSequence().associateWith { m.getLong(it) }.toMutableMap())
    }.getOrElse { State(mutableListOf(), mutableMapOf()) }

    private fun writeState(d: File, s: State, now: Long) {
        val o = JSONObject()
        o.put("sent", JSONArray(CrashReports.recent(s.sent, now)))
        val last = JSONObject()
        for ((k, v) in s.lastBySig) if (now - v < 7 * CrashReports.DAY_MS) last.put(k, v)
        o.put("last", last)
        runCatching { File(d, STATE).writeText(o.toString()) }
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
     * The open issue for [sig]: by its label; else (labels not set by the token) by the mark in
     * its title among the 100 most recently updated open issues; else by issue search (a search
     * that fails is ignored: its index can lag, the local once-a-day rule still holds).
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

    private fun create(p: CrashReports.Pending, device: CrashReports.Device) {
        val body = JSONObject()
            .put("title", CrashReports.title(p))
            .put("body", CrashReports.issueBody(device, p, utc(p.time)))
            .put("labels", JSONArray(CrashReports.labels(p.sig)))
        try {
            http("POST", CrashReports.ISSUES_URL, body)
        } catch (e: HttpError) {
            if (!CrashReports.retryWithoutLabels(e.code)) throw e
            // labels refused: the issue is still found by the signature mark in its title
            body.remove("labels")
            http("POST", CrashReports.ISSUES_URL, body)
        }
    }

    /** Sends the waiting reports. true = done for now, false = try again later (network). */
    fun sendAll(context: Context): Boolean {
        if (!enabled) return true
        val d = dir(context.applicationInfo.dataDir)
        val now = System.currentTimeMillis()
        val files = pendingFiles(d, now)
        val drop = CrashReports.toDrop(files.map { it.second }, now)
        val state = readState(d)
        val device = device()
        try {
            for ((f, p) in files.sortedBy { it.second.time }) {
                if (p.sig in drop) { f.delete(); continue }
                if (!CrashReports.mayPost(state.sent, now)) break // the day's quota is used; the rest waits
                val issue = findOpen(p.sig)
                val action = CrashReports.decide(issue != null, parseTime(issue?.optString("updated_at")), state.lastBySig[p.sig], now)
                if (action == CrashReports.Action.SKIP) { f.delete(); continue }
                try {
                    if (action == CrashReports.Action.CREATE) {
                        create(p, device)
                    } else {
                        val n = issue!!.getInt("number")
                        http("POST", CrashReports.ISSUES_URL + "/" + n + "/comments",
                            JSONObject().put("body", CrashReports.commentBody(device, p, utc(p.time))))
                    }
                } catch (e: HttpError) {
                    if (e.code == 401 || e.code == 403 || e.code == 404) throw e
                    Log.w(TAG, "report ${p.sig} refused: ${e.code}") // malformed: dropped
                    f.delete(); continue
                }
                state.sent.add(now); state.lastBySig[p.sig] = now
                f.delete()
                Log.i(TAG, "report ${p.sig} sent: $action")
            }
        } catch (e: HttpError) {
            // token revoked/rotated or the repo is unreachable for it: keep the files (bounded),
            // a later build's token sends them
            Log.w(TAG, "reports not accepted: ${e.code}")
            return true
        } catch (e: IOException) {
            Log.w(TAG, "reports not sent (network): ${e.javaClass.simpleName}")
            return false
        } finally {
            writeState(d, state, now)
        }
        return true
    }

    class SendWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = try {
            if (sendAll(applicationContext)) Result.success()
            else if (runAttemptCount < 5) Result.retry() else Result.success()
        } catch (t: Throwable) {
            Log.w(TAG, "crash report worker failed", t)
            Result.success()
        }
    }
}
