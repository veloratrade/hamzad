package com.velora.multiclone

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.velora.multiclone.core.ErrorReport
import java.util.concurrent.TimeUnit

/** «گزارش خطا»: collects the local crash log + this app's own logcat; copy or share it. */
object ReportDialog {

    /** Reads logcat off the UI thread; call from a worker thread. */
    fun collect(context: Context): String {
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
            "نسخه‌ی چندتایی" to version,
            "دستگاه" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "اندروید" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "سرویس‌های گوگل در نسخه‌ها" to if (Settings.googleServices(context)) "روشن" else "خاموش",
        )
        return ErrorReport.build(header, MultiCloneApp.initErrorText, CrashLog.read(), logcat)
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

    fun open(activity: Activity) {
        Thread {
            val text = collect(activity.applicationContext)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle(R.string.report)
                    .setMessage(R.string.report_message)
                    .setPositiveButton(R.string.report_share) { _, _ -> share(activity, text) }
                    .setNeutralButton(R.string.report_copy) { _, _ -> copy(activity, text) }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    private fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MultiClone report", text))
        Toast.makeText(context, R.string.report_copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(context: Context, text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "گزارش خطای چندتایی")
            // Binder transactions cap at ~1 MB; keep the shared text well below it.
            putExtra(Intent.EXTRA_TEXT, ErrorReport.tail(text, 90_000))
        }
        runCatching {
            context.startActivity(Intent.createChooser(send, context.getString(R.string.report_share)))
        }.onFailure { copy(context, text) }
    }
}
