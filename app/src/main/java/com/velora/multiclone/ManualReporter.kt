package com.velora.multiclone

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.velora.multiclone.core.CrashReports
import com.velora.multiclone.core.ManualReports
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 0.2.20 «ارسال گزارش» on the report screen (owner approved). The user's tap files the current
 * diagnostic report as one issue in veloratrade/hamzad-reports, label `manual`, with the device
 * model, Android version, OS skin and Hamzad's version ([ManualReports.body]: logcat limited to
 * Hamzad's and the system's own lines, then the crash-report redaction, size-capped).
 *
 * - The issue text is made and redacted when the user taps, written to Hamzad's private files,
 *   and sent by WorkManager ([SendWorker]) once a network is there (exponential backoff; works on
 *   «بهینه», no battery exemption).
 * - At most [ManualReports.MAX_PER_DAY] a day per phone (counted when queued); one at a time.
 * - Only builds with the reports token (signed release from main) can send; debug and PR builds
 *   show «ارسال گزارش در این نسخه فعال نیست».
 */
object ManualReporter {
    private const val TAG = "MultiCloneReport"
    private const val WORK = "hamzad-manual-report"
    private const val PREFS = "manual_reports"
    private const val KEY_TIMES = "queued_at"
    const val KEY_SENT = "sent"

    /** The report is built without ErrorReport's 120 000-char cap; ManualReports.fit caps it. */
    const val FULL_MAX_CHARS = 1_000_000

    private fun file(context: Context) = File(context.filesDir, "manual-report/pending.json")

    private fun times(context: Context): List<Long> =
        ManualReports.decodeTimes(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TIMES, null))

    /** A manual report is waiting to be sent (call off the UI thread). */
    fun queuedNow(context: Context): Boolean = runCatching {
        WorkManager.getInstance(context.applicationContext).getWorkInfosForUniqueWork(WORK)
            .get(5, TimeUnit.SECONDS).any { !it.state.isFinished }
    }.getOrDefault(false)

    /** What the button shows now (call off the UI thread). */
    fun state(context: Context): ManualReports.Button =
        ManualReports.buttonState(CrashReporter.enabled, CrashReporter.enabled && queuedNow(context), times(context), System.currentTimeMillis())

    /**
     * Makes the issue from [report] (the full «گزارش خطا» text) and queues it. null when this
     * build cannot send or the day's limit is used. Call off the UI thread.
     */
    @Synchronized
    fun queue(context: Context, report: String): UUID? {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val sent = times(app)
        if (ManualReports.buttonState(CrashReporter.enabled, queuedNow(app), sent, now) != ManualReports.Button.READY) return null
        val device = CrashReporter.device()
        val time = CrashReporter.utc(now)
        val o = JSONObject()
            .put("title", ManualReports.title(device, BuildConfig.VERSION_NAME, time))
            .put("body", ManualReports.body(device, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, time, report))
        val f = file(app)
        f.parentFile?.mkdirs()
        f.writeText(o.toString())
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TIMES, ManualReports.encodeTimes(sent + now, now)).apply()
        val req = OneTimeWorkRequestBuilder<SendWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req)
        return req.id
    }

    /** Sends the waiting report. true = sent; false = given up; IOException = try again later. */
    private fun send(context: Context): Boolean {
        val f = file(context)
        if (!f.isFile) return false
        if (!CrashReporter.enabled) { f.delete(); return false }
        val o = runCatching { JSONObject(f.readText()) }.getOrNull() ?: run { f.delete(); return false }
        val body = JSONObject().put("title", o.optString("title")).put("body", o.optString("body"))
            .put("labels", JSONArray(ManualReports.labels()))
        try {
            try {
                CrashReporter.http("POST", CrashReports.ISSUES_URL, body)
            } catch (e: CrashReporter.HttpError) {
                if (!CrashReports.retryWithoutLabels(e.code)) throw e
                body.remove("labels")
                CrashReporter.http("POST", CrashReports.ISSUES_URL, body)
            }
        } catch (e: CrashReporter.HttpError) {
            Log.w(TAG, "manual report refused: ${e.code}")
            f.delete()
            return false
        }
        f.delete()
        Log.i(TAG, "manual report sent")
        return true
    }

    private fun sent(ok: Boolean): Data = Data.Builder().putBoolean(KEY_SENT, ok).build()

    class SendWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result = try {
            Result.success(sent(send(applicationContext)))
        } catch (e: IOException) {
            Log.w(TAG, "manual report not sent (network): ${e.javaClass.simpleName}")
            if (runAttemptCount < 8) Result.retry() else { file(applicationContext).delete(); Result.success(sent(false)) }
        } catch (t: Throwable) {
            Log.w(TAG, "manual report worker failed", t)
            file(applicationContext).delete()
            Result.success(sent(false))
        }
    }
}
