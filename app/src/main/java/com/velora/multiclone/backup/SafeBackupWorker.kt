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
import com.velora.multiclone.core.backup.AutoSync
import com.velora.multiclone.core.backup.BackupManifest
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 0.2.22 automatic «پشتیبان رمزدار»: once a day while charging, and a few minutes after copies
 * are added or deleted. Runs only when a backup password is set on this phone (its derived key,
 * never the password) and a phone folder or Google Drive is set up. No screen, no prompt.
 */
class SafeBackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val c = applicationContext
        if (!ready(c)) return Result.success()
        return try {
            SafeBackupService.backupNow(c, BackupManifest.KIND_AUTO)
            Result.success()
        } catch (e: SafeBackupService.NotReady) {
            Result.success() // nothing to save yet / not set up
        } catch (e: SafeBackupService.NeedsConsent) {
            SafePrefs.recordError(c, NEEDS_CONSENT)
            Result.success()
        } catch (e: IOException) {
            Log.w(TAG, "safe auto backup failed", e)
            SafePrefs.recordError(c, e.javaClass.simpleName + ": " + (e.message ?: ""))
            if (runAttemptCount < 3) Result.retry() else Result.success()
        } catch (t: Throwable) {
            CrashLog.record("safe auto backup", t)
            SafePrefs.recordError(c, t.javaClass.simpleName)
            Result.success()
        } finally {
            SafeBackupService.cleanTemp(c)
        }
    }

    companion object {
        private const val TAG = "HamzadSafeBackup"
        private const val NAME = "hamzad-safe-backup-daily"
        private const val AFTER = "hamzad-safe-backup-after-change"
        const val NEEDS_CONSENT = "drive_needs_consent"
        const val AFTER_CHANGE_DELAY_MINUTES = 10L

        fun ready(c: Context) = SafePrefs.hasPassword(c) &&
            (SafePrefs.folder(c) != null || SafePrefs.testDir(c) != null || SafePrefs.driveAccount(c) != null)

        private fun constraints(c: Context, charging: Boolean) = Constraints.Builder()
            .setRequiredNetworkType(if (SafePrefs.driveAccount(c) != null) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
            .setRequiresCharging(charging)
            .setRequiresStorageNotLow(true)
            .setRequiresBatteryNotLow(!charging)
            .build()

        /** Schedules (or cancels) the daily backup to match the current setup. */
        fun sync(context: Context) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!ready(context)) {
                    wm.cancelUniqueWork(NAME); wm.cancelUniqueWork(AFTER); return
                }
                val req = PeriodicWorkRequestBuilder<SafeBackupWorker>(24, TimeUnit.HOURS)
                    .setConstraints(constraints(context, charging = true))
                    .build()
                wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
            }.onFailure { CrashLog.record("safe backup schedule", it) }
        }

        /** One backup a few minutes after copies were added / deleted / renamed (replaces a pending one). */
        fun afterChange(context: Context, change: AutoSync.Change, count: Int) {
            runCatching {
                if (count <= 0 || !ready(context)) return
                val req = OneTimeWorkRequestBuilder<SafeBackupWorker>()
                    .setInitialDelay(AFTER_CHANGE_DELAY_MINUTES, TimeUnit.MINUTES)
                    .setConstraints(constraints(context, charging = false))
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(AFTER, ExistingWorkPolicy.REPLACE, req)
                Log.i(TAG, "backup after $change ($count) in $AFTER_CHANGE_DELAY_MINUTES min")
            }.onFailure { CrashLog.record("safe backup after change", it) }
        }
    }
}
