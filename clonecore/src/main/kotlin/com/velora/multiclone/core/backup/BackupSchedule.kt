package com.velora.multiclone.core.backup

/**
 * 0.2.10 (owner): when the automatic backup runs. Every [PERIOD_HOURS] hours, and once
 * [AFTER_ADD_DELAY_MINUTES] minutes after copies were added (so a new copy is in a backup the
 * same day, not only on the next daily run). Before 0.2.10: once a day while charging, idle and
 * on Wi-Fi. Kept: an unmetered network (Wi-Fi, so a large backup never uses mobile data) and
 * storage not low; dropped: charging and idle. Pure; the app maps it onto WorkManager.
 */
object BackupSchedule {
    const val PERIOD_HOURS = 12L
    const val AFTER_ADD_DELAY_MINUTES = 2L

    data class Constraints(
        val unmeteredNetwork: Boolean,
        val charging: Boolean,
        val deviceIdle: Boolean,
        val storageNotLow: Boolean,
        val batteryNotLow: Boolean,
    )

    val constraints = Constraints(unmeteredNetwork = true, charging = false, deviceIdle = false, storageNotLow = true, batteryNotLow = true)

    /** A backup is queued after an add only when a copy was really made and auto backup is on. */
    fun backupAfterAdd(created: Int, autoOn: Boolean, signedIn: Boolean): Boolean = created > 0 && autoOn && signedIn
}
