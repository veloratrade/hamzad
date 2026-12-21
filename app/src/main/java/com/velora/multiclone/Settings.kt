package com.velora.multiclone

import android.content.Context
import com.velora.multiclone.core.GmsPolicy

/** User settings, stored in the host app's own preferences (not inside any copy). */
object Settings {
    private const val PREFS = "multiclone_settings"
    private const val KEY_GMS = "google_services_in_clones"
    private const val KEY_GMS_SLOT = "google_services_slot_"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** «سرویس‌های گوگل در نسخه‌ها» (settings screen): on by default. */
    fun googleServices(context: Context): Boolean = prefs(context).getBoolean(KEY_GMS, true)

    /** Sets the global switch; every slot follows it again (clears the per-copy choices). */
    fun setGoogleServices(context: Context, on: Boolean) {
        val p = prefs(context)
        val e = p.edit().putBoolean(KEY_GMS, on)
        for (k in p.all.keys) if (k.startsWith(KEY_GMS_SLOT)) e.remove(k)
        e.apply()
    }

    /** The switch on a copy's screen: applies to the copy's slot (all copies with its number). */
    fun googleServicesForSlot(context: Context, slot: Int): Boolean {
        val p = prefs(context)
        val key = KEY_GMS_SLOT + slot
        val override = if (p.contains(key)) p.getBoolean(key, true) else null
        return GmsPolicy.effective(googleServices(context), override)
    }

    fun setGoogleServicesForSlot(context: Context, slot: Int, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_GMS_SLOT + slot, on).apply()
    }
}
