package com.velora.multiclone

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Observer
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.velora.multiclone.core.CopyProcesses
import com.velora.multiclone.core.ErrorReport
import com.velora.multiclone.core.ManualReports
import com.velora.multiclone.core.PersianDigits
import java.util.concurrent.TimeUnit

/** «گزارش خطا»: collects the local crash log + this app's own logcat; copy or share it. */
object ReportDialog {

    /** Reads logcat off the UI thread; call from a worker thread. */
    fun collect(context: Context): String = build(collectParts(context))

    /** What «گزارش خطا» is made of (0.2.20: read once, built for copy/share and for «ارسال گزارش»). */
    class Parts(
        val header: Map<String, String>, val initError: String?, val crashLog: String?, val logcat: String,
        val exits: String, val death: String, val processes: String, val native: String?,
    )

    fun build(p: Parts, maxChars: Int = ErrorReport.MAX_CHARS): String =
        ErrorReport.build(p.header, p.initError, p.crashLog, p.logcat, maxChars,
            exits = p.exits, engineDeathLog = p.death, processes = p.processes, nativeCrash = p.native)

    /** Reads logcat off the UI thread; call from a worker thread. */
    fun collectParts(context: Context): Parts {
        val logcat = runCatching {
            val p = ProcessBuilder(ErrorReport.logcatArgs()).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor(5, TimeUnit.SECONDS)
            text
        }.getOrElse { "logcat خوانده نشد: ${it.message}" }
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val header = linkedMapOf(
            "نسخه‌ی همزاد" to version,
            "دستگاه" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "اندروید" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "سرویس‌های گوگل در نسخه‌ها" to if (Settings.googleServices(context)) "روشن" else "خاموش",
        )
        header["اجرای نسخه‌ها (اعلان)"] = if (EngineKeepService.running) "فعال" else "غیرفعال"
        header["محدودیت باتری"] = if (StabilityPrompt.ignoringBattery(context)) "بدون محدودیت" else "بهینه‌سازی روشن"
        header["اجازه‌ی اعلان"] = if (StabilityPrompt.notificationsAllowed(context)) "دارد" else "ندارد"
        // 0.2.15 «علت‌های توقف» (Android's exit history) and «لاگ لحظه‌ی توقف موتور».
        val exits = runCatching { ExitHistory.reportText(context) }.getOrElse { "خوانده نشد: ${it.message}" }
        val death = EngineRestore.lastDeathLog(context) ?: ""
        // 0.2.17: copy processes now (how many, how many Android ranks as cached, app in each)
        val processes = runCatching { copyProcesses(context) }.getOrElse { "خوانده نشد: ${it.message}" }
        val native = ExitHistory.lastNativeCrash(context)
        return Parts(header, MultiCloneApp.initErrorText, CrashLog.read(), logcat, exits, death, processes, native)
    }

    private fun copyProcesses(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val running = am.runningAppProcesses.orEmpty().map { CopyProcesses.Running(it.processName, it.pid, it.importance) }
        val map = runCatching { EngineRestore.procsFile(context).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
        return CopyProcesses.reportLines(context.packageName, running, map)
    }

    /** Shows [message] (Persian) with «گزارش خطا» copy/share buttons. */
    fun showError(activity: Activity, title: String, message: String) {
        // Engine results arrive asynchronously; the activity may be gone by then (back, rotation).
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton(R.string.report) { _, _ -> open(activity) }
            .show()
    }

    /**
     * The report screen. 0.2.20: plus «ارسال گزارش» ([ManualReporter]) under the message; the
     * copy / share buttons and their text are unchanged. [previewSend] (debug screenshots only)
     * draws the button as a build with the token would, without sending anything.
     */
    fun open(activity: Activity, previewSend: Boolean = false) {
        Thread {
            val app = activity.applicationContext
            val parts = collectParts(app)
            val text = build(parts)
            val full = build(parts, ManualReporter.FULL_MAX_CHARS)
            val sendState = ManualReporter.state(app)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val builder = AlertDialog.Builder(activity)
                val sendView = android.view.LayoutInflater.from(builder.context).inflate(R.layout.dialog_report_send, null)
                val dialog = builder
                    .setTitle(R.string.report)
                    .setMessage(R.string.report_message)
                    .setView(sendView)
                    .setPositiveButton(R.string.report_share) { _, _ -> share(activity, text) }
                    .setNeutralButton(R.string.report_copy) { _, _ -> copy(activity, text) }
                    .setNegativeButton(R.string.cancel, null)
                    .create()
                bindSend(activity, dialog, sendView, full, sendState, previewSend)
                dialog.show()
            }
        }.start()
    }

    private fun bindSend(
        activity: Activity, dialog: AlertDialog, view: View, report: String,
        state: ManualReports.Button, preview: Boolean,
    ) {
        val app = activity.applicationContext
        val button = view.findViewById<MaterialButton>(R.id.report_send)
        val note = view.findViewById<TextView>(R.id.report_send_note)
        fun show(enabled: Boolean, message: String?) {
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else 0.45f
            note.text = message.orEmpty()
            note.visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        val shown = if (preview && state == ManualReports.Button.OFF_IN_BUILD) ManualReports.Button.READY else state
        when (shown) {
            ManualReports.Button.OFF_IN_BUILD -> show(false, app.getString(R.string.report_send_off))
            ManualReports.Button.QUEUED -> show(false, app.getString(R.string.report_send_queued_note))
            ManualReports.Button.DAILY_LIMIT ->
                show(false, app.getString(R.string.report_send_limit, PersianDigits.toPersian(ManualReports.MAX_PER_DAY)))
            ManualReports.Button.READY -> show(true, null)
        }
        var stopWatching: (() -> Unit)? = null
        dialog.setOnDismissListener { stopWatching?.invoke() }
        button.setOnClickListener {
            if (!CrashReporter.enabled) { // preview in a build without the token
                Toast.makeText(app, R.string.report_send_off, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            show(false, app.getString(R.string.report_send_preparing))
            Thread {
                val id = runCatching { ManualReporter.queue(app, report) }
                    .onFailure { CrashLog.record("manual report not queued", it) }.getOrNull()
                val again = if (id == null) ManualReporter.state(app) else ManualReports.Button.QUEUED
                activity.runOnUiThread {
                    if (id == null) {
                        Toast.makeText(app, R.string.report_send_failed, Toast.LENGTH_SHORT).show()
                        when (again) {
                            ManualReports.Button.READY -> show(true, null)
                            ManualReports.Button.DAILY_LIMIT ->
                                show(false, app.getString(R.string.report_send_limit, PersianDigits.toPersian(ManualReports.MAX_PER_DAY)))
                            ManualReports.Button.QUEUED -> show(false, app.getString(R.string.report_send_queued_note))
                            ManualReports.Button.OFF_IN_BUILD -> show(false, app.getString(R.string.report_send_off))
                        }
                        return@runOnUiThread
                    }
                    Toast.makeText(app, R.string.report_send_queued, Toast.LENGTH_SHORT).show()
                    show(false, app.getString(R.string.report_send_queued_note))
                    if (!dialog.isShowing) return@runOnUiThread
                    // the dialog is still open: say «گزارش ارسال شد» when the worker has sent it
                    val live = WorkManager.getInstance(app).getWorkInfoByIdLiveData(id)
                    val o = object : Observer<WorkInfo?> {
                        override fun onChanged(value: WorkInfo?) {
                            if (value == null || !value.state.isFinished) return
                            live.removeObserver(this)
                            val ok = value.state == WorkInfo.State.SUCCEEDED && value.outputData.getBoolean(ManualReporter.KEY_SENT, false)
                            val msg = app.getString(if (ok) R.string.report_send_done else R.string.report_send_failed)
                            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                            show(false, msg)
                        }
                    }
                    stopWatching = { live.removeObserver(o) }
                    live.observeForever(o)
                }
            }.start()
        }
    }

    private fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MultiClone report", text))
        Toast.makeText(context, R.string.report_copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "گزارش خطای همزاد")
            // Binder transactions cap at ~1 MB; keep the shared text well below it.
            putExtra(Intent.EXTRA_TEXT, ErrorReport.tail(text, 90_000))
        }
        runCatching {
            context.startActivity(Intent.createChooser(send, context.getString(R.string.report_share)))
        }.onFailure { copy(context, text) }
    }
}
