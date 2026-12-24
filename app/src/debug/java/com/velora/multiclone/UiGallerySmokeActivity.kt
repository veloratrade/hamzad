package com.velora.multiclone

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.velora.multiclone.core.Clone

/**
 * Debug builds only (0.2.17): opens one dialog / menu / screen of the app for the UI screenshots
 * (owner request: every place in the old look restyled; before/after shots).
 * `am start -n com.velora.multiclone/.UiGallerySmokeActivity --es show <name>` with <name> one of
 * error, report, report_send (0.2.20), signin_out / signin_in / signin_guest (0.2.20),
 * signin_restoring / signin_restored / settings_guest / settings_in / report_sending / report_queued /
 * report_sent / report_failed / report_off (0.2.21), stability, delete, rename, color, missing, popup, backup. Shows it with the real
 * code path (nothing is confirmed: the smoke only takes a screenshot and presses BACK) and logs
 * "UI_SHOWN <name>" (tag MCSMOKE). Theme.Hamzad, like the main screen the dialogs open from.
 */
class UiGallerySmokeActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val anchor = View(this)
        root.addView(anchor, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.END).apply { topMargin = 120 })
        setContentView(root)
        val show = intent.getStringExtra("show") ?: "error"
        root.post { open(show, anchor) }
    }

    private fun open(show: String, anchor: View) {
        when (show) {
            "error" -> ReportDialog.showError(this, getString(R.string.engine_init_title), getString(R.string.launch_failed))
            "report" -> ReportDialog.open(this)
            // 0.2.20: «ارسال گزارش» drawn as in a build with the reports token (nothing is sent)
            "report_send" -> ReportDialog.open(this, previewSend = true)
            "popup" -> SettingsMenu.show(this, anchor)
            "backup" -> { startActivity(Intent(this, com.velora.multiclone.backup.BackupActivity::class.java)); finish() }
            // 0.2.20 sign-in screen redesign, drawn as signed out / signed in / guest (nothing is saved)
            "signin_out", "signin_in", "signin_guest", "signin_restoring", "signin_restored" -> {
                startActivity(Intent(this, com.velora.multiclone.backup.BackupActivity::class.java)
                    .putExtra(com.velora.multiclone.backup.BackupActivity.EXTRA_SMOKE_PREVIEW,
                        mapOf("signin_out" to "signed_out", "signin_in" to "signed_in", "signin_guest" to "guest",
                            "signin_restoring" to "restoring", "signin_restored" to "restored").getValue(show)))
                finish()
            }
            // 0.2.21: the settings' Google account row as a guest sees it (no backup entry) / signed in
            "settings_guest", "settings_in" -> {
                startActivity(Intent(this, AdvancedSettingsActivity::class.java)
                    .putExtra(AdvancedSettingsActivity.EXTRA_SMOKE_PREVIEW, if (show == "settings_guest") "guest" else "signed_in"))
                finish()
            }
            // 0.2.21: the report screen's one button in each state (nothing is sent)
            "report_sending", "report_queued", "report_sent", "report_failed", "report_off" -> {
                ReportActivity.open(this, show.removePrefix("report_"))
                finish()
            }
            else -> {
                val app = application
                Engine.run({ Engine.listClones(app).firstOrNull() }) { r ->
                    val c: Clone? = r.getOrNull()
                    if (c == null || isDestroyed) { Log.i(TAG, "UI_NOCLONE $show"); return@run }
                    when (show) {
                        "stability" -> StabilityPrompt.ask(this, c) {}
                        "delete" -> CloneActions.confirmDelete(this, c) {}
                        "rename" -> CloneActions.rename(this, c) {}
                        "color" -> CloneActions.pickColor(this, c) {}
                        "missing" -> MissingApps.offer(this, c)
                        else -> { Log.i(TAG, "UI_UNKNOWN $show"); return@run }
                    }
                    Log.i(TAG, "UI_SHOWN $show")
                }
                return
            }
        }
        Log.i(TAG, "UI_SHOWN $show")
    }

    private companion object { const val TAG = "MCSMOKE" }
}
