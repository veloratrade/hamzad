package com.velora.multiclone

import android.app.Application
import android.content.Context
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.ClientConfiguration

/**
 * Starts the virtualization engine. This class also runs inside the engine's own
 * processes (":black" server and ":pN" clone processes), so it does no UI work here.
 */
class MultiCloneApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        appContext = base
        runCatching { BlackBoxCore.get().closeCodeInit() }
            .onFailure { Log.w(TAG, "closeCodeInit: ${it.message}") }
        runCatching { BlackBoxCore.get().onBeforeMainApplicationAttach(this, base) }
            .onFailure { Log.w(TAG, "onBeforeMainApplicationAttach: ${it.message}") }
        runCatching {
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
        }.onFailure { Log.e(TAG, "doAttachBaseContext failed", it) }
        runCatching { BlackBoxCore.get().onAfterMainApplicationAttach(this, base) }
            .onFailure { Log.w(TAG, "onAfterMainApplicationAttach: ${it.message}") }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { BlackBoxCore.get().doCreate() }
            .onFailure { Log.e(TAG, "doCreate failed", it) }
    }

    companion object {
        private const val TAG = "MultiCloneApp"
        lateinit var appContext: Context
            private set
    }
}
