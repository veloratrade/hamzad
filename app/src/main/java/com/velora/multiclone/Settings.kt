package com.velora.multiclone

import android.content.Context

/** User settings, stored in the host app's own preferences (not inside any copy). */
object Settings {
    private const val PREFS = "multiclone_settings"
    private const val KEY_GMS = "google_services_in_clones"

    /** «سرویس‌های گوگل در نسخه‌ها»: on by default. */
    fun googleServices(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GMS, true)

    fun setGoogleServices(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_GMS, on).apply()
    }
}
