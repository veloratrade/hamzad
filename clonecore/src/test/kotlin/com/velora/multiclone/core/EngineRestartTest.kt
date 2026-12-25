package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.2.22: finding and restarting a hung ":black" (EngineLink.ensureServer). */
class EngineRestartTest {
    private val pkg = "com.velora.multiclone"

    @Test fun serverPidsTable() {
        data class Row(val procs: List<Pair<Int, String>>, val me: Int, val want: List<Int>)
        val rows = listOf(
            Row(emptyList(), 100, emptyList()),
            // report #14: main 24886, :black 24909 alive (AM sees it even when /proc does not)
            Row(listOf(24886 to pkg, 24909 to "$pkg:black", 30286 to "$pkg:p4"), 24886, listOf(24909)),
            // same pid from AM and /proc counted once
            Row(listOf(24909 to "$pkg:black", 24909 to "$pkg:black"), 24886, listOf(24909)),
            // never ourselves, never another app's :black, never pid 0/-1
            Row(listOf(24886 to "$pkg:black", 5 to "other.app:black", 0 to "$pkg:black", -1 to "$pkg:black"), 24886, emptyList()),
            Row(listOf(9 to "$pkg:blackbox", 8 to "$pkg:black2"), 1, emptyList()),
            Row(listOf(30 to "$pkg:black", 20 to "$pkg:black"), 1, listOf(20, 30)),
        )
        for (r in rows) assertEquals(r.toString(), r.want, EngineRecovery.serverPids(r.procs, pkg, r.me))
    }

    @Test fun keepWaitingAfterRestartTable() {
        data class Row(val killed: List<Int>, val now: List<Int>, val waited: Long, val want: Boolean)
        val rows = listOf(
            Row(listOf(1), emptyList(), -5, true),
            // nothing running: keep starting it for START_WAIT_MS
            Row(emptyList(), emptyList(), 0, true),
            Row(emptyList(), emptyList(), 14_999, true),
            Row(emptyList(), emptyList(), 15_000, false),
            // the killed one still exits
            Row(listOf(7), listOf(7), 4_000, true),
            Row(listOf(7), listOf(7), 19_999, true),
            Row(listOf(7), listOf(7), 20_000, false),
            // a new server is loading
            Row(listOf(7), listOf(8), 19_999, true),
            Row(listOf(7), listOf(8), 20_000, false),
            Row(listOf(7), listOf(7, 8), 10_000, true),
            Row(emptyList(), listOf(8), 25_000, false),
        )
        for (r in rows) assertEquals(r.toString(), r.want, EngineRecovery.keepWaitingAfterRestart(r.killed, r.now, r.waited))
    }

    @Test fun recoveryReportGate() {
        val gap = EngineRecovery.RECOVERY_REPORT_GAP_MS
        val rows = listOf(
            Triple(null, 0L, true),
            Triple(1_000L, 1_000L + gap - 1, false),
            Triple(1_000L, 1_000L + gap, true),
            Triple(5_000L, 1_000L, true), // clock went back
        )
        for ((last, now, want) in rows) assertEquals("$last $now", want, EngineRecovery.recoveryReportDue(last, now))
    }

    @Test fun restartRoundsBounded() {
        assertEquals(2, EngineRecovery.RESTART_BACKOFF_MS.size)
        assertEquals(0L, EngineRecovery.RESTART_BACKOFF_MS.first())
    }
}
