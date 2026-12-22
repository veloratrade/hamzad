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
import com.velora.multiclone.core.backup.BackupSchedule
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * «پشتیبان‌گیری خودکار» (0.2.10, BackupSchedule): every 12 hours and once shortly after copies
 * are added, on any network (Wi-Fi or mobile data, owner 2026-12-22), to the signed-in account's Drive appDataFolder. Before 0.2.10
 * once a day while charging and idle. Copies are not closed (the user may be using one);
 * a phone with no copies makes no backup, so a fresh install never buries the real backup.
 */
class BackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val c = applicationContext
        if (!BackupPrefs.googleConfigured || !BackupPrefs.autoEnabled(c)) return Result.success()
        val email = BackupPrefs.account(c) ?: return Result.success()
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
            Result.success()
        } catch (e: IOException) {
            Log.w(TAG, "auto backup failed, will retry", e)
            BackupPrefs.recordError(c, e.message)
            if (runAttemptCount < 3) Result.retry() else Result.success()
        } catch (t: Throwable) {
            CrashLog.record("auto backup", t)
            BackupPrefs.recordError(c, t.message ?: t.javaClass.simpleName)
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
        fun afterAdd(context: Context, created: Int) {
            if (!BackupSchedule.backupAfterAdd(created, BackupPrefs.autoEnabled(context), enabled(context))) return
            val req = OneTimeWorkRequestBuilder<BackupWorker>()
                .setInitialDelay(BackupSchedule.AFTER_ADD_DELAY_MINUTES, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(AFTER_ADD, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
