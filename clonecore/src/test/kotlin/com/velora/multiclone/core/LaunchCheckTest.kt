package com.velora.multiclone.core

import com.velora.multiclone.core.LaunchCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.21 «opens Hamzad instead of the copy» detection, table-driven. */
class LaunchCheckTest {
    @Test fun verdictTable() {
        data class R(val copyFg: Boolean, val hostAfter: Boolean, val hostNow: Boolean, val want: Verdict)
        val t = listOf(
            R(true, false, false, Verdict.OK),
            R(true, true, true, Verdict.OK), // copy shown, then the user came back
            R(false, true, true, Verdict.SHOWED_HOST),
            R(false, true, false, Verdict.UNKNOWN), // went on to the launcher
            R(false, false, true, Verdict.UNKNOWN),
            R(false, false, false, Verdict.UNKNOWN),
        )
        for (r in t) assertEquals("$r", r.want, LaunchCheck.verdict(r.copyFg, r.hostAfter, r.hostNow))
    }

    @Test fun copyProcessTable() {
        val map = listOf(
            CopyProcesses.encode(CopyProcesses.Entry(100, "p0", 0, "com.a", "com.a")),
            CopyProcesses.encode(CopyProcesses.Entry(200, "p1", 1, "com.a", "com.a")),
            CopyProcesses.encode(CopyProcesses.Entry(300, "p2", 0, "com.b", "com.b:remote")),
        )
        data class R(val pid: Int, val pkg: String, val user: Int, val want: Boolean)
        val t = listOf(R(100, "com.a", 0, true), R(200, "com.a", 0, false), R(200, "com.a", 1, true),
            R(300, "com.b", 0, true), R(400, "com.a", 0, false), R(300, "com.a", 0, false))
        for (r in t) assertEquals("$r", r.want, LaunchCheck.isCopyProcess(r.pid, r.pkg, r.user, map))
    }

    @Test fun detailFirstLineAndRedaction() {
        val d = LaunchCheck.detail("com.a", 2, "com.a/.Main", "true", 37, "card", emptyList(), "MainActivity",
            listOf("ProxyActivity\$P3 target=com.a/.Main"), 8000)
        assertTrue(d.lineSequence().first().startsWith("copy launch showed Hamzad"))
        val p = ProblemReports.nonFatalPending(ProblemReports.Event.LAUNCH_SHOWED_HOST, d + "\nuser me@example.com", ":main", 0L, "", "0.2.21", 24)
        assertTrue(!p.toString().contains("me@example.com"))
    }
}
