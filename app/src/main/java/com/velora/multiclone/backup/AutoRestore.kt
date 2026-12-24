package com.velora.multiclone.backup

import android.content.Context
import android.util.Log
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.CrashLog
import com.velora.multiclone.EventStore
import com.velora.multiclone.R
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.backup.AutoSync
import com.velora.multiclone.core.backup.BackupPlanner
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * 0.2.21 (owner): the first thing after a Google sign-in, with no tap: look in the account's
 * Drive appDataFolder for an earlier Hamzad backup and restore it ([AutoSync] decides; the guard:
 * an empty phone gets everything back, a phone with copies only gets the backup's copies whose
 * slot is free here: nothing on the phone is replaced or moved). No backup: nothing to restore;
 * with copies here the first backup is queued.
 *
 * Runs on its own thread in the app process (not bound to a screen, so leaving the sign-in
 * screen does not stop it). The account stays "pending" until the check finished: an app start
 * or the sign-in screen resumes it (no network, app closed, recovery code needed); copies an
 * interrupted restore had made are restored again, not skipped. Automatic backups wait for it.
 * The sign-in screen shows [status] as one short line (no buttons); the result is also put in
 * «اعلان‌ها».
 */
object AutoRestore {
    private const val TAG = "MultiCloneBackup"
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "hamzad-auto-restore") }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile var running = false
        private set
    @Volatile var status: AutoSync.Status = AutoSync.Status.NONE
        private set
    /** The progress / result detail under the status line ("۳ نسخه برگشت", download size). */
    @Volatile var detail: String? = null
        private set

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    private fun set(s: AutoSync.Status, d: String? = null) {
        status = s; detail = d
        for (l in listeners) runCatching { l() }
    }

    /** Right after a sign-in with a new account: the check becomes pending and starts. */
    fun startAfterSignIn(context: Context, email: String, ui: BackupService.RecoveryUi?, passphrase: BackupService.PassphraseProvider?) {
        val app = context.applicationContext
        BackupPrefs.setAutoRestorePending(app, email)
        launch(app, email, ui, passphrase)
    }

    /** App start / sign-in screen: resumes a check that did not finish. */
    fun resumeIfPending(context: Context, ui: BackupService.RecoveryUi? = null, passphrase: BackupService.PassphraseProvider? = null) {
        val app = context.applicationContext
        val pending = BackupPrefs.autoRestorePending(app)
        val account = BackupPrefs.account(app)
        if (pending != null && account == null) { BackupPrefs.setAutoRestorePending(app, null); return }
        if (!AutoSync.resumePending(pending, account, BackupPrefs.googleConfigured, running)) return
        launch(app, account!!, ui, passphrase)
    }

    @Synchronized
    private fun launch(app: Context, email: String, ui: BackupService.RecoveryUi?, passphrase: BackupService.PassphraseProvider?) {
        if (running) return
        running = true
        set(AutoSync.Status.CHECKING)
        exec.execute {
            var restored = 0
            var failure: Throwable? = null
            val attempts = BackupPrefs.countAutoRestoreAttempt(app)
            val outcome = try {
                val r = check(app, email, ui, passphrase)
                restored = r.second
                r.first
            } catch (e: BackupService.UserMessage) {
                Log.w(TAG, "auto restore: ${e.message}")
                failure = e
                if (e.message == Msg.NEEDS_CODE || e.message == Msg.CODE_WRONG) AutoSync.Outcome.NEEDS_CODE else AutoSync.Outcome.FAILED
            } catch (e: IOException) {
                Log.w(TAG, "auto restore: network", e)
                AutoSync.Outcome.NO_NETWORK
            } catch (t: Throwable) {
                failure = t
                CrashLog.record("auto restore", t)
                AutoSync.Outcome.FAILED
            } finally {
                BackupService.cleanTemp(app)
            }
            Log.i(TAG, "auto restore outcome=$outcome restored=$restored attempt=$attempts")
            // 0.2.21: reported automatically (not for lack of network or the recovery code)
            if (outcome == AutoSync.Outcome.FAILED) {
                com.velora.multiclone.NonFatal.report(app, com.velora.multiclone.core.ProblemReports.Event.AUTO_RESTORE_FAILED,
                    "auto restore after sign-in failed (attempt $attempts)\n" + (failure?.let { com.velora.multiclone.CrashLog.stack(it) } ?: "no detail"))
            }
            if (AutoSync.finished(outcome, attempts)) {
                BackupPrefs.setRestoreOfferDone(app, email)
                BackupPrefs.setAutoRestorePending(app, null)
                BackupPrefs.setAutoRestoreInflight(app, emptySet())
                runCatching { BackupWorker.sync(app) }
            }
            val st = AutoSync.statusFor(outcome, restored)
            if (st == AutoSync.Status.RESTORED) {
                runCatching {
                    EventStore.add(app, AppEvent.Kind.CREATED, app.getString(R.string.auto_restore_event, PersianDigits.toPersian(restored)))
                }
            }
            running = false
            set(st, if (st == AutoSync.Status.RESTORED) app.getString(R.string.auto_restore_count, PersianDigits.toPersian(restored)) else null)
        }
    }

    /** The check itself (job thread). Returns the outcome and how many copies came back. */
    private fun check(app: Context, email: String, ui: BackupService.RecoveryUi?, passphrase: BackupService.PassphraseProvider?): Pair<AutoSync.Outcome, Int> {
        val token = GoogleAuth.tokenBlocking(app, email) ?: run {
            BackupPrefs.recordError(app, BackupWorker.NEEDS_SIGN_IN)
            throw IllegalStateException("no Drive token for the signed-in account")
        }
        val drive = DriveClient(token) { old -> GoogleAuth.clearTokenBlocking(app, old); GoogleAuth.tokenBlocking(app, email) }
        // the account's backup key is made / escrowed now, so later backups need nothing from the user
        BackupService.ensureEscrow(app, drive, email)
        val latest = BackupPlanner.latestRestorable(BackupService.remoteBackups(drive))
        val inflight = BackupPrefs.autoRestoreInflight(app)
        val local = BackupService.listClones(app).count { AutoSync.key(it.packageName, it.slot) !in inflight }
        val decision = AutoSync.onSignIn(
            newAccount = true,
            handledBefore = BackupPrefs.restoreOfferDone(app, email),
            localCopies = local,
            remoteExists = latest != null,
            remoteFromThisInstall = latest != null && latest.summary.installId == BackupPrefs.installId(app),
        )
        Log.i(TAG, "auto restore: decision=$decision local=$local remote=${latest != null} inflight=${inflight.size}")
        when (decision) {
            AutoSync.OnSignIn.NOTHING -> return AutoSync.Outcome.NOTHING_TO_RESTORE to 0
            AutoSync.OnSignIn.BACKUP_NOW -> {
                // the restore check is over first, so the backup worker does not wait for it
                BackupPrefs.setAutoRestorePending(app, null)
                BackupWorker.soon(app)
                return AutoSync.Outcome.BACKUP_STARTED to 0
            }
            AutoSync.OnSignIn.RESTORE_ALL, AutoSync.OnSignIn.MERGE_NEW_ONLY -> Unit
        }
        val remote = latest!!
        set(AutoSync.Status.RESTORING)
        val progress = BackupService.ProgressListener { stage, done, _ ->
            val d = when (stage) {
                BackupService.Stage.DOWNLOADING -> app.getString(R.string.backup_stage_downloading, android.text.format.Formatter.formatShortFileSize(app, done))
                BackupService.Stage.RESTORING -> app.getString(R.string.backup_stage_restoring, android.text.format.Formatter.formatShortFileSize(app, done))
                else -> null
            }
            if (d != null && d != detail) set(AutoSync.Status.RESTORING, d)
        }
        val opened = BackupService.downloadFromDrive(app, drive, email, remote.id, 0, passphrase, progress, ui)
        try {
            val (plan, existingAll) = BackupService.plan(app, opened)
            val existing = AutoSync.withoutInflight(existingAll, inflight)
            // re-planned against the copies the user really has (an interrupted run's copies are ours)
            val replanned = AutoSync.replan(plan, existing)
            val steps = AutoSync.steps(decision, replanned, existing)
            val missing = replanned.filter { it.action == BackupPlanner.Action.MISSING_APP }.map { it.entry.appLabel }.distinct()
            if (steps.isEmpty()) return AutoSync.Outcome.RESTORED to 0
            BackupPrefs.setAutoRestoreInflight(app, inflight + steps.map { AutoSync.key(it.entry.packageName, it.targetSlot) })
            val res = BackupService.restore(app, opened, steps, missing, progress)
            if (res.failed.isNotEmpty()) Log.w(TAG, "auto restore: not restored ${res.failed.keys}")
            if (res.restored.isEmpty() && res.failed.isNotEmpty()) throw IllegalStateException("no copy restored: ${res.failed.values.firstOrNull()}")
            return AutoSync.Outcome.RESTORED to res.restored.size
        } finally {
            opened.discard()
        }
    }
}
