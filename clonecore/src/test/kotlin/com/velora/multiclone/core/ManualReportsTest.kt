package com.velora.multiclone.core

import com.velora.multiclone.core.ManualReports.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.20 «ارسال گزارش»: pure parts, one table per rule. */
class ManualReportsTest {
    private val day = CrashReports.DAY_MS
    private val now = 1_800_000_000_000L

    private val device = CrashReports.Device("samsung", "SM-A266B", "17", 37, "One UI 9.0")

    private fun report(
        logcat: String, errors: String = "(خطایی ثبت نشده)", exits: String = "black (2, SIGNALED)",
        maxChars: Int = 1_000_000,
    ) = ErrorReport.build(
        linkedMapOf("نسخه‌ی همزاد" to "0.2.20", "دستگاه" to "samsung SM-A266B"),
        null, errors, logcat, maxChars = maxChars, exits = exits, engineDeathLog = "", processes = "org.telegram.messenger pid 4242",
    )

    @Test fun tagTable() {
        val t = listOf(
            "12-23 23:14:48.123  1234  5678 W MultiCloneEngine: hello" to "MultiCloneEngine",
            "12-23 23:14:48.123  1234  5678 I ActivityManager: Killing 4242:com.velora.multiclone:black" to "ActivityManager",
            "12-23 23:14:48.123  1234  5678 E AndroidRuntime : FATAL EXCEPTION: main" to "AndroidRuntime",
            "12-23 23:14:48.123 10001 10002 W Telegram: message text" to "Telegram",
            "\tat a.b.C.d(C.java:1)" to null,
            "--------- beginning of main" to null,
            "" to null,
        )
        for ((line, want) in t) assertEquals(line, want, ManualReports.tagOf(line))
    }

    @Test fun filterLogcatTable() {
        data class Row(val name: String, val input: String, val kept: List<String>, val dropped: Int)
        val ours = "12-23 23:14:48.100  100  101 I MultiCloneLink: bound"
        val am = "12-23 23:14:48.200 1000 1001 I ActivityManager: Killing 4242:com.velora.multiclone:black (adj 0): killDueToPackageUpdate"
        val copy = "12-23 23:14:48.300  200  201 W Telegram: chat with Ali opened"
        val junk = "random text without a header"
        val t = listOf(
            Row("ours kept", ours, listOf(ours), 0),
            Row("system kept", am, listOf(am), 0),
            Row("copy line dropped", copy, emptyList(), 1),
            Row("unparsable dropped", junk, emptyList(), 1),
            Row("marker kept", "--------- beginning of crash", listOf("--------- beginning of crash"), 0),
            Row("mixed, order kept", listOf(ours, copy, am, junk).joinToString("\n"), listOf(ours, am), 2),
            Row("empty", "", emptyList(), 0),
        )
        for (r in t) {
            val (kept, dropped) = ManualReports.filterLogcat(r.input)
            assertEquals(r.name, r.kept.joinToString("\n"), kept)
            assertEquals(r.name, r.dropped, dropped)
        }
    }

    @Test fun sanitizeTable() {
        val log = listOf(
            "12-23 23:14:48.100  100  101 W MultiCloneEngine: account ali.rezaei@gmail.com failed",
            "12-23 23:14:48.200  200  201 W Telegram: secret chat text",
            "12-23 23:14:48.300  100  101 I MultiCloneLink: url https://example.com/u/123?token=abc",
        ).joinToString("\n")
        val out = ManualReports.sanitize(report(log, errors = "Account {name=ali@x.ir, type=com.google}\nphone=+989121234567"))
        // (must contain, must not contain)
        val t = listOf(
            "[email]" to "ali.rezaei@gmail.com",
            "Account {name=[account]" to "ali@x.ir",
            "https://example.com/[…]" to "token=abc",
            "MultiCloneLink" to "secret chat text",
            "1 log lines of other apps or copies removed" to "+989121234567",
            "org.telegram.messenger" to "Telegram: secret",   // package names stay, copy log lines go
            "== علت‌های توقف ==" to "\u0000",
        )
        for ((has, hasNot) in t) {
            assertTrue("missing [$has]\n$out", out.contains(has))
            assertFalse("leaked [$hasNot]\n$out", out.contains(hasNot))
        }
        // log part cut from its front by ErrorReport (titles gone): what follows the mark is filtered too
        val cut = ManualReports.sanitize(report(log, maxChars = 120_000).let {
            val m = it.lastIndexOf("== خطاهای ثبت‌شده ==")
            it.substring(0, m) + ErrorReport.TRIM_MARK + "\n" + log
        })
        assertFalse(cut, cut.contains("secret chat text"))
        assertTrue(cut, cut.contains("MultiCloneLink"))
        // no logcat section: only redaction
        assertEquals("[email] x", ManualReports.sanitize("a@b.com x"))
    }

    @Test fun fitTable() {
        val lines = (1..4000).joinToString("\n") { "12-23 23:14:48.100  100  101 I MultiCloneLink: line $it" }
        val big = report(lines)
        data class Row(val name: String, val input: String, val max: Int, val mustHave: List<String>, val mustNot: List<String>)
        val t = listOf(
            Row("short unchanged", report("x"), 56_000, listOf("== logcat ==", "x"), listOf("removed")),
            Row("long: head kept, newest log kept", big, 20_000,
                listOf("گزارش خطای همزاد", "== علت‌های توقف ==", "== پردازش‌های نسخه‌ها ==", "== خطاهای ثبت‌شده ==", "line 4000", "older log lines removed"),
                listOf("line 1\n", "line 2\n")),
            // ErrorReport (120 000 chars) already cut the log part's front, titles included
            Row("pre-trimmed by ErrorReport: head still kept", report(lines, maxChars = 120_000), 20_000,
                listOf("گزارش خطای همزاد", "== علت‌های توقف ==", "== پردازش‌های نسخه‌ها ==", "line 4000", "older log lines removed"),
                listOf("line 1\n")),
            Row("head too long: clipped, log still there", report("12-23 23:14:48.100  100  101 I MultiCloneLink: newest", exits = "e".repeat(30_000)), 10_000,
                listOf("گزارش خطای همزاد", "(cut)", "newest"), emptyList()),
        )
        for (r in t) {
            val out = ManualReports.fit(r.input, r.max)
            assertTrue("${r.name}: ${out.length} > ${r.max}", out.length <= r.max)
            for (s in r.mustHave) assertTrue("${r.name}: missing [$s]", out.contains(s))
            for (s in r.mustNot) assertFalse("${r.name}: has [$s]", out.contains(s))
        }
    }

    @Test fun trimOldestTable() {
        val log = "== logcat ==\n" + (1..100).joinToString("\n") { "line $it" }
        val t = listOf(
            Triple(log, 10_000, log),
            Triple("== logcat ==\nabc", 5, "abc".let { "== logcat ==\nabc".takeLast(5) }),
        )
        for ((input, max, want) in t) assertEquals(want, ManualReports.trimOldest(input, max))
        val cut = ManualReports.trimOldest(log, 120)
        assertTrue(cut.length <= 120)
        assertTrue(cut.startsWith("== logcat ==\n…(older log lines removed)…\nline "))
        assertTrue(cut.endsWith("line 100"))
    }

    @Test fun titleAndBody() {
        val title = ManualReports.title(device, "0.2.20", "2026-12-23 19:44:48")
        assertEquals("[manual] Hamzad 0.2.20 – samsung SM-A266B, Android 17 (2026-12-23 19:44:48 UTC)", title)
        val body = ManualReports.body(device, "0.2.20", 23, "2026-12-23 19:44:48", report("x", errors = "x ``` y"))
        val t = listOf("<!-- hamzad-manual -->", "- Device: samsung SM-A266B", "- Android: 17 (API 37)",
            "- OS skin: One UI 9.0", "- Hamzad: 0.2.20 (23)", "گزارش خطای همزاد")
        for (s in t) assertTrue("missing [$s]", body.contains(s))
        assertEquals("only the fences", 2, Regex("```").findAll(body).count())
        assertEquals(listOf("manual"), ManualReports.labels())
        val huge = report((1..20000).joinToString("\n") { "12-23 23:14:48.100  100  101 I MultiCloneLink: line $it" })
        assertTrue(ManualReports.body(device, "0.2.20", 23, "t", huge).length <= ManualReports.MAX_BODY_CHARS)
    }

    @Test fun rateLimitTable() {
        data class Row(val name: String, val queued: List<Long>, val may: Boolean, val left: Int)
        val t = listOf(
            Row("none", emptyList(), true, 3),
            Row("two today", listOf(now - 1000, now - 2000), true, 1),
            Row("three today", listOf(now - 1000, now - 2000, now - 3000), false, 0),
            Row("three, one older than a day", listOf(now - 1000, now - 2000, now - day - 1), true, 1),
            Row("clock moved back: future counts", listOf(now + 3600_000, now - 1, now - 2), false, 0),
            Row("far future ignored", listOf(now + 2 * day, now - 1, now - 2), true, 1),
        )
        for (r in t) {
            assertEquals(r.name, r.may, ManualReports.mayQueue(r.queued, now))
            assertEquals(r.name, r.left, ManualReports.left(r.queued, now))
        }
    }

    @Test fun buttonTable() {
        val full = listOf(now - 1, now - 2, now - 3)
        // token, queued now, queue times, expected
        val t = listOf(
            Triple(Pair(false, false), emptyList<Long>(), Button.OFF_IN_BUILD),
            Triple(Pair(false, true), full, Button.OFF_IN_BUILD),
            Triple(Pair(true, true), emptyList<Long>(), Button.QUEUED),
            Triple(Pair(true, true), full, Button.QUEUED),
            Triple(Pair(true, false), full, Button.DAILY_LIMIT),
            Triple(Pair(true, false), listOf(now - 1), Button.READY),
            Triple(Pair(true, false), emptyList<Long>(), Button.READY),
        )
        for ((flags, queued, want) in t) {
            assertEquals("$flags $queued", want, ManualReports.buttonState(flags.first, flags.second, queued, now))
        }
    }

    @Test fun timesCodec() {
        val t = listOf(
            null to emptyList<Long>(),
            "" to emptyList(),
            "1,2,x, 3 " to listOf(1L, 2L, 3L),
        )
        for ((s, want) in t) assertEquals("[$s]", want, ManualReports.decodeTimes(s))
        assertEquals("${now - 5}", ManualReports.encodeTimes(listOf(now - 5, now - day - 5), now))
    }
}
