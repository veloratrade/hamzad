package com.velora.multiclone.core.backup

/**
 * 0.2.21 (owner): backup and restore with no buttons. Pure decision logic; the app runs it
 * (AutoRestore / BackupWorker). Table tests in AutoSyncTest.
 *
 * Restore: right after a Google sign-in, the account's Drive appDataFolder is checked once for an
 * earlier Hamzad backup and it is restored with no tap. Safety guard (owner: never overwrite):
 *  - no copies on this phone (fresh install / empty): every copy in the newest backup comes back;
 *  - copies on this phone already: MERGE. Only the backup's copies whose app + slot is free here
 *    come back; a copy that is already here is left exactly as it is (never replaced, nothing is
 *    moved aside), so nothing on the phone is overwritten or lost;
 *  - the newest backup was made by this same install (sign out / sign in again): nothing, the
 *    phone already holds what it has (copies the user deleted are not brought back);
 *  - no backup in Drive: nothing to restore; when the phone has copies the first backup is made.
 * Each account is handled once per install ([handledBefore]); a run that did not finish (no
 * network, app closed, the key needs the recovery code) stays pending and is tried again.
 *
 * Backup: always on while signed in (the old «پشتیبان خودکار» switch is gone with the buttons):
 * every [BackupSchedule.PERIOD_HOURS] hours and a few minutes after copies change, on any network,
 * via WorkManager (no battery exemption: works with Samsung «بهینه»).
 */
object AutoSync {
    enum class OnSignIn {
        /** Phone empty: restore every copy of the newest backup. */
        RESTORE_ALL,
        /** Phone has copies: restore only the backup's copies whose slot is free here. */
        MERGE_NEW_ONLY,
        /** Nothing to restore, but copies here: make the first backup now. */
        BACKUP_NOW,
        NOTHING,
    }

    /**
     * What to do once the account is signed in. [newAccount]: not the account that was already
     * signed in on this install; [handledBefore]: this account's sign-in check already ran to the
     * end on this install; [localCopies]: copies on the phone (engine list + copies on disk);
     * [remoteExists]: Drive holds a restorable backup; [remoteFromThisInstall]: the newest one was
     * made by this same install.
     */
    fun onSignIn(
        newAccount: Boolean,
        handledBefore: Boolean,
        localCopies: Int,
        remoteExists: Boolean,
        remoteFromThisInstall: Boolean,
    ): OnSignIn {
        if (!newAccount || handledBefore) return OnSignIn.NOTHING
        if (!remoteExists || remoteFromThisInstall) return if (localCopies > 0) OnSignIn.BACKUP_NOW else OnSignIn.NOTHING
        return if (localCopies <= 0) OnSignIn.RESTORE_ALL else OnSignIn.MERGE_NEW_ONLY
    }

    /** Conflicts (a copy already here in that slot) are always skipped by an automatic restore. */
    val conflictChoice = BackupPlanner.ConflictChoice.SKIP

    /**
     * The steps an automatic restore may run: never a replace, whatever the plan says. Empty for
     * a decision that restores nothing.
     */
    fun steps(decision: OnSignIn, plan: List<BackupPlanner.Item>, existing: Map<String, Set<Int>>): List<BackupPlanner.Step> {
        if (decision != OnSignIn.RESTORE_ALL && decision != OnSignIn.MERGE_NEW_ONLY) return emptyList()
        return BackupPlanner.steps(plan, existing, conflictChoice).filter { !it.replace }
    }

    /** The sign-in check is finished (not retried) after these outcomes. */
    enum class Outcome { RESTORED, NOTHING_TO_RESTORE, BACKUP_STARTED, NEEDS_CODE, NO_NETWORK, FAILED }

    /**
     * Whether [o] ends the account's sign-in check for good ([handledBefore] becomes true).
     * [attempts] counts the runs including this one: a check that keeps failing (not for lack of
     * network or the recovery code) stops after [MAX_FAILED_ATTEMPTS] runs.
     */
    fun finished(o: Outcome, attempts: Int = 1): Boolean = when (o) {
        Outcome.RESTORED, Outcome.NOTHING_TO_RESTORE, Outcome.BACKUP_STARTED -> true
        Outcome.FAILED -> attempts >= MAX_FAILED_ATTEMPTS
        Outcome.NEEDS_CODE, Outcome.NO_NETWORK -> false
    }

    const val MAX_FAILED_ATTEMPTS = 3

    /**
     * An automatic restore that was cut off (app closed, phone off) left copies it had already
     * made ([inflight], "pkg@slot"). They are not the user's own copies: on the next run they do
     * not count as copies already on the phone, so they are restored again instead of skipped.
     */
    fun withoutInflight(existing: Map<String, Set<Int>>, inflight: Set<String>): Map<String, Set<Int>> {
        if (inflight.isEmpty()) return existing
        val out = LinkedHashMap<String, Set<Int>>()
        for ((pkg, slots) in existing) {
            val left = slots.filterTo(LinkedHashSet()) { "$pkg@$it" !in inflight }
            if (left.isNotEmpty()) out[pkg] = left
        }
        return out
    }

    fun key(pkg: String, slot: Int) = "$pkg@$slot"

    /**
     * The restore plan against the user's own copies: an item the plan marked CONFLICT only
     * because an interrupted automatic restore made that copy ([existing] already without them)
     * is restored again.
     */
    fun replan(plan: List<BackupPlanner.Item>, existing: Map<String, Set<Int>>): List<BackupPlanner.Item> =
        plan.map { i ->
            if (i.action == BackupPlanner.Action.CONFLICT && i.entry.slot !in (existing[i.entry.packageName] ?: emptySet()))
                BackupPlanner.Item(i.entry, BackupPlanner.Action.RESTORE, i.targetSlot) else i
        }

    /**
     * A pending sign-in check is resumed (app start / sign-in screen) only while that account is
     * still signed in, the build has the Google part, and no check is running.
     */
    fun resumePending(pendingFor: String?, signedInAs: String?, googleConfigured: Boolean, running: Boolean): Boolean =
        googleConfigured && !running && pendingFor != null && signedInAs != null && pendingFor.equals(signedInAs, ignoreCase = true)

    /** Automatic backup is on exactly while an account is signed in (no switch, no guest). */
    fun autoBackupOn(googleConfigured: Boolean, signedIn: Boolean, guest: Boolean): Boolean =
        googleConfigured && signedIn && !guest

    /** What changed about the copies (for the backup a few minutes later). */
    enum class Change { ADDED, DELETED, RENAMED, RESTORED }

    /**
     * A one-off backup a few minutes after [change] of [count] copies. A restore already brought
     * the data from Drive: no backup for it (the periodic one follows).
     */
    fun backupAfterChange(change: Change, count: Int, autoOn: Boolean): Boolean =
        autoOn && count > 0 && change != Change.RESTORED

    /** The short status line on the sign-in screen (no buttons). */
    enum class Status { NONE, CHECKING, RESTORING, RESTORED, NOTHING_FOUND, NEEDS_CODE, WAITING_NETWORK, FAILED }

    fun statusFor(o: Outcome, restoredCount: Int): Status = when (o) {
        Outcome.RESTORED -> if (restoredCount > 0) Status.RESTORED else Status.NOTHING_FOUND
        Outcome.NOTHING_TO_RESTORE, Outcome.BACKUP_STARTED -> Status.NOTHING_FOUND
        Outcome.NEEDS_CODE -> Status.NEEDS_CODE
        Outcome.NO_NETWORK -> Status.WAITING_NETWORK
        Outcome.FAILED -> Status.FAILED
    }

    /** The spinner shows only while something runs. */
    fun busy(s: Status): Boolean = s == Status.CHECKING || s == Status.RESTORING
}
