package com.velora.multiclone.core

import com.velora.multiclone.core.EngineRecovery.Running
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRecoveryTest {
    private val MIN = 60_000L

    @Test fun restoreAfterTable() {
        data class Row(val reason: Int?, val exitAge: Long?, val snapAge: Long?, val want: Boolean, val why: String)
        val rows = listOf(
            Row(EngineRecovery.REASON_SIGNALED, 5_000, 20_000, true, "killed (smoke kill -9, phone kill)"),
            Row(EngineRecovery.REASON_LOW_MEMORY, 5_000, 20_000, true, "low memory killer"),
            Row(EngineRecovery.REASON_CRASH, 5_000, 20_000, true, "server crash"),
            Row(EngineRecovery.REASON_CRASH_NATIVE, 5_000, 20_000, true, "native crash"),
            Row(EngineRecovery.REASON_ANR, 5_000, 20_000, true, "ANR"),
            Row(EngineRecovery.REASON_FREEZER, 5_000, 20_000, true, "freezer kill"),
            Row(EngineRecovery.REASON_OTHER, 5_000, 20_000, true, "system other (Samsung)"),
            Row(EngineRecovery.REASON_EXCESSIVE_RESOURCE_USAGE, 5_000, 20_000, true, "background cpu kill"),
            Row(EngineRecovery.REASON_UNKNOWN, 5_000, 20_000, true, "unknown"),
            Row(EngineRecovery.REASON_USER_REQUESTED, 5_000, 20_000, false, "force stop"),
            Row(EngineRecovery.REASON_USER_STOPPED, 5_000, 20_000, false, "user stopped"),
            Row(EngineRecovery.REASON_PACKAGE_UPDATED, 5_000, 20_000, false, "app update"),
            Row(EngineRecovery.REASON_PACKAGE_STATE_CHANGE, 5_000, 20_000, false, "disabled"),
            Row(EngineRecovery.REASON_PERMISSION_CHANGE, 5_000, 20_000, false, "permission revoked"),
            Row(EngineRecovery.REASON_SIGNALED, 11 * MIN, 20_000, false, "exit long ago"),
            Row(EngineRecovery.REASON_SIGNALED, 5_000, null, false, "no snapshot"),
            Row(null, null, 2 * MIN, true, "exit unknown, fresh snapshot"),
            Row(null, null, 11 * MIN, false, "exit unknown, old snapshot (reboot)"),
            Row(EngineRecovery.REASON_SIGNALED, -5, 20_000, false, "clock went back"),
        )
        for (r in rows) assertEquals(r.why, r.want, EngineRecovery.restoreAfter(r.reason, r.exitAge, r.snapAge))
    }

    @Test fun backoffTable() {
        val now = 100 * MIN
        // deaths in the last 10 min (current included) -> (restore, delay)
        val rows = listOf(
            0 to (true to 1_000L),
            1 to (true to 1_000L),
            2 to (true to 3_000L),
            3 to (true to 10_000L),
            4 to (true to 30_000L),
            5 to (true to 60_000L),
            6 to (false to 0L),
            9 to (false to 0L),
        )
        for ((n, want) in rows) {
            val deaths = (0 until n).map { now - it * 30_000L }
            val d = EngineRecovery.backoff(deaths, now)
            assertEquals("n=$n", want.first, d.restore)
            assertEquals("n=$n", want.second, d.delayMs)
        }
    }

    @Test fun oldDeathsDoNotCount() {
        val now = 100 * MIN
        val deaths = listOf(now - 11 * MIN, now - 20 * MIN, now - 30 * MIN, now - 40 * MIN, now - 50 * MIN, now - 60 * MIN, now)
        val d = EngineRecovery.backoff(deaths, now)
        assertTrue(d.restore); assertEquals(1, d.deathsInWindow); assertEquals(1_000L, d.delayMs)
        assertEquals(listOf(now), EngineRecovery.recent(deaths, now))
    }

    @Test fun snapshotRoundTrip() {
        val list = listOf(Running(0, "org.telegram.messenger"), Running(3, "com.whatsapp"), Running(0, "org.telegram.messenger"))
        val (t, back) = EngineRecovery.decode(EngineRecovery.encode(list, 1234L))
        assertEquals(1234L, t)
        assertEquals(listOf(Running(0, "org.telegram.messenger"), Running(3, "com.whatsapp")), back)
    }

    @Test fun snapshotDecodeTable() {
        val rows = listOf(
            null to (null to emptyList<Running>()),
            "" to (null to emptyList()),
            "t=5\n" to (5L to emptyList()),
            "t=x\n0\tcom.a.b\n" to (null to listOf(Running(0, "com.a.b"))),
            "t=1\n-1\tcom.a.b\n0\tnot a pkg\n0\tcom.ok.app\nzz\n" to (1L to listOf(Running(0, "com.ok.app"))),
        )
        for ((text, want) in rows) assertEquals(text.toString(), want, EngineRecovery.decode(text))
    }

    @Test fun keepAliveStopsAfterTwoEmptyChecks() {
        for ((n, want) in listOf(0 to false, 1 to false, 2 to true, 5 to true))
            assertEquals("n=$n", want, EngineRecovery.keepAliveShouldStop(n))
    }

    @Test fun keepAliveStartGraceTable() {
        // (empty checks in a row, ms since the last start) -> stop
        val rows = listOf(
            Pair(0, 0L) to false,
            Pair(2, 0L) to false,                 // just started at the tap: the copy may still be starting
            Pair(2, 40_000L) to false,
            Pair(5, 89_999L) to false,
            Pair(2, 90_000L) to true,
            Pair(1, 300_000L) to false,           // one empty check is never enough
            Pair(3, 300_000L) to true,
            Pair(2, Long.MAX_VALUE) to true,
        )
        for ((r, want) in rows) assertEquals(r.toString(), want, EngineRecovery.keepAliveShouldStop(r.first, r.second))
    }

    @Test fun newServerWaitTable() {
        // (age of the ":black" process in ms or null = none found, ms waited so far) -> keep waiting
        val rows = listOf(
            Pair(null, 0L) to true,               // Android has not started it yet
            Pair(null, 7_999L) to true,
            Pair(null, 8_000L) to false,
            Pair(500L, 0L) to true,               // just started: loading its copies
            Pair(30_000L, 19_999L) to true,
            Pair(30_000L, 20_000L) to false,      // bounded: a hung server is still reported
            Pair(60_000L, 1_000L) to true,
            Pair(60_001L, 0L) to false,           // an old server that does not answer is not "starting"
            Pair(-5L, 0L) to false,
            Pair(1_000L, -1L) to true,
        )
        for ((r, want) in rows) assertEquals(r.toString(), want, EngineRecovery.keepWaitingForNewServer(r.first, r.second))
    }

    @Test fun stabilityPromptTable() {
        // (asked before, battery unrestricted, notifications allowed) -> ask
        val rows = listOf(
            Triple(false, false, false) to true,
            Triple(false, true, false) to true,
            Triple(false, false, true) to true,
            Triple(false, true, true) to false,
            Triple(true, false, false) to false,
            Triple(true, true, true) to false,
        )
        for ((r, want) in rows) assertEquals(r.toString(), want, EngineRecovery.shouldAskStability(r.first, r.second, r.third))
    }

    @Test fun everyReasonHasPersianText() {
        for (code in 0..16) {
            val t = EngineRecovery.reasonPersian(code)
            assertFalse("code=$code", t.startsWith("کد "))
            assertTrue("code=$code", t.any { it in '\u0600'..'\u06FF' })
        }
        assertEquals("کد 99", EngineRecovery.reasonPersian(99))
    }

    @Test fun exitLineFormat() {
        val l = EngineRecovery.exitLine("2026-12-23 11:51:02", "com.velora.multiclone:black", 4242,
            EngineRecovery.REASON_SIGNALED, 9, "kill\nby x", 400, "engine-gone")
        assertEquals("2026-12-23 11:51:02  com.velora.multiclone:black  pid=4242  با سیگنال بسته شد (2, status=9)  importance=400  «kill by x»  summary=engine-gone", l)
        val m = EngineRecovery.exitLine("t", "p", 1, EngineRecovery.REASON_LOW_MEMORY, 0, null, 125, " ")
        assertEquals("t  p  pid=1  اندروید برای کمبود حافظه بست (3)  importance=125", m)
    }

    @Test fun mergeExitLinesDedupesAndCaps() {
        assertEquals(listOf("a", "b", "c"), EngineRecovery.mergeExitLines(listOf("a", "b"), listOf("b", "c", "")))
        assertEquals(listOf("c", "d"), EngineRecovery.mergeExitLines(listOf("a", "b"), listOf("c", "d"), max = 2))
    }

    @Test fun deathLogsKeepNewestTwo() {
        val names = listOf("engine-death-1766470000000.txt", "crash.log", "engine-death-1766471000000.txt", "engine-death-1766472000000.txt")
        assertEquals(listOf("engine-death-1766470000000.txt"), EngineRecovery.deathLogsToDelete(names))
        assertEquals(emptyList<String>(), EngineRecovery.deathLogsToDelete(names.take(2)))
    }

    @Test fun reportKeepsStopSectionsWhenTrimmed() {
        val r = ErrorReport.build(mapOf("نسخه" to "0.2.15"), null, "E".repeat(50_000), "L".repeat(50_000) + "NEWEST",
            maxChars = 20_000, exits = "EXIT-LINE", engineDeathLog = "DEATH-LOG")
        assertTrue(r.length <= 20_000)
        assertTrue(r.contains("== علت‌های توقف ==\nEXIT-LINE"))
        assertTrue(r.contains("== لاگ لحظه‌ی توقف موتور ==\nDEATH-LOG"))
        assertTrue(r.endsWith("NEWEST\n"))
        assertTrue(r.indexOf("علت‌های توقف") < r.indexOf("NEWEST"))
        val empty = ErrorReport.build(emptyMap(), null, null, null, exits = "", engineDeathLog = "")
        assertTrue(empty.contains("(اندروید توقفی ثبت نکرده)"))
        assertTrue(empty.contains("(توقفی از موتور ثبت نشده)"))
        // without the new sections: unchanged behaviour
        assertFalse(ErrorReport.build(emptyMap(), null, "x", "y").contains("علت‌های توقف"))
    }
}
