package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.core.Clone

/**
 * Debug-only hook for CI: `am start -n com.velora.multiclone/.SmokeActivity --es pkg <pkg>`
 * adds one copy of <pkg> (if none) and launches it, logging each step under tag MCSMOKE.
 */
class SmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        Log.i(TAG, "HOST_STARTED target=${applicationInfo.targetSdkVersion} initError=${MultiCloneApp.initError}")
        Engine.run({
            var clones = Engine.listClones(applicationContext).filter { it.packageName == pkg }
            if (clones.isEmpty()) {
                val r = Engine.addClones(applicationContext, pkg, 1)
                Log.i(TAG, "ADD created=${r.created} failed=${r.failed}")
                clones = Engine.listClones(applicationContext).filter { it.packageName == pkg }
            }
            val c: Clone = clones.first()
            val gms = runCatching { top.niunaijun.blackbox.BlackBoxCore.get().isInstallGms(c.slot) }.getOrNull()
            Log.i(TAG, "SLOT ${c.slot} gmsInSlot=$gms")
            Engine.launch(applicationContext, c)
        }) { result ->
            Log.i(TAG, "LAUNCH result=${result.getOrNull()} error=${result.exceptionOrNull()?.let { CrashLog.stack(it) }}")
            finish()
        }
    }

    private companion object {
        const val TAG = "MCSMOKE"
    }
}
