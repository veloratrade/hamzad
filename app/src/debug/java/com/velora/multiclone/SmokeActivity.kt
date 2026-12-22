package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.core.Clone

/**
 * Debug-only hook for CI: `am start -n com.velora.multiclone/.SmokeActivity --es pkg <pkg>`
 * logs the copies the engine lists (LIST), adds one copy of <pkg> if there is none (or when
 * `--ez add true`), then launches a copy (the new one after an add, else the first), logging
 * each step under tag MCSMOKE. Also used by the upgrade test with an older host build.
 * `--ez listonly true` only lists: "LIST n=..." on success, "LIST_ERROR ..." when the engine
 * could not be asked (used after killing / freezing the engine server). Only uses Engine API
 * that every tested host version has (0.1.1+), because older hosts are built with this file.
 */
class SmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        run(intent)
    }

    // After a host upgrade Android can restore the old task with this activity on top; `am start`
    // then only delivers the intent here (no onCreate), so run the request again.
    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        run(newIntent)
    }

    private fun run(intent: Intent) {
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        val forceAdd = intent.getBooleanExtra("add", false)
        Log.i(TAG, "HOST_STARTED target=${applicationInfo.targetSdkVersion} initError=${MultiCloneApp.initError}")
        if (intent.getBooleanExtra("listonly", false)) {
            val t0 = android.os.SystemClock.elapsedRealtime()
            Engine.run({ Engine.listClones(applicationContext) }) { result ->
                val ms = android.os.SystemClock.elapsedRealtime() - t0
                result.onSuccess { l ->
                    Log.i(TAG, "LIST n=${l.size} " + l.joinToString(",") { "${it.packageName}@${it.slot}" } + " ms=$ms")
                }.onFailure { e ->
                    Log.i(TAG, "LIST_ERROR ms=$ms ${e.javaClass.simpleName}: ${e.message}")
                }
                finish()
            }
            return
        }
        Engine.run({
            val before = Engine.listClones(applicationContext)
            Log.i(TAG, "LIST n=${before.size} " + before.joinToString(",") { "${it.packageName}@${it.slot}" })
            var clones = before.filter { it.packageName == pkg }
            var target: Clone? = clones.firstOrNull()
            if (clones.isEmpty() || forceAdd) {
                val r = Engine.addClones(applicationContext, pkg, 1)
                Log.i(TAG, "ADD created=${r.created} failed=${r.failed}")
                clones = Engine.listClones(applicationContext).filter { it.packageName == pkg }
                target = clones.firstOrNull { it.slot in r.created } ?: target
            }
            val c: Clone = target ?: error("no copy of $pkg after add")
            val gms = runCatching { top.niunaijun.blackbox.BlackBoxCore.get().isInstallGms(c.slot) }.getOrNull()
            Log.i(TAG, "SLOT ${c.slot} gmsInSlot=$gms")
            // 0.2.5 io smoke: marker in the copy's own files dir -> the probe runs IoProbe once.
            // 0.2.10: `--es iourl <url>` is written into the marker: the URL the probe downloads
            // (emulator smoke: a local file server reached through `adb reverse`).
            if (intent.getBooleanExtra("io", false)) {
                val dir = top.niunaijun.blackbox.core.env.BEnvironment.getDataFilesDir(c.packageName, c.slot)
                dir.mkdirs()
                val mark = java.io.File(dir, "io-once")
                val created = mark.createNewFile()
                val url = intent.getStringExtra("iourl")
                if (!url.isNullOrBlank()) mark.writeText(url)
                Log.i(TAG, "IO_MARK $created url=${url ?: "default"}")
            }
            val launched = Engine.launch(applicationContext, c)
            // Google packages in the copy's slot after the launch-time sync (gms smoke).
            val after = listOf("com.google.android.gsf", "com.google.android.gms", "com.android.vending")
                .filter { runCatching { top.niunaijun.blackbox.BlackBoxCore.get().isInstalled(it, c.slot) }.getOrDefault(false) }
            Log.i(TAG, "GMSAFTER slot=${c.slot} inSlot=${after.joinToString(",")}")
            launched
        }) { result ->
            Log.i(TAG, "LAUNCH result=${result.getOrNull()} error=${result.exceptionOrNull()?.let { CrashLog.stack(it) }}")
            finish()
        }
    }

    private companion object {
        const val TAG = "MCSMOKE"
    }
}
