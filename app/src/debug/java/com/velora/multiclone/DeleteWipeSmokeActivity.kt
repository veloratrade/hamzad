package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneList
import java.io.File
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.system.pm.PersistedClones

/**
 * Debug builds only (0.2.22 delete-data-wipe smoke, .github/deletewipe.sh). Is a deleted copy's
 * private data really gone, and does the deleted copy stay gone? Tag MCSMOKE, one line per step,
 * always "DWSMOKE step=<step> ..." (the shell waits for it):
 *   --es step prepare            : adds copies until <pkg> has slots 0 and 1, writes the probe's
 *                                  markers (login-add, acct-add) into each, launches slot 0
 *   --es step launch --ei slot N : launches that copy (the probe logs TARGET_STARTED ... login= acct=)
 *   --es step state  --ei slot N : on-disk + engine state of <pkg>@N (see [state])
 *   --es step delete --ei slot N : Engine.delete (the same call as «حذف» in the copy sheet), then state
 *   --es step reclone            : Engine.addClones(pkg, 1) (the same call as «افزودن»)
 *   --es step bloat --ei slot N --ei files K : K small files in the copy's files dir (slow cleanup)
 *   --es step mark --ei slot N   : writes the probe markers (login-add, acct-add) into that copy
 * «کلون‌های حذف‌شده» (0.2.22 fix/delete-restore):
 *   --es killAt <step>           : with delete/restore/purge: Hamzad kills itself right after that
 *                                  CloneTrash step (delete:entry, delete:moved, restore:moved ...)
 *   --es step trash              : trash entries of <pkg> (id:slot:state:accounts)
 *   --es step restore --ei slot N: «بازیابی» of the newest trash entry of <pkg> deleted from slot N
 *   --es step purge --ei slot N  : «حذف دائمی» of the newest trash entry of <pkg> from slot N
 *   --es step purgeall           : «حذف دائمی» of every trash entry of <pkg>
 */
class DeleteWipeSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        val step = intent.getStringExtra("step") ?: "state"
        val slot = intent.getIntExtra("slot", 0)
        val app = applicationContext
        // After a debug kill Android may start the process again for this activity (still on top)
        // with the SAME intent: run 51847562066 API 35 re-ran «delete slot 2» on the empty slot after
        // recovery had finished the real delete. A --es run <id> is handled once only.
        intent.getStringExtra("run")?.let { run ->
            val done = getSharedPreferences("dwsmoke_runs", MODE_PRIVATE)
            if (done.getBoolean(run, false)) {
                Log.i(TAG, "DWSMOKE relaunch of run $run ignored (step=$step)")
                finish(); return
            }
            done.edit().putBoolean(run, true).commit()
        }
        TrashService.killAt = intent.getStringExtra("killAt")
        Engine.run({
            when (step) {
                "prepare" -> {
                    var have = Engine.listClones(app).filter { it.packageName == pkg }.map { it.slot }
                    var guard = 0
                    while ((0 !in have || 1 !in have) && guard++ < 4) {
                        Engine.addClones(app, pkg, 1)
                        have = Engine.listClones(app).filter { it.packageName == pkg }.map { it.slot }
                    }
                    for (s in listOf(0, 1)) mark(pkg, s)
                    val ok = Engine.launch(app, Clone(pkg, 0, Engine.appLabel(app, pkg)))
                    "slots=${have.sorted()} launched0=$ok"
                }
                "mark" -> { mark(pkg, slot); "slot=$slot marked" }
                "launch" -> "slot=$slot ok=${Engine.launch(app, Clone(pkg, slot, Engine.appLabel(app, pkg)))}"
                "bloat" -> {
                    val n = intent.getIntExtra("files", 3000)
                    val dir = File(BEnvironment.getDataFilesDir(pkg, slot), "bloat").apply { mkdirs() }
                    val buf = ByteArray(512)
                    for (i in 0 until n) File(dir, "f$i.bin").writeBytes(buf)
                    "slot=$slot files=${dir.list()?.size}"
                }
                "delete" -> {
                    val r = runCatching { Engine.delete(app, Clone(pkg, slot, Engine.appLabel(app, pkg))) }
                    "slot=$slot deleted=${r.isSuccess} error=${r.exceptionOrNull()?.let { "${it.javaClass.simpleName}:${it.message}".replace(' ', '_').take(300) }} " + state(pkg, slot)
                }
                "trash" -> "entries=" + trashOf(pkg).joinToString(",", "[", "]") { "${it.id}:${it.slot}:${it.state}:${it.accounts}" }
                "restore" -> {
                    val e = trashOf(pkg).firstOrNull { it.slot == slot } ?: error("no trash entry of $pkg@$slot")
                    val r = runCatching { TrashService.restore(app, e.id) }
                    "from=$slot restored=${r.getOrNull()} error=${r.exceptionOrNull()?.let { "${it.javaClass.simpleName}:${it.message}".replace(' ', '_').take(300) }} " +
                        (r.getOrNull()?.let { state(pkg, it) } ?: state(pkg, slot))
                }
                "purge" -> {
                    val e = trashOf(pkg).firstOrNull { it.slot == slot } ?: error("no trash entry of $pkg@$slot")
                    TrashService.purge(app, e.id)
                    "purged=${e.id} " + state(pkg, slot)
                }
                "purgeall" -> {
                    val all = trashOf(pkg)
                    for (e in all) TrashService.purge(app, e.id)
                    "purged=${all.size} " + state(pkg, slot)
                }
                "reclone" -> {
                    val r = Engine.addClones(app, pkg, 1)
                    "created=${r.created} failed=${r.failed}"
                }
                else -> state(pkg, slot)
            }
        }) { result ->
            val line = result.getOrElse { e -> "error=${e.javaClass.simpleName}:${e.message?.replace(' ', '_')?.take(300)}" }
            Log.i(TAG, "DWSMOKE step=$step $line")
            finish()
        }
    }

    private fun trashOf(pkg: String) = TrashService.list().filter { it.packageName == pkg }

    /** Trash folders of <pkg> on disk (internal + external, finished ".done-" ones included). */
    private fun trashDirs(pkg: String): Int = listOfNotNull(BEnvironment.getVirtualRoot(), BEnvironment.getExternalVirtualRoot())
        .sumOf { r -> java.io.File(r, "trash").listFiles()?.count { it.name.endsWith("-$pkg") } ?: 0 }

    private fun mark(pkg: String, slot: Int) {
        val dir = BEnvironment.getDataFilesDir(pkg, slot)
        dir.mkdirs()
        File(dir, "login-add").createNewFile()
        File(dir, "acct-add").createNewFile()
    }

    /**
     * ce/de/ext = the copy's data dirs exist; session/prefs/db = the probe's login files exist;
     * quarantine = ".blackbox-uninstall-*" dirs of <pkg> anywhere they are made; journals = files in
     * the uninstall journal dir; appDir = data/app/<pkg> exists; acctNames = times the probe's
     * account name is in accounts.conf (all slots); live/disk/view = slot listed by the engine /
     * read from disk (PersistedClones) / the main screen's state for it (active|notLoaded|needsApp|absent).
     */
    private fun state(pkg: String, slot: Int): String {
        val app = applicationContext
        val ce = BEnvironment.getDataDir(pkg, slot)
        val de = BEnvironment.getDeDataDir(pkg, slot)
        val ext = BEnvironment.getExternalDataDir(pkg, slot)
        val roots = listOfNotNull(ce.parentFile, de.parentFile, ext.parentFile, BEnvironment.getAppRootDir(),
            BEnvironment.getExternalObbDir(pkg, slot).parentFile)
        val quarantine = roots.flatMap { r ->
            r.listFiles()?.filter { it.name.startsWith(".blackbox-uninstall-") && it.name.endsWith("-$pkg") }?.map { it } ?: emptyList()
        }
        val qFiles = quarantine.sumOf { q -> q.walkTopDown().count() }
        val qConf = quarantine.count { File(it, "package.conf").isFile }
        val journals = BEnvironment.getUninstallJournalDir().list()?.size ?: 0
        val live = runCatching { Engine.listClones(app) }
        val disk = Engine.listClonesFromDisk(app)
        val persisted = runCatching { PersistedClones.read()[pkg]?.toList() }.getOrNull()
        val view = runCatching {
            CloneList.withMissingApps(live.getOrThrow(), disk) { MissingApps.phoneApp(app, it) }
                .firstOrNull { it.clone.packageName == pkg && it.clone.slot == slot }
                ?.let { if (it.needsApp) "needsApp" else if (it.notLoaded) "notLoaded" else "active" } ?: "absent"
        }.getOrElse { "ERR" }
        return "ce=${ce.exists()} de=${de.exists()} ext=${ext.exists()}" +
            " session=${File(ce, "files/session.txt").exists()} prefs=${File(ce, "shared_prefs/mail_login.xml").exists()}" +
            " db=${File(ce, "databases/mail.db").exists()} quarantine=${quarantine.size} qFiles=$qFiles qConf=$qConf" +
            " journals=$journals appDir=${BEnvironment.getAppDir(pkg).exists()} acctNames=${accountNameCount()}" +
            " live=${live.getOrNull()?.filter { it.packageName == pkg }?.map { it.slot }?.sorted() ?: "ERR"}" +
            " disk=${disk.filter { it.packageName == pkg }.map { it.slot }.sorted()} persisted=$persisted view=$view" +
            " trash=${trashOf(pkg).map { it.slot }.sorted()} trashAll=${TrashService.list().size} trashDirs=${trashDirs(pkg)} hidden=${TrashService.hiddenKeys().size}"
    }

    /** Occurrences of the probe's account name in accounts.conf (a Parcel: strings are UTF-16). */
    private fun accountNameCount(): Int = runCatching {
        val bytes = BEnvironment.getAccountsConf().readBytes()
        val needle = "smoke@hamzad".toByteArray(Charsets.UTF_16LE)
        var n = 0; var i = 0
        outer@ while (i <= bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) { i++; continue@outer }
            n++; i += needle.size
        }
        n
    }.getOrDefault(-1)

    private companion object { const val TAG = "MCSMOKE" }
}
