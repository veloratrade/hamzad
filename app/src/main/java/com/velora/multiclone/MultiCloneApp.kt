package com.velora.multiclone

import android.app.Application
import android.content.Context
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.ClientConfiguration

/**
 * Starts the virtualization engine. This class also runs inside the engine's own
 * processes (":black" server and ":pN" clone processes), so it does no UI work here.
 * Engine start-up failures are recorded, never thrown: the main screen then shows them
 * in Persian with «گزارش خطا».
 */
class MultiCloneApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        appContext = base
        CrashLog.init(base)
        // Before the engine: bind its server process (see EngineLink) while bindService is still
        // the platform's own (the engine hooks it in copy processes).
        step("engineLink") { EngineLink.attach(base) }
        // Lift hidden-API restrictions for this process before the engine touches framework
        // internals. Works at any targetSdk (Unsafe-based), which lets the app target 34+.
        step("hiddenApiExemptions") {
            if (android.os.Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("")
        }
        step("closeCodeInit") { BlackBoxCore.get().closeCodeInit() }
        step("onBeforeMainApplicationAttach") { BlackBoxCore.get().onBeforeMainApplicationAttach(this, base) }
        step("doAttachBaseContext", fatalForEngine = true) {
            BlackBoxCore.get().doAttachBaseContext(base, object : ClientConfiguration() {
                override fun getHostPackageName(): String = base.packageName
                // Same choices as the upstream fork's validated defaults.
                override fun isEnableDaemonService(): Boolean = false
                override fun isHideRoot(): Boolean = false
                override fun isUseVpnNetwork(): Boolean = false
                override fun isDisableFlagSecure(): Boolean = false
                // Never upload logs anywhere.
                override fun getLogSenderChatId(): String? = null
            })
        }
        step("onAfterMainApplicationAttach") { BlackBoxCore.get().onAfterMainApplicationAttach(this, base) }
    }

    override fun onCreate() {
        super.onCreate()
        step("doCreate", fatalForEngine = true) { BlackBoxCore.get().doCreate() }
        // 0.2.15: the engine server keeps the running-copies list and restores the copies after
        // it was restarted (EngineRestore).
        if (EngineLink.kind == EngineLink.Kind.SERVER && initError == null) {
            step("engineRestore") { EngineRestore.onServerCreate(this) }
        }
        // «قفل همزاد» (0.2.8): knows when Hamzad's own screens went to the background.
        // Main process only (copies run in other processes of this app).
        if (android.os.Build.VERSION.SDK_INT < 28 || getProcessName() == packageName) {
            registerActivityLifecycleCallbacks(AppLock.Tracker)
            // 0.2.21: which of Hamzad's screens is in front, for the copy launch watch
            registerActivityLifecycleCallbacks(LaunchWatch.Tracker)
            // 0.2.10: installs scheduled with the old daily request move to the 12-hour one.
            step("backup schedule") { com.velora.multiclone.backup.BackupWorker.sync(this) }
            // 0.2.18: automatic crash reports saved by any process are sent when there is a network.
            // 0.2.20: first Android's exit history (ANR, native crash, kills) is read, off the main thread.
            step("crash reports") {
                val app = this
                Thread({
                    runCatching { ExitReports.scan(app) }.onFailure { CrashLog.record("exit reports", it) }
                    runCatching { CrashReporter.schedule(app) }
                }, "multiclone-reports").start()
            }
        }
    }

    /** Runs one engine start-up step; Throwable (incl. Errors such as UnsatisfiedLinkError) is caught. */
    private inline fun step(name: String, fatalForEngine: Boolean = false, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "$name failed", t)
            CrashLog.record("engine $name", t)
            if (fatalForEngine && initError == null) {
                initError = t
                initErrorText = "$name: " + CrashLog.stack(t)
            }
        }
    }

    companion object {
        private const val TAG = "MultiCloneApp"
        lateinit var appContext: Context
            private set

        /** First fatal engine start-up error in this process, or null when the engine started. */
        @Volatile var initError: Throwable? = null
            private set
        @Volatile var initErrorText: String? = null
            private set
    }
}
