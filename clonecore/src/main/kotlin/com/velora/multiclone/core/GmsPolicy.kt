package com.velora.multiclone.core

/**
 * Google Play services in copies (setting «سرویس‌های گوگل در نسخه‌ها», on by default).
 *
 * This is the one place that decides which of the phone's Google packages a copy's virtual
 * user gets, and whether the copy then has Google Play services. [plan] runs when a copy is
 * made and again before every launch, so a slot that is missing something picks it up later.
 *
 * Why (0.2.3): 0.1.1–0.2.2 installed ~16 Google packages (setup wizard, partner setup, backup,
 * sync adapters, …) all-or-nothing: the first one the engine could not install (on the emulator
 * the 32-bit-only setup wizard) rolled back *all* of them, Google Play services included. So no
 * copy ever had `com.google.android.gms`, and apps like Hark posted "Get Google Play services".
 * Now only the three packages an app needs are installed, each on its own, and only a missing
 * Google Play services counts as failure.
 */
object GmsPolicy {
    const val GMS = "com.google.android.gms"
    const val GSF = "com.google.android.gsf"
    const val VENDING = "com.android.vending"

    /**
     * Packages copied from the phone into each slot, in install order. GoogleApiAvailability
     * needs GMS with Google's signature and Play Store with the same signature; GSF is the
     * services framework GMS uses. Nothing else is installed.
     */
    val GOOGLE_PACKAGES: List<String> = listOf(GSF, GMS, VENDING)

    /** A copy has Google Play services iff this one is in its slot. */
    val REQUIRED: Set<String> = setOf(GMS)

    fun isGooglePackage(pkg: String): Boolean =
        pkg in GOOGLE_PACKAGES || pkg == "com.google.android.gsf.login" ||
            pkg == "com.google.android.play.games"

    /**
     * The setting for one slot: the slot's own choice (the switch on a copy's screen; it applies
     * to every copy with that number, since they share the slot's Google services), else the
     * global «سرویس‌های گوگل در نسخه‌ها».
     */
    fun effective(global: Boolean, slotOverride: Boolean?): Boolean = slotOverride ?: global

    /** What to do to one slot. [install] in this order; [removeAll] = remove every Google package. */
    data class Plan(val install: List<String>, val removeAll: Boolean) {
        val isNoop: Boolean get() = install.isEmpty() && !removeAll
    }

    /**
     * @param enabled the setting
     * @param onPhone Google packages installed and enabled on the phone (from [GOOGLE_PACKAGES])
     * @param inSlot Google packages already installed in the slot
     */
    fun plan(enabled: Boolean, onPhone: Set<String>, inSlot: Set<String>): Plan = when {
        !enabled -> Plan(emptyList(), removeAll = inSlot.any { isGooglePackage(it) })
        // Without Google Play services on the phone there is nothing for a copy to use.
        GMS !in onPhone -> Plan(emptyList(), removeAll = false)
        else -> Plan(GOOGLE_PACKAGES.filter { it in onPhone && it !in inSlot }, removeAll = false)
    }

    /**
     * After installing a plan: does the copy have Google Play services? Only a missing [REQUIRED]
     * package counts; a failed optional one is reported and retried next launch, never undoes GMS.
     */
    fun hasGms(inSlotAfter: Set<String>): Boolean = REQUIRED.all { it in inSlotAfter }

    /** After a copy is deleted: free the slot's Google services when no copy is left there. */
    fun removeAfterDelete(remainingClonesInSlot: Int): Boolean = remainingClonesInSlot == 0
}
