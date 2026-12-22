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
    fun twiceADayNotOnlyWhenChargingAndIdle() {
        assertEquals(12L, BackupSchedule.PERIOD_HOURS)
        assertFalse(BackupSchedule.constraints.charging)
        assertFalse(BackupSchedule.constraints.deviceIdle)
        assertTrue(BackupSchedule.constraints.unmeteredNetwork)
        assertTrue(BackupSchedule.constraints.storageNotLow)
    }
}
