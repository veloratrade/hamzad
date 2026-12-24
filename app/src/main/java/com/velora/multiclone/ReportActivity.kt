package com.velora.multiclone

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.velora.multiclone.core.ManualReports
import java.util.UUID

/**
 * 0.2.21 «گزارش خطا» (owner): one screen, one button. «ارسال گزارش» sends at once with one tap:
 * the report is read, redacted and capped and filed by WorkManager ([ManualReporter], label
 * `manual`) — no confirm, no copy, no share. The button shows its state ([ManualReports.Ui]):
 * ready, preparing / sending (spinner), queued (waits for a network), sent, failed (tap again),
 * or disabled in a build without the reports token («ارسال گزارش در این نسخه فعال نیست»).
 * [EXTRA_PREVIEW] (debug screenshots only) draws one state without sending anything.
 */
class ReportActivity : AppCompatActivity() {
    private lateinit var button: View
    private lateinit var progress: ProgressBar
    private lateinit var icon: ImageView
    private lateinit var label: TextView
    private lateinit var note: TextView
    private var preview: String? = null

    private var preparing = false
    private var work = ManualReports.Work.NONE
    private var queuedBefore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_report)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        preview = if (BuildConfig.DEBUG) intent.getStringExtra(EXTRA_PREVIEW) else null
        button = findViewById(R.id.report_send)
        progress = findViewById(R.id.report_send_progress)
        icon = findViewById(R.id.report_send_icon)
        label = findViewById(R.id.report_send_label)
        note = findViewById(R.id.report_send_note)
        findViewById<View>(R.id.report_glow).background = RadialGlowDrawable(Color.argb(110, 201, 163, 90))
        findViewById<View>(R.id.report_badge).background = GoldRingDrawable(ringDp = 2f)
        findViewById<View>(R.id.report_items).background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1f, edgeAlpha = 170)
        button.background = GoldEdgeDrawable(radiusDp = 32f, strokeDp = 1.6f)
        HzGold.goldText(findViewById(R.id.report_title))
        label.setShadowLayer(HzGold.dp(8f), 0f, 0f, Color.argb(120, 240, 190, 80))
        button.setOnClickListener { send() }
        bind()
        if (preview == null && CrashReporter.enabled) {
            Thread({
                val q = ManualReporter.queuedNow(applicationContext)
                runOnUiThread { if (!isDestroyed) { queuedBefore = q; bind() } }
            }, "hamzad-report-state").start()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun state(): ManualReports.Ui = when (preview) {
        "ready" -> ManualReports.Ui.READY
        "sending" -> ManualReports.Ui.SENDING
        "queued" -> ManualReports.Ui.QUEUED
        "sent" -> ManualReports.Ui.SENT
        "failed" -> ManualReports.Ui.FAILED
        "off" -> ManualReports.Ui.OFF
        else -> ManualReports.ui(CrashReporter.enabled, preparing, work, queuedBefore)
    }

    private fun bind() {
        val s = state()
        val tappable = ManualReports.tappable(s)
        button.isEnabled = tappable
        button.alpha = if (s == ManualReports.Ui.OFF) 0.45f else 1f
        val spin = ManualReports.spinning(s)
        progress.visibility = if (spin) View.VISIBLE else View.GONE
        icon.visibility = if (spin) View.GONE else View.VISIBLE
        label.setText(when (s) {
            ManualReports.Ui.PREPARING -> R.string.report_send_preparing
            ManualReports.Ui.SENDING -> R.string.report_send_sending
            ManualReports.Ui.QUEUED -> R.string.report_send_queued
            ManualReports.Ui.SENT -> R.string.report_send_done
            else -> R.string.report_send_manual
        })
        val n = when (s) {
            ManualReports.Ui.OFF -> getString(R.string.report_send_off)
            ManualReports.Ui.QUEUED -> getString(R.string.report_send_queued_note)
            ManualReports.Ui.SENT -> getString(R.string.report_send_done_note)
            ManualReports.Ui.FAILED -> getString(R.string.report_send_failed_note)
            else -> null
        }
        note.text = n.orEmpty()
        note.visibility = if (n == null) View.GONE else View.VISIBLE
        button.contentDescription = label.text.toString() + (if (n != null) "، $n" else "")
    }

    /** One tap: read, redact, queue, watch. */
    private fun send() {
        val app = applicationContext
        if (preview != null) return
        if (!CrashReporter.enabled) { Toast.makeText(app, R.string.report_send_off, Toast.LENGTH_SHORT).show(); return }
        if (!ManualReports.tappable(state())) return
        preparing = true; work = ManualReports.Work.NONE; bind()
        Thread({
            val id: UUID? = runCatching {
                val report = ReportDialog.build(ReportDialog.collectParts(app), ManualReporter.FULL_MAX_CHARS)
                ManualReporter.queue(app, report)
            }.onFailure { CrashLog.record("manual report not queued", it) }.getOrNull()
            val q = if (id == null) ManualReporter.queuedNow(app) else false
            runOnUiThread {
                preparing = false
                if (isDestroyed) return@runOnUiThread
                if (id == null) {
                    queuedBefore = q
                    if (!q) work = ManualReports.Work.NOT_SENT
                    Toast.makeText(app, if (q) R.string.report_send_queued else R.string.report_send_failed, Toast.LENGTH_SHORT).show()
                    bind()
                    return@runOnUiThread
                }
                work = ManualReports.Work.WAITING
                bind()
                watch(id)
            }
        }, "hamzad-report-send").start()
    }

    private fun watch(id: UUID) {
        val app = applicationContext
        val live = WorkManager.getInstance(app).getWorkInfoByIdLiveData(id)
        val o = Observer<WorkInfo?> { info ->
            if (info == null || isDestroyed) return@Observer
            val before = work
            work = when {
                info.state == WorkInfo.State.RUNNING -> ManualReports.Work.RUNNING
                !info.state.isFinished -> ManualReports.Work.WAITING
                info.state == WorkInfo.State.SUCCEEDED && info.outputData.getBoolean(ManualReporter.KEY_SENT, false) -> ManualReports.Work.SENT
                else -> ManualReports.Work.NOT_SENT
            }
            if (work != before) {
                if (work == ManualReports.Work.SENT) Toast.makeText(app, R.string.report_send_done, Toast.LENGTH_SHORT).show()
                if (work == ManualReports.Work.NOT_SENT) Toast.makeText(app, R.string.report_send_failed, Toast.LENGTH_SHORT).show()
            }
            bind()
        }
        live.observe(this, o) // removed with this screen
    }

    companion object {
        /** Debug builds only: ready | sending | queued | sent | failed | off. */
        const val EXTRA_PREVIEW = "report_preview"

        fun open(context: Context, preview: String? = null) {
            val i = Intent(context, ReportActivity::class.java)
            if (preview != null) i.putExtra(EXTRA_PREVIEW, preview)
            if (context !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}
