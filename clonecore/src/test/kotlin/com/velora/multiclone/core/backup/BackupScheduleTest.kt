package com.velora.multiclone.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupScheduleTest {
    @Test
    fun afterAddTable() {
        // created, autoOn, signedIn, expected
        val rows = listOf(
            listOf(1, true, true, true),
            listOf(3, true, true, true),
            listOf(0, true, true, false),
            listOf(1, false, true, false),
            listOf(1, true, false, false),
            listOf(-1, true, true, false),
        )
        for (r in rows) {
            assertEquals(r.toString(), r[3], BackupSchedule.backupAfterAdd(r[0] as Int, r[1] as Boolean, r[2] as Boolean))
        }
    }

    @Test
    fun networkTable() {
        // owner 2026-12-22: Wi-Fi AND mobile data. constraint name, expected value
        val rows = listOf(
            "unmeteredNetwork (Wi-Fi only)" to false,
            "charging" to false,
            "deviceIdle" to false,
            "storageNotLow" to true,
            "batteryNotLow" to true,
        )
        val c = BackupSchedule.constraints
        val actual = mapOf(
            "unmeteredNetwork (Wi-Fi only)" to c.unmeteredNetwork,
            "charging" to c.charging,
            "deviceIdle" to c.deviceIdle,
            "storageNotLow" to c.storageNotLow,
            "batteryNotLow" to c.batteryNotLow,
        )
        for ((name, expected) in rows) assertEquals(name, expected, actual[name])
    }

    @Test
    fun twiceADayNotOnlyWhenChargingAndIdle() {
        assertEquals(12L, BackupSchedule.PERIOD_HOURS)
        assertFalse(BackupSchedule.constraints.charging)
        assertFalse(BackupSchedule.constraints.deviceIdle)
        assertFalse(BackupSchedule.constraints.unmeteredNetwork)
        assertTrue(BackupSchedule.constraints.storageNotLow)
    }
}
