package com.velora.multiclone

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug builds only (0.2.15+): builds «گزارش خطا» exactly as the app does (ReportDialog.collect),
 * logs what its stop-cause sections hold ("MCSMOKE REPORT ...") and shows the report's top part
 * (header, «علت‌های توقف», «لاگ لحظه‌ی توقف موتور») for the emulator smoke's screenshot; closes
 * itself 8 s later.
 */
class ReportSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(this).apply {
            setTextColor(Color.BLACK)
            textSize = 11f
            textDirection = View.TEXT_DIRECTION_ANY_RTL
            setPadding(24, 48, 24, 24)
            text = "…"
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.WHITE); addView(tv) })
        Thread {
            val r = ReportDialog.collect(applicationContext)
            val exits = section(r, "== علت‌های توقف ==")
            val death = section(r, "== لاگ لحظه‌ی توقف موتور ==")
            val black = exits.lines().count { it.contains("$packageName:black") }
            val signaled = exits.lines().count { it.contains("$packageName:black") && it.contains("(2,") }
            Log.i("MCSMOKE", "REPORT chars=${r.length} exitsLines=${exits.lines().count { it.isNotBlank() }} blackExits=$black " +
                "blackSignaled=$signaled deathLog=${death.length} deathHasRestore=${death.contains("MultiCloneLink") || death.contains("علت:")} " +
                "header=${r.lineSequence().take(12).joinToString("|").replace('\n', ' ').take(600)}")
            exits.lines().filter { it.isNotBlank() }.take(8).forEach { Log.i("MCSMOKE", "REPORT_EXIT $it") }
            val head = r.substring(0, r.indexOf("== خطاهای ثبت‌شده ==").takeIf { it > 0 } ?: minOf(r.length, 8000))
            runOnUiThread {
                tv.text = head.lines().take(70).joinToString("\n") { it.take(160) }
                // Never left on top of Hamzad's task (later phases open the main screen).
                tv.postDelayed({ finish() }, 8_000)
            }
        }.start()
    }

    private fun section(report: String, title: String): String {
        val i = report.indexOf(title)
        if (i < 0) return ""
        val start = i + title.length
        val end = report.indexOf("\n== ", start).takeIf { it > 0 } ?: report.length
        return report.substring(start, end).trim()
    }
}
