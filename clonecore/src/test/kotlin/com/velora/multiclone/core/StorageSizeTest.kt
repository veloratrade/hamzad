package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageSizeTest {
    private val mb = 1024L * 1024L

    @Test fun underOneMegabyte() {
        assertEquals("کمتر از ۱ مگابایت", StorageSize.format(0))
        assertEquals("کمتر از ۱ مگابایت", StorageSize.format(-5))
        assertEquals("کمتر از ۱ مگابایت", StorageSize.format(mb - 1))
    }

    @Test fun megabytesInPersianDigits() {
        assertEquals("۱ مگابایت", StorageSize.format(mb))
        assertEquals("۲۴۰ مگابایت", StorageSize.format(240 * mb))
        assertEquals("۲۴۱ مگابایت", StorageSize.format(240 * mb + mb / 2))
    }

    @Test fun gigabytesWithOneDecimal() {
        assertEquals("۱ گیگابایت", StorageSize.format(1024 * mb))
        assertEquals("۱٫۵ گیگابایت", StorageSize.format(1536 * mb))
        assertEquals("۱۲٫۳ گیگابایت", StorageSize.format((12.3 * 1024 * mb).toLong()))
    }
}
