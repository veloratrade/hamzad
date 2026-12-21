package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsPolicyTest {
    private val I = GmsPolicy.Action.INSTALL
    private val R = GmsPolicy.Action.REMOVE
    private val N = GmsPolicy.Action.NONE

    @Test fun installsWhenOnAndMissing() = assertEquals(I, GmsPolicy.decide(true, true, false))
    @Test fun nothingWhenAlreadyThere() = assertEquals(N, GmsPolicy.decide(true, true, true))
    @Test fun nothingWhenPhoneHasNoGms() = assertEquals(N, GmsPolicy.decide(true, false, false))
    @Test fun removesWhenTurnedOff() = assertEquals(R, GmsPolicy.decide(false, true, true))
    @Test fun removesWhenOffEvenIfPhoneLostGms() = assertEquals(R, GmsPolicy.decide(false, false, true))
    @Test fun offAndAbsentIsNothing() = assertEquals(N, GmsPolicy.decide(false, true, false))
    @Test fun googlePackagesRecognised() {
        assertTrue(GmsPolicy.isGooglePackage("com.google.android.gms"))
        assertTrue(GmsPolicy.isGooglePackage("com.android.vending"))
        assertTrue(GmsPolicy.isGooglePackage("com.google.android.gsf"))
        assertFalse(GmsPolicy.isGooglePackage("com.supercell.clashofclans"))
        assertFalse(GmsPolicy.isGooglePackage("com.google.android.youtube"))
    }
    @Test fun freeSlotOnlyWhenEmpty() {
        assertTrue(GmsPolicy.removeAfterDelete(0))
        assertFalse(GmsPolicy.removeAfterDelete(1))
    }
}

class ErrorReportTest {
    @Test fun logcatArgsKeepTagsAndWarnings() {
        val a = ErrorReport.logcatArgs(500)
        assertEquals(listOf("logcat", "-d", "-v", "threadtime", "-t", "500"), a.take(6))
        assertTrue("MultiCloneEngine:V" in a)
        assertTrue("BlackBoxCore:V" in a)
        assertTrue("AndroidRuntime:V" in a)
        assertEquals("*:W", a.last())
    }

    @Test fun buildHasSections() {
        val r = ErrorReport.build(mapOf("نسخه" to "0.1.1"), "boom", "stack1", "log1")
        assertTrue(r.startsWith("گزارش خطای چندتایی"))
        assertTrue(r.contains("نسخه: 0.1.1"))
        assertTrue(r.contains("خطای راه‌اندازی موتور"))
        assertTrue(r.contains("stack1"))
        assertTrue(r.contains("log1"))
    }

    @Test fun buildWithoutInitError() {
        val r = ErrorReport.build(emptyMap(), null, "", null)
        assertFalse(r.contains("خطای راه‌اندازی موتور"))
        assertTrue(r.contains("(خطایی ثبت نشده)"))
        assertTrue(r.contains("(خالی)"))
    }

    @Test fun tailKeepsHeadAndNewest() {
        val text = "HEAD" + "x".repeat(10_000) + "NEWEST"
        val t = ErrorReport.tail(text, 1_000)
        assertTrue(t.length <= 1_000)
        assertTrue(t.startsWith("HEAD"))
        assertTrue(t.endsWith("NEWEST"))
    }

    @Test fun shortTextUntouched() = assertEquals("abc", ErrorReport.tail("abc", 10))

    @Test fun rotateKeepsNewest() = assertEquals("6789", ErrorReport.rotate("0123456789", 4))

    @Test fun crashEntryFormat() {
        val e = ErrorReport.crashEntry("t", "com.x:p0", "main", "java.lang.X\n\tat a\n\n")
        assertEquals("---- t  process=com.x:p0  thread=main\njava.lang.X\n\tat a\n", e)
    }

    @Test fun userMessageFallback() {
        assertEquals("خطای نامشخص", ErrorReport.userMessage(null))
        assertEquals("خطای نامشخص", ErrorReport.userMessage("  "))
        assertEquals(200, ErrorReport.userMessage("a".repeat(500)).length)
    }
}
