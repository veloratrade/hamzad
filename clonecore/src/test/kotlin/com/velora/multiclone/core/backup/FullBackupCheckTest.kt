package com.velora.multiclone.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FullBackupCheckTest {
    @Test
    fun parsesOwners() {
        assertEquals(FullBackupCheck.RealKey(3, "com.hark.android", "k"), FullBackupCheck.realKey(arrayOf("3", "com.hark.android", "k")))
        assertNull(FullBackupCheck.realKey(null))
        assertNull(FullBackupCheck.realKey(arrayOf("x", "a", "k")))
        assertNull(FullBackupCheck.realKey(arrayOf("1", "", "k")))
        assertNull(FullBackupCheck.realKey(arrayOf("1", "a")))
    }

    @Test
    fun listsOnlyCopiesWithLiveHardwareKeys() {
        val keys = listOf(
            FullBackupCheck.RealKey(0, "com.hark.android", "session"),
            FullBackupCheck.RealKey(1, "com.hark.android", "old"), // deleted by the copy
            FullBackupCheck.RealKey(2, "ir.bank", "bio"),
            FullBackupCheck.RealKey(9, "gone.app", "k"),            // no such copy any more
        )
        val copies = listOf("ir.bank" to 2, "com.hark.android" to 0, "com.hark.android" to 1, "org.telegram.messenger" to 0)
        val out = FullBackupCheck.copiesWithHardwareKeys(keys, copies) { it.alias == "old" }
        assertEquals(listOf("ir.bank" to 2, "com.hark.android" to 0), out)
        assertEquals(emptyList<Pair<String, Int>>(), FullBackupCheck.copiesWithHardwareKeys(emptyList(), copies))
    }
}
