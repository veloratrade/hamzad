package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.backup.BackupService
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.backup.BackupCrypto
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.BackupPlanner
import java.io.File
import java.io.FileOutputStream
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.softks.FullRestore

/**
 * Debug-only hook for the full-restore smoke phase (0.2.9+ API; older hosts are built without
 * this file). Logs under MCSMOKE:
 *   --es step prepare            : adds a copy of <pkg>, turns «بازگردانی کامل حساب» on for it,
 *                                  marks it for the probe's extended keystore checks (files/ksx)
 *                                  and launches it -> "FRSMOKE PREPARED slot=N on=true"
 *   --es step launch --ei slot N : launches that copy -> "FRSMOKE LAUNCH slot=N ok=..."
 *   --es step restore --ei slot N: closes the copy, writes a backup of it (passphrase "smoke"),
 *                                  restores it as a NEW copy (empty data, empty keystore
 *                                  namespace = the reinstalled phone) and launches that one ->
 *                                  "FRSMOKE RESTORED from=N to=M softKeys=K on=..."
 * Nothing is deleted: the backup is a temporary file of ours in the cache.
 */
class FullRestoreSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        val step = intent.getStringExtra("step") ?: "prepare"
        val slot = intent.getIntExtra("slot", -1)
        if (step == "restore") {
            // BackupService blocks on the engine thread itself: run it from a plain thread.
            Thread({
                val r = runCatching { restoreAsNewCopy(pkg, slot) }
                r.exceptionOrNull()?.let { Log.i(TAG, "FRSMOKE DONE step=restore error=${CrashLog.stack(it)}") }
                val to = r.getOrNull()
                if (to == null) { runOnUiThread { finish() }; return@Thread }
                launch(pkg, to, "restore")
            }, "frsmoke").start()
            return
        }
        if (step == "prepare") {
            Engine.run({
                val r = Engine.addClones(applicationContext, pkg, 1)
                val s = r.created.firstOrNull() ?: error("no copy created: ${r.failed}")
                FullRestore.setOn(s, pkg, true)
                mark(pkg, s)
                Log.i(TAG, "FRSMOKE PREPARED slot=$s on=${FullRestore.isOn(s, pkg)}")
                Log.i(TAG, "SLOT $s")
                s
            }) { result ->
                val s = result.getOrNull()
                if (s == null) {
                    Log.i(TAG, "FRSMOKE DONE step=prepare error=${result.exceptionOrNull()?.let { CrashLog.stack(it) }}")
                    finish()
                } else {
                    launch(pkg, s, "prepare")
                }
            }
            return
        }
        launch(pkg, slot, step)
    }

    private fun launch(pkg: String, slot: Int, step: String) {
        Engine.run({ Engine.launch(applicationContext, Clone(pkg, slot, Engine.appLabel(applicationContext, pkg))) }) { result ->
            Log.i(TAG, "FRSMOKE LAUNCH step=$step slot=$slot ok=${result.getOrNull()} error=${result.exceptionOrNull()?.let { CrashLog.stack(it) }}")
            finish()
        }
    }

    /** Backup of the copy in [slot], restored as a new copy; returns the new slot. */
    private fun restoreAsNewCopy(pkg: String, slot: Int): Int {
        val clone = BackupService.listClones(applicationContext).first { it.packageName == pkg && it.slot == slot }
        val file = File(cacheDir, "frsmoke${BackupService.EXT}")
        val spec = BackupCrypto.KeySpec.Passphrase("smoke".toCharArray())
        val m = FileOutputStream(file).use {
            BackupService.writeBackup(applicationContext, it, spec, BackupManifest.KIND_MANUAL, listOf(clone), stopClones = true)
        }
        Log.i(TAG, "FRSMOKE BACKUP slot=$slot format=${m.formatVersion} softKeys=${m.clones[0].softKeys} fullRestore=${m.clones[0].fullRestore} accounts=${m.clones[0].accounts}")
        val opened = BackupService.open(file, temp = true) { BackupCrypto.KeySpec.Passphrase("smoke".toCharArray()) }
        val (plan, existing) = BackupService.plan(applicationContext, opened)
        val steps = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.AS_NEW_COPY)
        val res = BackupService.restore(applicationContext, opened, steps, emptyList())
        opened.discard()
        val to = steps.firstOrNull()?.targetSlot ?: error("nothing restored: ${res.failed}")
        Log.i(TAG, "FRSMOKE RESTORED from=$slot to=$to softKeys=${FullRestore.liveKeys(to, pkg)} on=${FullRestore.isOn(to, pkg)} failed=${res.failed}")
        Log.i(TAG, "SLOT $to")
        return to
    }

    /** The probe runs its extended keystore checks (HMAC, EC, RSA) in copies with this file. */
    private fun mark(pkg: String, slot: Int) {
        val dir = BEnvironment.getDataFilesDir(pkg, slot)
        dir.mkdirs()
        File(dir, "ksx").createNewFile()
        // 0.2.10: the probe adds its own AccountManager account on its first start (AccountProbe)
        File(dir, "acct-add").createNewFile()
    }

    private companion object {
        const val TAG = "MCSMOKE"
    }
}
