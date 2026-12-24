package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsPolicyTest {
    private val GMS = GmsPolicy.GMS
    private val GSF = GmsPolicy.GSF
    private val PLAY = GmsPolicy.VENDING
    private val ALL = setOf(GSF, GMS, PLAY)

    private data class Row(
        val name: String,
        val enabled: Boolean,
        val onPhone: Set<String>,
        val inSlot: Set<String>,
        val install: List<String>,
        val removeAll: Boolean,
    )

    // One row per situation a slot can be in when a copy is made or launched.
    private val table = listOf(
        Row("new slot, phone with Play", true, ALL, emptySet(), listOf(GSF, GMS, PLAY), false),
        Row("slot from 0.2.2 (all rolled back)", true, ALL, emptySet(), listOf(GSF, GMS, PLAY), false),
        Row("everything already there", true, ALL, ALL, emptyList(), false),
        Row("Play Store failed last time: retried", true, ALL, setOf(GSF, GMS), listOf(PLAY), false),
        Row("GMS failed last time: retried", true, ALL, setOf(GSF, PLAY), listOf(GMS), false),
        Row("phone without Play Store", true, setOf(GSF, GMS), emptySet(), listOf(GSF, GMS), false),
        Row("phone without GSF", true, setOf(GMS, PLAY), emptySet(), listOf(GMS, PLAY), false),
        Row("phone without GMS: nothing to give", true, setOf(GSF, PLAY), emptySet(), emptyList(), false),
        Row("phone without any Google", true, emptySet(), emptySet(), emptyList(), false),
        Row("setting off, slot has Google", false, ALL, ALL, emptyList(), true),
        Row("setting off, phone lost GMS", false, emptySet(), setOf(GMS), emptyList(), true),
        Row("setting off, only Play left", false, ALL, setOf(PLAY), emptyList(), true),
        Row("setting off, slot clean", false, ALL, emptySet(), emptyList(), false),
    )

    @Test fun planTable() {
        for (r in table) {
            val p = GmsPolicy.plan(r.enabled, r.onPhone, r.inSlot)
            assertEquals(r.name + ": install", r.install, p.install)
            assertEquals(r.name + ": removeAll", r.removeAll, p.removeAll)
        }
    }

    /** Never more than the three packages an app needs (0.2.2 tried ~16 all-or-nothing). */
    @Test fun neverInstallsOtherGooglePackages() {
        val phone = ALL + setOf("com.google.android.setupwizard", "com.google.android.partnersetup",
            "com.google.android.backuptransport", "com.google.android.feedback")
        assertEquals(listOf(GSF, GMS, PLAY), GmsPolicy.plan(true, phone, emptySet()).install)
    }

    @Test fun hasGmsTable() {
        val rows = listOf(
            ALL to true,
            setOf(GMS) to true,                 // optional ones failed: still has Play services
            setOf(GSF, GMS) to true,
            setOf(GSF, PLAY) to false,          // GMS failed
            emptySet<String>() to false,
        )
        for ((inSlot, want) in rows) assertEquals(inSlot.toString(), want, GmsPolicy.hasGms(inSlot))
    }

    @Test fun googlePackagesRecognised() {
        assertTrue(GmsPolicy.isGooglePackage("com.google.android.gms"))
        assertTrue(GmsPolicy.isGooglePackage("com.android.vending"))
        assertTrue(GmsPolicy.isGooglePackage("com.google.android.gsf"))
        assertFalse(GmsPolicy.isGooglePackage("com.supercell.clashofclans"))
        assertFalse(GmsPolicy.isGooglePackage("com.google.android.youtube"))
        assertFalse(GmsPolicy.isGooglePackage("com.hark.android"))
    }

    @Test fun freeSlotOnlyWhenEmpty() {
        assertTrue(GmsPolicy.removeAfterDelete(0))
        assertFalse(GmsPolicy.removeAfterDelete(1))
    }
}

class ErrorReportTest {
    /** 0.2.21: «علت‌های توقف» is newest first; a long one keeps the newest (first) lines. */
    @org.junit.Test fun exitsKeepNewest() {
        val lines = (1..400).map { "2026-12-24 16:%02d:00  :p$it  reason".format(it % 60) }
        val text = lines.joinToString("\n")
        val r = ErrorReport.build(linkedMapOf("v" to "1"), null, null, "", exits = text)
        org.junit.Assert.assertTrue(r.contains(lines.first()))
        org.junit.Assert.assertTrue(r.contains(ErrorReport.OLDER_REMOVED))
        org.junit.Assert.assertTrue(!r.contains(lines.last()))
        data class R(val text: String, val max: Int, val want: String)
        val t = listOf(R("a\nb\nc", 100, "a\nb\nc"), R("aaaa\nbbbb\ncccc" + "x".repeat(40), 9 + ErrorReport.OLDER_REMOVED.length + 1, "aaaa\nbbbb\n" + ErrorReport.OLDER_REMOVED))
        for (x in t) org.junit.Assert.assertEquals(x.text, x.want, ErrorReport.firstLines(x.text, x.max))
    }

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
        assertTrue(r.startsWith("گزارش خطای همزاد"))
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
