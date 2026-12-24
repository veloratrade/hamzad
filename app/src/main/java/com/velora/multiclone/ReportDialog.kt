package com.velora.multiclone

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AlertDialog
import com.velora.multiclone.core.CopyProcesses
import com.velora.multiclone.core.ErrorReport
import java.util.concurrent.TimeUnit

/** «گزارش خطا»: collects the local crash log + this app's own logcat; sent with «ارسال گزارش» (ReportActivity). */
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
     * The report screen. 0.2.21 (owner): its own screen ([ReportActivity]) with exactly one
     * button, «ارسال گزارش» (one tap sends; no copy / share / cancel). [previewSend] (debug
     * screenshots only) draws the button as a build with the reports token would, sending nothing.
     */
    fun open(activity: Activity, previewSend: Boolean = false) {
        ReportActivity.open(activity, if (previewSend) "ready" else null)
    }
}
