package com.velora.multiclone.core

/**
 * Whether a copy's virtual user should get Google Play services + Play Store
 * (setting «سرویس‌های گوگل در نسخه‌ها»). Applied when a copy is made and again before
 * every launch, so copies made by older versions pick it up too.
 */
object GmsPolicy {
    enum class Action { INSTALL, REMOVE, NONE }

    /** Packages the engine installs from the phone into each virtual user for this setting. */
    val GOOGLE_PACKAGES = setOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
    )

    fun isGooglePackage(pkg: String): Boolean =
        pkg in GOOGLE_PACKAGES || pkg == "com.google.android.gsf.login" ||
            pkg == "com.google.android.play.games"

    fun decide(enabled: Boolean, phoneHasGms: Boolean, installedInSlot: Boolean): Action = when {
        enabled && phoneHasGms && !installedInSlot -> Action.INSTALL
        !enabled && installedInSlot -> Action.REMOVE
        else -> Action.NONE
    }

    /** After a copy is deleted: free the slot's Google services when no copy is left there. */
    fun removeAfterDelete(remainingClonesInSlot: Int): Boolean = remainingClonesInSlot == 0
}
