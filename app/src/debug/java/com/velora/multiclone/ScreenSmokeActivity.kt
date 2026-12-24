package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Debug builds only (0.2.4+): opens a screen that is not exported, for the emulator smoke's
 * screenshots. `am start -n com.velora.multiclone/.ScreenSmokeActivity --es pkg <pkg> --ei slot <n>`
 * = copy detail; `--es screen <name>` (0.2.8) = copies | stats | cleanup | settings | security |
 * notifications | about | pick | pickloading (0.2.20) | drawer (home with the ☰ drawer open). Logs "SCREEN_OPENED".
 */
class ScreenSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen")
        val target: Intent = when (screen) {
            null, "detail" -> Intent(this, CopyDetailActivity::class.java)
                .putExtra(CopyDetailActivity.EXTRA_PKG, intent.getStringExtra("pkg") ?: "com.velora.mcsmoke")
                .putExtra(CopyDetailActivity.EXTRA_SLOT, intent.getIntExtra("slot", 0))
            "copies" -> Intent(this, CopiesActivity::class.java)
            "stats" -> Intent(this, StatsActivity::class.java)
            "cleanup" -> Intent(this, CleanupActivity::class.java)
            "settings" -> Intent(this, AdvancedSettingsActivity::class.java)
            "security" -> Intent(this, SecurityActivity::class.java)
            "notifications" -> Intent(this, NotificationsActivity::class.java)
            "about" -> Intent(this, AboutActivity::class.java)
            "pick" -> Intent(this, PickAppActivity::class.java)
            // 0.2.20: the picker held in its loading state («در حال بارگذاری برنامه‌ها…») for the screenshot
            "pickloading" -> Intent(this, PickAppActivity::class.java).putExtra("smoke_hold_loading", true)
            "drawer" -> Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_DRAWER, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            else -> { Log.i("MCSMOKE", "SCREEN_UNKNOWN $screen"); finish(); return }
        }
        startActivity(target)
        Log.i("MCSMOKE", if (screen == null) "DETAIL_OPENED ${target.getStringExtra(CopyDetailActivity.EXTRA_PKG)}" else "SCREEN_OPENED $screen")
        finish()
    }
}
