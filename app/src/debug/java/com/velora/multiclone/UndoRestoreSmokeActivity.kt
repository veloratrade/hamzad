package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.backup.BackupService
import com.velora.multiclone.core.backup.BackupCrypto
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.BackupPlanner
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.softks.FullRestore

/**
 * Debug-only hook for the undo-restore smoke phase («برگرداندن»; older hosts are built without
 * this file). One run, logged under MCSMOKE:
 *   adds a copy of <pkg>, writes the marker "BACKUP" in its data, device-encrypted data,
 *   Android/data and software-keys folders, backs it up (passphrase "smoke"), writes "ORIGINAL"
 *   over the markers (the user's real data), restores the backup with REPLACE (markers "BACKUP"
 *   again, ORIGINAL moved to restore-safety), lists restore-safety, puts the entry back
 *   (BackupService.undoRestore, the same call as the button) and checks that every marker reads
 *   ORIGINAL again and that the backup's data was moved aside, not lost:
 *   "URSMOKE RESULT slot=N data=.. de=.. ext=.. keys=.. listed=.. aside=.. verdict=PASS|FAIL"
 * Nothing is deleted: the backup is a temporary file of ours in the cache.
 */
class UndoRestoreSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        Thread({
            val r = runCatching { go(pkg) }
            Log.i(TAG, "URSMOKE DONE ok=${r.isSuccess} error=${r.exceptionOrNull()?.let { CrashLog.stack(it) }}")
            runOnUiThread { finish() }
        }, "ursmoke").start()
    }

    private fun <T> engine(task: () -> T): T {
        val latch = CountDownLatch(1)
        var out: Result<T>? = null
        Engine.run(task) { out = it; latch.countDown() }
        check(latch.await(3, TimeUnit.MINUTES)) { "engine did not answer" }
        return out!!.getOrThrow()
    }

    private fun markers(pkg: String, slot: Int): Map<String, File> {
        val m = LinkedHashMap<String, File>()
        m["data"] = File(BEnvironment.getDataFilesDir(pkg, slot), "undo-marker.txt")
        m["de"] = File(BEnvironment.getDeDataDir(pkg, slot), "files/undo-marker.txt")
        if (BEnvironment.getExternalVirtualRoot() != null) m["ext"] = File(BEnvironment.getExternalDataDir(pkg, slot), "files/undo-marker.txt")
        m["keys"] = File(FullRestore.dir(slot, pkg), "undo-marker.txt")
        return m
    }

    private fun writeAll(pkg: String, slot: Int, text: String) {
        for (f in markers(pkg, slot).values) {
            f.parentFile?.mkdirs()
            f.writeText(text)
        }
    }

    private fun readAll(pkg: String, slot: Int): Map<String, String> =
        markers(pkg, slot).mapValues { (_, f) -> if (f.isFile) f.readText() else "missing" }

    private fun go(pkg: String) {
        val slot = engine {
            val r = Engine.addClones(applicationContext, pkg, 1)
            r.created.firstOrNull() ?: error("no copy created: ${r.failed}")
        }
        Log.i(TAG, "URSMOKE PREPARED slot=$slot ext=${BEnvironment.getExternalVirtualRoot() != null} fullRestoreDefaultOn=${FullRestore.isOn(slot, pkg)}")
        writeAll(pkg, slot, "BACKUP")
        val clone = BackupService.listClones(applicationContext).first { it.packageName == pkg && it.slot == slot }
        val file = File(cacheDir, "ursmoke${BackupService.EXT}")
        // 0.2.9 final: a local file with its own recovery code (Argon2id, 64 MiB) on the device
        val code = com.velora.multiclone.core.backup.RecoveryCode.generate()
        val t0 = System.currentTimeMillis()
        val spec = BackupCrypto.KeySpec.Recovery(code.toCharArray())
        FileOutputStream(file).use {
            BackupService.writeBackup(applicationContext, it, spec, BackupManifest.KIND_MANUAL, listOf(clone), stopClones = true)
        }
        writeAll(pkg, slot, "ORIGINAL")

        Log.i(TAG, "URSMOKE ARGON2 backup with recovery code ok ms=${System.currentTimeMillis() - t0}")
        val opened = BackupService.open(file, temp = true) { BackupCrypto.KeySpec.Recovery(code.lowercase().toCharArray()) }
        val (plan, existing) = BackupService.plan(applicationContext, opened)
        val steps = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.REPLACE)
        val res = try { BackupService.restore(applicationContext, opened, steps, emptyList()) } finally { opened.discard() }
        val afterRestore = readAll(pkg, slot)
        Log.i(TAG, "URSMOKE RESTORED replace=${steps.map { "${it.targetSlot}:${it.replace}" }} failed=${res.failed} markers=$afterRestore")

        val stamps = BackupService.listSafety()
        val entry = stamps.flatMap { it.entries }.firstOrNull { it.packageName == pkg && it.slot == slot && it.undoOf == null }
        Log.i(TAG, "URSMOKE LISTED stamps=${stamps.size} entry=${entry?.stamp} parts=${entry?.parts?.map { it.name }} keys=${entry?.keysDir != null} bytes=${entry?.bytes}")
        requireNotNull(entry) { "restore-safety has no entry for $pkg@$slot" }

        val out = BackupService.undoRestore(applicationContext, entry)
        val back = readAll(pkg, slot)
        val aside = BackupService.listSafety().flatMap { it.entries }.firstOrNull { it.packageName == pkg && it.slot == slot && it.undoOf == entry.stamp }
        val asideData = aside?.parts?.firstOrNull { it.name == "data" }?.let { File(it.dir, "files/undo-marker.txt") }
        val asideOk = asideData != null && asideData.isFile && asideData.readText() == "BACKUP"
        fun ok(k: String) = if (!markers(pkg, slot).containsKey(k)) "none" else if (back[k] == "ORIGINAL") "ok" else "bad(${back[k]})"
        val restoredOk = afterRestore["data"] == "BACKUP"
        val pass = restoredOk && listOf("data", "de", "ext", "keys").all { ok(it) == "ok" || ok(it) == "none" } && asideOk
        Log.i(TAG, "URSMOKE RESULT slot=$slot restoredFirst=$restoredOk data=${ok("data")} de=${ok("de")} ext=${ok("ext")} keys=${ok("keys")} " +
            "listed=${entry.stamp} aside=${out.result.newStamp}:${if (asideOk) "ok" else "bad"} verdict=${if (pass) "PASS" else "FAIL"}")
    }

    private companion object {
        const val TAG = "MCSMOKE"
    }
}
