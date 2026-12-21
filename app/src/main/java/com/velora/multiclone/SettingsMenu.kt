package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast

/**
 * «تنظیمات» (⚙ on the main screen, the bottom bar of the copy detail): the options of 0.2.3's
 * overflow menu, unchanged — «سرویس‌های گوگل در نسخه‌ها», «گزارش خطا», «درباره»; 0.2.7 adds
 * «پشتیبان‌گیری و بازیابی».
 */
object SettingsMenu {
    fun show(activity: Activity, anchor: View, onChanged: () -> Unit = {}) {
        val popup = PopupMenu(activity, anchor)
        popup.menuInflater.inflate(R.menu.main, popup.menu)
        popup.menu.findItem(R.id.menu_google)?.isChecked = Settings.googleServices(activity)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_google -> { toggleGoogle(activity); onChanged(); true }
                R.id.menu_backup -> {
                    activity.startActivity(Intent(activity, com.velora.multiclone.backup.BackupActivity::class.java)); true
                }
                R.id.menu_report -> { ReportDialog.open(activity); true }
                R.id.menu_about -> { activity.startActivity(Intent(activity, AboutActivity::class.java)); true }
                else -> false
            }
        }
        popup.show()
    }

    /** Same switch and message as 0.2.3 (applies to every copy from its next start). */
    fun toggleGoogle(activity: Activity): Boolean {
        val on = !Settings.googleServices(activity)
        Settings.setGoogleServices(activity, on)
        Toast.makeText(
            activity, if (on) R.string.google_services_on else R.string.google_services_off, Toast.LENGTH_LONG
        ).show()
        return on
    }
}
