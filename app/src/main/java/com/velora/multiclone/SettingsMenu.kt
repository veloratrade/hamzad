package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast

/**
 * «تنظیمات» (⚙ on the main screen, the bottom bar of the copy detail): the options of 0.2.3's
 * overflow menu, unchanged — «سرویس‌های گوگل در نسخه‌ها», «گزارش خطا», «درباره»; 0.2.7 adds
 * «پشتیبان‌گیری و بازیابی»; 0.2.22 adds «کلون‌های حذف‌شده».
 */
object SettingsMenu {
    fun show(activity: Activity, anchor: View, onChanged: () -> Unit = {}) {
        val popup = PopupMenu(activity, anchor)
        popup.menuInflater.inflate(R.menu.main, popup.menu)
        popup.menu.findItem(R.id.menu_google)?.isChecked = Settings.googleServices(activity)
        // 0.2.21: no backup item for a guest; «ورود با حساب گوگل» / «حساب گوگل» otherwise
        popup.menu.findItem(R.id.menu_backup)?.let { item ->
            when (accountEntry(activity, null)) {
                com.velora.multiclone.core.SignInScreen.Entry.NONE -> item.isVisible = false
                com.velora.multiclone.core.SignInScreen.Entry.SIGN_IN -> item.setTitle(R.string.sign_in_menu)
                com.velora.multiclone.core.SignInScreen.Entry.ACCOUNT -> item.setTitle(R.string.account_menu)
            }
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.menu_google -> { toggleGoogle(activity); onChanged(); true }
                R.id.menu_backup -> {
                    activity.startActivity(Intent(activity, com.velora.multiclone.backup.BackupActivity::class.java)); true
                }
                R.id.menu_trash -> { activity.startActivity(Intent(activity, DeletedClonesActivity::class.java)); true }
                R.id.menu_report -> { ReportDialog.open(activity); true }
                R.id.menu_about -> { activity.startActivity(Intent(activity, AboutActivity::class.java)); true }
                else -> false
            }
        }
        popup.show()
    }

    /**
     * 0.2.21: the Google account entry of the settings. [preview] (debug builds only): «guest» or
     * «signed_in» drawn as in a build with Google sign-in, for the smoke's screenshots.
     */
    fun accountEntry(context: android.content.Context, preview: String?): com.velora.multiclone.core.SignInScreen.Entry {
        val p = if (BuildConfig.DEBUG) preview else null
        val prefs = com.velora.multiclone.backup.BackupPrefs
        val configured = prefs.googleConfigured || p != null
        val signedIn = if (p != null) p == "signed_in" else prefs.account(context) != null
        return com.velora.multiclone.core.SignInScreen.entry(configured, signedIn)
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
