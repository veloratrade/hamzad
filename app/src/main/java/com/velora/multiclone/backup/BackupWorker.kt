package com.velora.multiclone.backup

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.velora.multiclone.CrashLog
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.AutoSync
import com.velora.multiclone.core.backup.BackupSchedule
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * «پشتیبان‌گیری خودکار» (0.2.10, BackupSchedule): every 12 hours and once shortly after copies
 * are added, on any network (Wi-Fi or mobile data, owner 2026-12-22), to the signed-in account's Drive appDataFolder. Before 0.2.10
 * once a day while charging and idle. Copies are not closed (the user may be using one);
 * a phone with no copies makes no backup, so a fresh install never buries the real backup.
 * 0.2.21 (owner): the only way backups are made (no backup button): always on while signed in,
 * also a few minutes after copies are added, deleted or renamed (AutoSync.backupAfterChange), and
 * held while the sign-in restore (AutoRestore) is unfinished. WorkManager with a network
 * constraint only: runs with Samsung «بهینه», no «بدون محدودیت» needed.
 */
class BackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val c = applicationContext
        if (!BackupPrefs.googleConfigured || !BackupPrefs.autoEnabled(c)) return Result.success()
        val email = BackupPrefs.account(c) ?: return Result.success()
        // 0.2.21: never while the sign-in restore has not finished (a backup of a half-restored
        // phone would become "the newest backup of this install" and stop the restore resuming)
        if (BackupPrefs.autoRestorePending(c) != null) return Result.success()
        runCatching { BackupService.migrateFullRestoreDefault(c) }
        return try {
            val token = GoogleAuth.tokenBlocking(c, email)
            if (token == null) {
                // Permission was withdrawn: the screen shows this and asks to sign in again.
                BackupPrefs.recordError(c, NEEDS_SIGN_IN)
                return Result.success()
            }
            val drive = DriveClient(token) { old ->
                GoogleAuth.clearTokenBlocking(c, old); GoogleAuth.tokenBlocking(c, email)
            }
            // No passphrase prompt in the background: the cached key is used; if it is missing
            // and the key file needs the optional passphrase, the backup waits for the app.
            BackupService.backupToDrive(c, drive, email, BackupManifest.KIND_AUTO, stopClones = false, passphrase = null)
            Result.success()
        } catch (e: BackupService.UserMessage) {
            BackupPrefs.recordError(c, e.message)
            // 0.2.21: reported automatically (the user has no backup button to notice it)
            com.velora.multiclone.NonFatal.report(c, com.velora.multiclone.core.ProblemReports.Event.AUTO_BACKUP_FAILED,
                "auto backup stopped: ${e.message}")
            Result.success()
        } catch (e: IOException) {
            Log.w(TAG, "auto backup failed, will retry", e)
            BackupPrefs.recordError(c, e.message)
            if (runAttemptCount < 3) Result.retry() else {
                // the last retry: Drive refused (HTTP) or the network kept failing
                if (e is DriveClient.HttpError) com.velora.multiclone.NonFatal.report(c,
                    com.velora.multiclone.core.ProblemReports.Event.AUTO_BACKUP_FAILED, "auto backup: Drive HTTP ${e.code} after retries")
                Result.success()
            }
        } catch (t: Throwable) {
            CrashLog.record("auto backup", t)
            BackupPrefs.recordError(c, t.message ?: t.javaClass.simpleName)
            com.velora.multiclone.NonFatal.report(c, com.velora.multiclone.core.ProblemReports.Event.AUTO_BACKUP_FAILED,
                "auto backup threw ${t.javaClass.name}\n" + CrashLog.stack(t))
            Result.success()
        } finally {
            BackupService.cleanTemp(c)
        }
    }

    companion object {
        private const val TAG = "MultiCloneBackup"
        private const val NAME = "hamzad-auto-backup"
        const val NEEDS_SIGN_IN = "needs_sign_in"

        private const val AFTER_ADD = "hamzad-backup-after-add"

        private fun enabled(context: Context) =
            BackupPrefs.googleConfigured && BackupPrefs.account(context) != null && BackupPrefs.autoEnabled(context)

        private fun constraints(): Constraints {
            val c = BackupSchedule.constraints
            return Constraints.Builder()
                .setRequiredNetworkType(if (c.unmeteredNetwork) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(c.charging)
                .setRequiresDeviceIdle(c.deviceIdle)
                .setRequiresStorageNotLow(c.storageNotLow)
                .setRequiresBatteryNotLow(c.batteryNotLow)
                .build()
        }

        /**
         * Schedules (or cancels) the periodic backup to match the current settings. UPDATE: an
         * install that had the 0.2.9 daily/charging request gets the 12-hour one (KEEP kept it).
         */
        fun sync(context: Context) {
            SafeBackupWorker.sync(context) // 0.2.22 «پشتیبان رمزدار» (independent of the Google sign-in)
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled(context)) {
                wm.cancelUniqueWork(NAME)
                wm.cancelUniqueWork(AFTER_ADD)
                return
            }
            val req = PeriodicWorkRequestBuilder<BackupWorker>(BackupSchedule.PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** 0.2.10: one backup shortly after [created] copies were added (replaces a pending one). */
        fun afterAdd(context: Context, created: Int) = afterChange(context, AutoSync.Change.ADDED, created)

        /** 0.2.21: one backup a few minutes after [count] copies changed (replaces a pending one). */
        fun afterChange(context: Context, change: AutoSync.Change, count: Int) {
            SafeBackupWorker.afterChange(context, change, count) // 0.2.22 «پشتیبان رمزدار»
            runCatching {
                if (!AutoSync.backupAfterChange(change, count, enabled(context))) return
                once(context, BackupSchedule.AFTER_ADD_DELAY_MINUTES)
            }.onFailure { CrashLog.record("backup after change", it) }
        }

        /** 0.2.21: the first backup right after sign-in (no backup in Drive yet, copies here). */
        fun soon(context: Context) {
            runCatching { if (enabled(context)) once(context, 0) }.onFailure { CrashLog.record("first backup", it) }
        }

        private fun once(context: Context, delayMinutes: Long) {
            val req = OneTimeWorkRequestBuilder<BackupWorker>()
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(AFTER_ADD, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
