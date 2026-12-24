package com.velora.multiclone.core.backup

import com.velora.multiclone.core.backup.AutoSync.OnSignIn
import com.velora.multiclone.core.backup.AutoSync.Outcome as O
import com.velora.multiclone.core.backup.AutoSync.Status as S
import com.velora.multiclone.core.backup.AutoSync.Change as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.21 automatic restore / backup decisions, table-driven. */
class AutoSyncTest {
    @Test fun onSignInTable() {
        data class Row(val name: String, val newAcc: Boolean, val handled: Boolean, val local: Int, val remote: Boolean, val mine: Boolean, val want: OnSignIn)
        val t = listOf(
            Row("fresh install, backup in Drive", true, false, 0, true, false, OnSignIn.RESTORE_ALL),
            Row("copies here, backup from other phone", true, false, 3, true, false, OnSignIn.MERGE_NEW_ONLY),
            Row("copies here, newest backup is this install", true, false, 3, true, true, OnSignIn.BACKUP_NOW),
            Row("empty, newest backup is this install (user deleted)", true, false, 0, true, true, OnSignIn.NOTHING),
            Row("no backup, copies here", true, false, 2, false, false, OnSignIn.BACKUP_NOW),
            Row("no backup, empty", true, false, 0, false, false, OnSignIn.NOTHING),
            Row("same account again (re-auth)", false, false, 0, true, false, OnSignIn.NOTHING),
            Row("already handled", true, true, 0, true, false, OnSignIn.NOTHING),
            Row("already handled, copies", true, true, 4, false, false, OnSignIn.NOTHING),
        )
        for (r in t) assertEquals(r.name, r.want, AutoSync.onSignIn(r.newAcc, r.handled, r.local, r.remote, r.mine))
    }

    private fun entry(pkg: String, slot: Int) = BackupManifest.Entry(pkg, slot, pkg, null, null, null)

    @Test fun stepsNeverReplace() {
        // backup: a@0, a@1, b@0 (b not installed), c@0; phone has a@0
        val plan = BackupPlanner.plan(
            listOf(entry("a", 0), entry("a", 1), entry("b", 0), entry("c", 0)),
            mapOf("a" to setOf(0)), setOf("a", "c"),
        )
        val existing = mapOf("a" to setOf(0))
        data class Row(val d: OnSignIn, val want: List<Pair<String, Int>>)
        val t = listOf(
            Row(OnSignIn.MERGE_NEW_ONLY, listOf("a" to 1, "c" to 0)),
            Row(OnSignIn.RESTORE_ALL, listOf("a" to 1, "c" to 0)),
            Row(OnSignIn.BACKUP_NOW, emptyList()),
            Row(OnSignIn.NOTHING, emptyList()),
        )
        for (r in t) {
            val s = AutoSync.steps(r.d, plan, existing)
            assertEquals("${r.d}", r.want, s.map { it.entry.packageName to it.targetSlot })
            assertTrue("${r.d} no replace", s.none { it.replace })
        }
        // empty phone: everything installed comes back in its own slot
        val empty = BackupPlanner.plan(listOf(entry("a", 0), entry("a", 1)), emptyMap(), setOf("a"))
        assertEquals(listOf("a" to 0, "a" to 1), AutoSync.steps(OnSignIn.RESTORE_ALL, empty, emptyMap()).map { it.entry.packageName to it.targetSlot })
    }

    @Test fun outcomeTable() {
        data class Row(val o: AutoSync.Outcome, val n: Int, val finished: Boolean, val status: AutoSync.Status)
        val t = listOf(
            Row(O.RESTORED, 3, true, S.RESTORED),
            Row(O.RESTORED, 0, true, S.NOTHING_FOUND),
            Row(O.NOTHING_TO_RESTORE, 0, true, S.NOTHING_FOUND),
            Row(O.BACKUP_STARTED, 0, true, S.NOTHING_FOUND),
            Row(O.NEEDS_CODE, 0, false, S.NEEDS_CODE),
            Row(O.NO_NETWORK, 0, false, S.WAITING_NETWORK),
            Row(O.FAILED, 0, false, S.FAILED),
        )
        for (r in t) {
            assertEquals("${r.o} finished", r.finished, AutoSync.finished(r.o))
            assertEquals("${r.o} status", r.status, AutoSync.statusFor(r.o, r.n))
        }
        val busy = mapOf(S.NONE to false, S.CHECKING to true, S.RESTORING to true, S.RESTORED to false,
            S.NOTHING_FOUND to false, S.NEEDS_CODE to false, S.WAITING_NETWORK to false, S.FAILED to false)
        for ((s, want) in busy) assertEquals("busy $s", want, AutoSync.busy(s))
    }

    @Test fun resumeAndBackupTables() {
        data class R(val pending: String?, val signed: String?, val g: Boolean, val running: Boolean, val want: Boolean)
        val r = listOf(
            R("a@x.com", "A@x.com", true, false, true),
            R("a@x.com", "a@x.com", true, true, false),
            R("a@x.com", "b@x.com", true, false, false),
            R(null, "a@x.com", true, false, false),
            R("a@x.com", null, true, false, false),
            R("a@x.com", "a@x.com", false, false, false),
        )
        for (x in r) assertEquals("$x", x.want, AutoSync.resumePending(x.pending, x.signed, x.g, x.running))
        // configured, signed in, guest -> auto backup
        val on = listOf(
            listOf(true, true, false) to true, listOf(true, false, false) to false,
            listOf(false, true, false) to false, listOf(true, true, true) to false,
        )
        for ((a, want) in on) assertEquals("$a", want, AutoSync.autoBackupOn(a[0], a[1], a[2]))
        data class B(val c: AutoSync.Change, val n: Int, val on: Boolean, val want: Boolean)
        val b = listOf(
            B(C.ADDED, 1, true, true), B(C.DELETED, 1, true, true), B(C.RENAMED, 1, true, true),
            B(C.RESTORED, 2, true, false), B(C.ADDED, 0, true, false), B(C.ADDED, 2, false, false),
        )
        for (x in b) assertEquals("$x", x.want, AutoSync.backupAfterChange(x.c, x.n, x.on))
    }

    @Test fun attemptsAndInflightTables() {
        data class R(val o: AutoSync.Outcome, val attempts: Int, val want: Boolean)
        val r = listOf(
            R(O.FAILED, 1, false), R(O.FAILED, 2, false), R(O.FAILED, 3, true), R(O.FAILED, 7, true),
            R(O.NO_NETWORK, 9, false), R(O.NEEDS_CODE, 9, false), R(O.RESTORED, 1, true),
        )
        for (x in r) assertEquals("$x", x.want, AutoSync.finished(x.o, x.attempts))
        val existing = mapOf("a" to setOf(0, 1), "b" to setOf(0))
        data class I(val inflight: Set<String>, val want: Map<String, Set<Int>>)
        val t = listOf(
            I(emptySet(), existing),
            I(setOf("a@1"), mapOf("a" to setOf(0), "b" to setOf(0))),
            I(setOf("b@0"), mapOf("a" to setOf(0, 1))),
            I(setOf("a@0", "a@1", "b@0"), emptyMap()),
            I(setOf("c@0"), existing),
        )
        for (x in t) assertEquals("${x.inflight}", x.want, AutoSync.withoutInflight(existing, x.inflight))
        assertEquals("a@2", AutoSync.key("a", 2))
    }

    @Test fun replanTable() {
        // phone list (with an interrupted run's a@1): a@0, a@1; user's own: a@0
        val plan = BackupPlanner.plan(listOf(entry("a", 0), entry("a", 1), entry("a", 2)), mapOf("a" to setOf(0, 1)), setOf("a"))
        val user = AutoSync.withoutInflight(mapOf("a" to setOf(0, 1)), setOf("a@1"))
        val re = AutoSync.replan(plan, user)
        assertEquals(listOf(BackupPlanner.Action.CONFLICT, BackupPlanner.Action.RESTORE, BackupPlanner.Action.RESTORE), re.map { it.action })
        assertEquals(listOf("a" to 1, "a" to 2), AutoSync.steps(OnSignIn.MERGE_NEW_ONLY, re, user).map { it.entry.packageName to it.targetSlot })
    }
}
