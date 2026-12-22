package com.velora.multiclone.backup

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.velora.multiclone.CrashLog
import com.velora.multiclone.core.backup.BackupManifest
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * «پشتیبان‌گیری خودکار»: once a day, only on Wi-Fi (unmetered) while charging and idle, to the
 * signed-in account's Drive appDataFolder. Copies are not closed (the user may be using one);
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

        /** Schedules (or cancels) the daily backup to match the current settings. */
        fun sync(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!BackupPrefs.googleConfigured || BackupPrefs.account(context) == null || !BackupPrefs.autoEnabled(context)) {
                wm.cancelUniqueWork(NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresStorageNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
