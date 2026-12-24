package com.velora.multiclone

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.velora.multiclone.core.EngineRecovery

/**
 * 0.2.15 «اجرای نسخه‌ها»: a foreground service in the main process while copies run.
 *
 * Phone reports 0.2.13/0.2.14 (Galaxy A26, Android 17): copies stopped silently in the
 * background. Nothing of Hamzad was more than a cached process then, so Android was free to end
 * the engine server (":black") and the copies. A foreground service keeps the main process
 * important; the main process binds ":black" (EngineLink, BIND_IMPORTANT), and ":black" holds a
 * provider connection on every running copy (EngineRestore), so the importance reaches all of
 * them. Started when the user runs a copy (0.2.21: at the «اجرا» tap, while Hamzad is in front,
 * and again after the launch); ends by itself after two checks (20 s apart) found no copy process
 * running, not within 90 s of a start. START_STICKY: Android starts it again if it was killed.
 */
class EngineKeepService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var emptyChecks = 0
    private var foreground = false
    private var startedAt = 0L

    private val check = object : Runnable {
        override fun run() {
            val n = runningCopyProcesses(this@EngineKeepService)
            emptyChecks = if (n == 0) emptyChecks + 1 else 0
            if (EngineRecovery.keepAliveShouldStop(emptyChecks, android.os.SystemClock.elapsedRealtime() - startedAt)) {
                Log.i(TAG, "no copy running for $emptyChecks checks, stopping")
                stopNow()
                return
            }
            handler.postDelayed(this, CHECK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (!foreground) {
            // e.g. Android restarted the service while the app may not start a foreground service.
            Log.w(TAG, "could not go foreground (restart=${intent == null}), stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        emptyChecks = 0
        startedAt = android.os.SystemClock.elapsedRealtime()
        handler.removeCallbacks(check)
        handler.postDelayed(check, CHECK_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        running = false
        super.onDestroy()
    }

    private fun stopNow() {
        handler.removeCallbacks(check)
        runCatching {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        }
        foreground = false
        stopSelf()
    }

    private fun goForeground() {
        if (foreground) return
        try {
            val n = notification(this)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            foreground = true
            running = true
            Log.i(TAG, "foreground: copies kept running")
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: $t")
            CrashLog.note("«اجرای نسخه‌ها» شروع نشد: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "MultiCloneKeep"
        const val CHANNEL_ID = "hamzad_running_copies"
        const val NOTIFICATION_ID = 4215
        private const val CHECK_MS = 20_000L
        @Volatile var running = false
            private set

        /** Main process, after the user ran a copy. Never throws. */
        fun start(context: Context) {
            runCatching {
                val i = Intent(context, EngineKeepService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            }.onFailure {
                Log.w(TAG, "start failed: $it")
                CrashLog.note("«اجرای نسخه‌ها» شروع نشد: ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        /** Processes of copies (":pN") of this app that are running now. */
        fun runningCopyProcesses(context: Context): Int = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val prefix = context.packageName + ":p"
            am.runningAppProcesses.orEmpty().count { it.processName.startsWith(prefix) }
        }.getOrDefault(1) // unknown: keep running rather than stop copies' protection

        private fun channel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, context.getString(R.string.keep_channel), NotificationManager.IMPORTANCE_LOW)
            ch.description = context.getString(R.string.keep_channel_desc)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }

        private fun notification(context: Context): Notification {
            channel(context)
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL_ID)
            else @Suppress("DEPRECATION") Notification.Builder(context)
            b.setSmallIcon(R.drawable.hz_ic_shield)
                .setContentTitle(context.getString(R.string.keep_title))
                .setContentText(context.getString(R.string.keep_text))
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
            if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            return b.build()
        }
    }
}
