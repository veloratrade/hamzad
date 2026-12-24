package com.velora.multiclone.core

import com.velora.multiclone.core.ProblemReports.Exit
import com.velora.multiclone.core.ProblemReports.Kind
import com.velora.multiclone.core.ProblemReports.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.20 automatic problem reports (exit history, non-fatal events) and the local issue map. */
class ProblemReportsTest {
    private val pkg = "com.velora.multiclone"
    private val now = 1_800_000_000_000L
    private val h = CrashReports.HOUR_MS
    private val day = CrashReports.DAY_MS

    private fun exit(process: String, reason: Int, importance: Int = 100, t: Long = now - h, desc: String? = null, pid: Int = 1234) =
        Exit(pid, process, reason, importance, t, desc)

    @Test fun roleTable() {
        val t = listOf(
            pkg to Role.MAIN,
            "$pkg:black" to Role.ENGINE,
            "$pkg:p0" to Role.COPY,
            "$pkg:p13" to Role.COPY,
            "$pkg:pX" to Role.OTHER,
            "$pkg:push" to Role.OTHER,
            "com.other" to Role.OTHER,
            "$pkg.extra" to Role.OTHER,
        )
        for ((p, want) in t) assertEquals(p, want, ProblemReports.role(p, pkg))
    }

    @Test fun classifyTable() {
        val P = ProblemReports
        data class Row(val name: String, val e: Exit, val want: Kind?)
        val t = listOf(
            Row("ANR main", exit(pkg, P.REASON_ANR), Kind.ANR),
            Row("ANR cached copy still reported", exit("$pkg:p3", P.REASON_ANR, importance = 400), Kind.ANR),
            Row("native crash in copy", exit("$pkg:p2", P.REASON_CRASH_NATIVE, 400), Kind.NATIVE),
            Row("java crash", exit(pkg, P.REASON_CRASH), Kind.CRASH),
            Row("init failure", exit("$pkg:p1", P.REASON_INITIALIZATION_FAILURE), Kind.CRASH),
            Row("excessive resources", exit("$pkg:p1", P.REASON_EXCESSIVE_RESOURCE_USAGE, 400), Kind.KILLED),
            Row("engine low memory", exit("$pkg:black", P.REASON_LOW_MEMORY, 400), Kind.KILLED),
            Row("engine other", exit("$pkg:black", P.REASON_OTHER, 125, desc = "freezer binder"), Kind.KILLED),
            Row("fg copy low memory", exit("$pkg:p4", P.REASON_LOW_MEMORY, 100), Kind.KILLED),
            Row("visible copy other", exit("$pkg:p4", P.REASON_OTHER, 200), Kind.KILLED),
            Row("cached copy low memory: no", exit("$pkg:p4", P.REASON_LOW_MEMORY, 400), null),
            Row("service copy other (0.2.21)", exit("$pkg:p4", P.REASON_OTHER, 300), Kind.KILLED),
            Row("cached copy other: no", exit("$pkg:p4", P.REASON_OTHER, 400), null),
            Row("main low memory in use (0.2.21)", exit(pkg, P.REASON_LOW_MEMORY, 100), Kind.KILLED),
            Row("main cached low memory: no", exit(pkg, P.REASON_LOW_MEMORY, 400), null),
            Row("package update: no", exit("$pkg:black", P.REASON_OTHER, 100, desc = "killDueToPackageUpdate"), null),
            Row("package update even as crash reason: no", exit(pkg, P.REASON_CRASH, desc = "KILLDUETOPACKAGEUPDATE"), null),
            Row("too many empty: no", exit("$pkg:black", P.REASON_OTHER, 400, desc = "empty #17"), null),
            Row("too many cached: no", exit("$pkg:p2", P.REASON_OTHER, 100, desc = "too many cached"), null),
            Row("user requested: no", exit(pkg, P.REASON_USER_REQUESTED), null),
            Row("user stopped: no", exit("$pkg:black", P.REASON_USER_STOPPED), null),
            Row("engine signaled in use (0.2.21)", exit("$pkg:black", P.REASON_SIGNALED), Kind.KILLED),
            Row("engine signaled cached: no", exit("$pkg:black", P.REASON_SIGNALED, 400), null),
            Row("main signaled in use (0.2.21)", exit(pkg, P.REASON_SIGNALED, 125), Kind.KILLED),
            Row("copy signaled (engine stops copies): no", exit("$pkg:p2", P.REASON_SIGNALED, 100), null),
            Row("exit self: no", exit(pkg, P.REASON_EXIT_SELF), null),
            Row("dependency died: no", exit("$pkg:p1", P.REASON_DEPENDENCY_DIED), null),
            Row("importance 0 copy: no", exit("$pkg:p1", P.REASON_LOW_MEMORY, 0), null),
        )
        for (r in t) assertEquals(r.name, r.want, ProblemReports.classify(r.e, pkg))
    }

    @Test fun newExitsTable() {
        val P = ProblemReports
        val anr = exit(pkg, P.REASON_ANR, t = now - 3 * h, pid = 1)
        val crash = exit(pkg, P.REASON_CRASH, t = now - 2 * h, pid = 2)
        val update = exit("$pkg:black", P.REASON_OTHER, t = now - 90 * 60_000, desc = "killDueToPackageUpdate", pid = 3)
        val native = exit("$pkg:p1", P.REASON_CRASH_NATIVE, t = now - h, pid = 4)
        val old = exit(pkg, P.REASON_ANR, t = now - 2 * day, pid = 5)
        val all = listOf(native, update, crash, anr, old)
        data class Row(val name: String, val last: Long?, val javaPids: Set<Int>, val want: List<Int>)
        val t = listOf(
            Row("first run: last day only, oldest first, update ignored", null, emptySet(), listOf(1, 2, 4)),
            Row("after the ANR", now - 3 * h, emptySet(), listOf(2, 4)),
            Row("java crash already saved by the handler", now - 3 * h, setOf(2), listOf(4)),
            Row("all seen", now - h, emptySet(), emptyList()),
            Row("seen long ago: old ANR too", now - 3 * day, emptySet(), listOf(5, 1, 2, 4)),
        )
        for (r in t) assertEquals(r.name, r.want, P.newExits(all, r.last, now, pkg, r.javaPids).map { it.first.pid })
        // a java pid does not hide an ANR of that pid
        assertEquals(listOf(1), P.newExits(listOf(anr), null, now, pkg, setOf(1)).map { it.first.pid })
        // last seen: newest exit, never back in time
        assertEquals(now - h, P.nextLastSeen(all, now - 3 * h))
        assertEquals(now, P.nextLastSeen(all, now))
        assertEquals(now - h, P.nextLastSeen(all, null))
        assertNull(P.nextLastSeen(emptyList(), null))
        assertEquals(5L, P.nextLastSeen(emptyList(), 5L))
    }

    private val ANR_TRACE = """
        ----- pid 4242 at 2026-12-23 23:14:48 -----
        Cmd line: com.velora.multiclone:black
        Subject: Input dispatching timed out

        "main" prio=5 tid=1 Blocked
          | group="main" sCount=1
          at top.niunaijun.blackbox.core.system.BProcessManagerService.startProcessLocked(BProcessManagerService.java:212)
          - waiting to lock <0x0a1b2c3d> (a java.lang.Object) held by thread 23
          at top.niunaijun.blackbox.core.system.am.ActivityStack.startActivityLocked(ActivityStack.java:88)
          at android.os.Binder.execTransact(Binder.java:1179)

        "Binder:4242_1" prio=5 tid=23 Native
          at java.lang.Thread.sleep(Native method)
    """.trimIndent()

    @Test fun anrTraceTable() {
        val frames = ProblemReports.anrMainFrames(ANR_TRACE)
        assertEquals(listOf(
            "top.niunaijun.blackbox.core.system.BProcessManagerService.startProcessLocked",
            "top.niunaijun.blackbox.core.system.am.ActivityStack.startActivityLocked",
            "android.os.Binder.execTransact",
        ), frames)
        assertEquals(emptyList<String>(), ProblemReports.anrMainFrames("no threads here"))
        val ex = ProblemReports.anrExcerpt(ANR_TRACE)
        for (s in listOf("Subject: Input dispatching timed out", "\"main\" prio=5", "startProcessLocked")) assertTrue(s, ex.contains(s))
        assertFalse("other threads left out when main is there", ex.contains("Binder:4242_1"))
        val big = ANR_TRACE + "\n" + "x".repeat(50_000)
        assertTrue(ProblemReports.anrExcerpt(big, 5_000).length <= 5_000)
    }

    @Test fun nativeFramesTable() {
        val t = listOf(
            listOf("#00 pc 000000000004f1a8  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164)",
                "#01 pc 00000000000a1b2c  /data/app/~~x/lib/arm64/libwebviewchromium.so (offset 0x1000)") to
                listOf("libc.so!abort", "libwebviewchromium.so!offset"),
            listOf("Abort message: 'bad'", "libfoo.so (Foo::bar()+12)", "libfoo.so (Foo::bar()+12)") to listOf("libfoo.so!Foo::bar()"),
            listOf("base.apk") to listOf("base.apk"),
            emptyList<String>() to emptyList(),
        )
        for ((digest, want) in t) assertEquals(digest.toString(), want, ProblemReports.nativeFrames(digest))
    }

    @Test fun signatureTable() {
        val P = ProblemReports
        val a = exit("$pkg:black", P.REASON_ANR, pid = 1, t = 1)
        val b = exit("$pkg:black", P.REASON_ANR, pid = 99, t = 2, importance = 400)
        // same ANR on another phone (pid, time, importance differ) -> same signature
        assertEquals(P.exitSignature(Kind.ANR, a, pkg, null, ANR_TRACE), P.exitSignature(Kind.ANR, b, pkg, null, ANR_TRACE.replace("4242", "777")))
        // other process role -> other signature
        assertNotEquals(P.exitSignature(Kind.ANR, a, pkg, null, ANR_TRACE), P.exitSignature(Kind.ANR, a.copy(processName = pkg), pkg, null, ANR_TRACE))
        // kills: description numbers ignored, copy app counts
        val k1 = exit("$pkg:p3", P.REASON_LOW_MEMORY, desc = "lmk adj 100 pid 123")
        val k2 = exit("$pkg:p9", P.REASON_LOW_MEMORY, desc = "lmk adj 250 pid 98765")
        assertEquals(P.exitSignature(Kind.KILLED, k1, pkg, "org.telegram.messenger"), P.exitSignature(Kind.KILLED, k2, pkg, "org.telegram.messenger"))
        assertNotEquals(P.exitSignature(Kind.KILLED, k1, pkg, "org.telegram.messenger"), P.exitSignature(Kind.KILLED, k1, pkg, "com.whatsapp"))
        assertTrue(Regex("[0-9a-f]{12}").matches(P.exitSignature(Kind.CRASH, k1, pkg, null)))
        // non-fatal: by event and first line without numbers
        assertEquals(P.nonFatalSignature("e", "restore failed for 2 of 3\nx"), P.nonFatalSignature("e", "restore failed for 5 of 7\ny"))
        assertNotEquals(P.nonFatalSignature("e", "a"), P.nonFatalSignature("f", "a"))
    }

    @Test fun normalizeTable() {
        val t = listOf(
            null to "",
            "empty #17" to "empty ##",
            "pid 4242 at 0x7fff1234 id deadbeefcafe" to "pid # at # id #",
            "  a \n b  " to "a b",
        )
        for ((input, want) in t) assertEquals("$input", want, ProblemReports.normalize(input))
    }

    @Test fun exitPendingTable() {
        val P = ProblemReports
        val e = exit("$pkg:p2", P.REASON_ANR, desc = "user ali@gmail.com input timeout", pid = 4242)
        val p = P.exitPending(Kind.ANR, e, pkg, "org.telegram.messenger", ANR_TRACE, emptyList(), "2026-12-23 19:44:48",
            "log with bob@x.com", "0.2.20", 23)
        assertEquals("anr", p.kind)
        assertEquals(4242, p.pid)
        assertEquals(e.timestamp, p.time)
        assertEquals(P.exitSignature(Kind.ANR, e, pkg, "org.telegram.messenger", ANR_TRACE), p.sig)
        assertTrue(p.subject, p.subject.startsWith("ANR in copy org.telegram.messenger at "))
        for (s in listOf("Exit reason: ANR (6)", "role=copy", "app=org.telegram.messenger", "Importance: 100", "startProcessLocked"))
            assertTrue(s, p.stack.contains(s))
        assertFalse(p.stack.contains("ali@gmail.com")); assertFalse(p.log.contains("bob@x.com"))
        assertTrue(CrashReports.title(p).startsWith("[anr] ANR in copy org.telegram.messenger"))
        assertTrue(CrashReports.title(p).endsWith("(sig ${p.sig})"))
        assertEquals(listOf("anr", "sig-${p.sig}"), CrashReports.labels(p.kind, p.sig))
        val body = CrashReports.issueBody(CrashReports.Device("samsung", "SM-A266B", "17", 37, "One UI 9.0"), p, "t")
        assertTrue(body.contains("Automatic anr report")); assertTrue(body.contains("### Details"))
        assertTrue(body.contains("Occurrences on this phone"))
        // killed engine: subject names it
        val k = P.exitPending(Kind.KILLED, exit("$pkg:black", P.REASON_LOW_MEMORY, desc = "low memory"), pkg, null, null, emptyList(), "t", "", "0.2.20", 23)
        assertEquals("killed", k.kind)
        assertTrue(k.subject, k.subject.startsWith("engine :black stopped (LOW_MEMORY)"))
        // native: digest frames in the subject
        val n = P.exitPending(Kind.NATIVE, exit("$pkg:p1", P.REASON_CRASH_NATIVE), pkg, "com.whatsapp", "libc.so (abort+1)",
            listOf("libc.so (abort+1)"), "t", "", "0.2.20", 23)
        assertEquals("native crash in copy com.whatsapp in libc.so!abort", n.subject)
        // round trip through the pending file
        assertEquals(p, CrashReports.decode(CrashReports.encode(p)))
    }

    @Test fun nonFatalPendingTable() {
        val P = ProblemReports
        data class Row(val event: String, val detail: String, val subject: String)
        val t = listOf(
            Row(ProblemReports.Event.LAUNCH_FAILED, "copy launch returned false\napp=com.whatsapp slot=0", "copy-launch-failed: copy launch returned false"),
            Row(ProblemReports.Event.RESTORE_GAVE_UP, "engine restore gave up after 4 engine stops in 10 min", "engine-restore-gave-up: engine restore gave up after 4 engine stops in 10 min"),
            Row(ProblemReports.Event.PICKER_EMPTY, "", "picker-empty"),
            Row(ProblemReports.Event.RESTORE_FAILED, "mail ali@x.com failed", "engine-restore-failed: mail [email] failed"),
        )
        for (r in t) {
            val p = P.nonFatalPending(r.event, r.detail, "com.velora.multiclone", 7L, "", "0.2.20", 23)
            assertEquals(r.event, "nonfatal", p.kind)
            assertEquals(r.event, r.subject, p.subject)
            assertTrue(p.stack.startsWith("Event: ${r.event}"))
            assertEquals(p, CrashReports.decode(CrashReports.encode(p)))
        }
    }

    @Test fun javaPidsTable() {
        val P = ProblemReports
        val t = listOf(
            Triple(null as String?, 5, listOf(5)),
            Triple("1\n2", 3, listOf(1, 2, 3)),
            Triple("1\n2\n3", 2, listOf(1, 3, 2)),        // moved to the end, once
            Triple("x\n-4\n7", 8, listOf(7, 8)),          // junk dropped
        )
        for ((saved, pid, want) in t) assertEquals("$saved+$pid", want, P.pidsOf(P.addPid(saved, pid)))
        val many = (1..60).joinToString("\n")
        assertEquals(50, P.pidsOf(P.addPid(many, 61)).size)
        assertEquals(61, P.pidsOf(P.addPid(many, 61)).last())
    }

    // ---------------------------------------------------------------- local issue map

    @Test fun issueMapTable() {
        val s1 = "0123456789ab"; val s2 = "ba9876543210"
        val map = mapOf(
            s1 to CrashReports.Known(7, now - h),
            s2 to CrashReports.Known(9, now - 31 * day),
        )
        data class Row(val name: String, val sig: String, val at: Long, val want: Int?)
        val t = listOf(
            Row("remembered", s1, now, 7),
            Row("expired after 30 days", s2, now, null),
            Row("unknown", "aaaaaaaaaaaa", now, null),
            Row("entry from the future (clock moved back)", s1, now - 2 * h, null),
        )
        for (r in t) assertEquals(r.name, r.want, CrashReports.knownIssue(map, r.sig, r.at))
        // remember: replaces, drops expired, newest first under the cap
        val m2 = CrashReports.remember(map, s1, 12, now)
        assertEquals(12, CrashReports.knownIssue(m2, s1, now))
        assertFalse("expired dropped", s2 in m2)
        val big = (0 until 250).associate { "%012x".format(it) to CrashReports.Known(it + 1, now - it * 1000L) }
        val capped = CrashReports.remember(big, s1, 1, now)
        assertEquals(CrashReports.MAX_ISSUE_MAP, capped.size)
        assertTrue(s1 in capped); assertTrue("%012x".format(0) in capped); assertFalse("%012x".format(249) in capped)
        // forget, codec
        assertNull(CrashReports.knownIssue(CrashReports.forget(m2, s1), s1, now))
        assertEquals(m2, CrashReports.decodeIssueMap(CrashReports.encodeIssueMap(m2)))
        val junk = "nothex\t1\t2\n$s1\t0\t5\n$s2\tx\t5\n$s1\t3\t4\n\n"
        assertEquals(mapOf(s1 to CrashReports.Known(3, 4)), CrashReports.decodeIssueMap(junk))
        assertEquals(emptyMap<String, CrashReports.Known>(), CrashReports.decodeIssueMap(null))
    }

    @Test fun routeTable() {
        val sig = "0123456789ab"
        val known = mapOf(sig to CrashReports.Known(7, now - 10 * 60_000))
        data class Row(val name: String, val map: Map<String, CrashReports.Known>, val last: Long?, val want: CrashReports.Route)
        val t = listOf(
            // right after creating: no list/search needed (GitHub lag), and within the hour: wait
            Row("posted 10 min ago", known, now - 10 * 60_000, CrashReports.Route.WAIT),
            Row("posted 2 h ago, issue remembered", known, now - 2 * h, CrashReports.Route.KNOWN_ISSUE),
            Row("remembered, never posted here (other state lost)", known, null, CrashReports.Route.KNOWN_ISSUE),
            Row("nothing known", emptyMap(), null, CrashReports.Route.LOOK_UP),
            Row("nothing known, posted 2 h ago", emptyMap(), now - 2 * h, CrashReports.Route.LOOK_UP),
            Row("future last post (clock back) does not block", emptyMap(), now + h, CrashReports.Route.LOOK_UP),
        )
        for (r in t) assertEquals(r.name, r.want, CrashReports.route(r.map, sig, r.last, now))
        val w = listOf(null to false, now - 1 to true, now - h + 1 to true, now - h to false, now + 5 to false)
        for ((last, want) in w) assertEquals("$last", want, CrashReports.waitLocally(last, now))
    }
}
