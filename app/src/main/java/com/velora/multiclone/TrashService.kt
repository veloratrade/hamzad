package com.velora.multiclone

import android.content.Context
import android.util.Log
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneList
import com.velora.multiclone.core.trash.CloneTrash
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.CloneLabels
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.softks.FullRestore
import top.niunaijun.blackbox.core.system.accounts.AccountsCodec
import top.niunaijun.blackbox.fake.frameworks.BAccountManager

/**
 * «کلون‌های حذف‌شده» (0.2.22): the engine side of [CloneTrash]. «حذف» moves a copy's data,
 * software keys and AccountManager accounts into the trash and uninstalls it, so a new copy in
 * that slot starts clean; «بازیابی» puts it back (free slot when its own is taken); entries are
 * kept 30 days. Every call except [hiddenKeys] / [list] runs on the engine thread (Engine.run).
 */
object TrashService {
    private const val TAG = "HamzadTrash"

    /** Debug builds only (DeleteWipeSmokeActivity): kill Hamzad right after this step. */
    @Volatile var killAt: String? = null

    init {
        CloneTrash.ACCOUNT_COUNT = { b -> runCatching { AccountsCodec.decode(b).size }.getOrDefault(1) }
    }

    private fun core() = BlackBoxCore.get()

    private fun roots() = CloneTrash.Roots(BEnvironment.getVirtualRoot(), BEnvironment.getExternalVirtualRoot())

    private fun trash(context: Context) = CloneTrash(roots(), ops(context.applicationContext), stepHook = { step ->
        Log.i(TAG, "step $step")
        if (BuildConfig.DEBUG && step == killAt) {
            Log.w(TAG, "debug kill at $step")
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    })

    /** Files only, any thread: the trash without an engine (list, hidden keys). */
    private fun reader() = CloneTrash(roots(), NoEngine)

    private fun ops(app: Context) = object : CloneTrash.Ops {
        override fun parts(pkg: String, slot: Int): Map<String, File> {
            val m = LinkedHashMap<String, File>()
            m[CloneTrash.PART_DATA] = BEnvironment.getDataDir(pkg, slot)
            m[CloneTrash.PART_DE] = BEnvironment.getDeDataDir(pkg, slot)
            if (BEnvironment.getExternalVirtualRoot() != null) m[CloneTrash.PART_EXT] = BEnvironment.getExternalDataDir(pkg, slot)
            return m
        }

        override fun keysDir(pkg: String, slot: Int): File = FullRestore.dir(slot, pkg)
        override fun stop(pkg: String, slot: Int) { core().stopPackage(pkg, slot) }
        override fun isInstalled(pkg: String, slot: Int) = core().isInstalledStrict(pkg, slot)
        override fun exportAccounts(pkg: String, slot: Int): ByteArray? = BAccountManager.get().exportAccounts(slot, pkg)

        override fun removeAccounts(pkg: String, slot: Int, blob: ByteArray) {
            val n = BAccountManager.get().removeAccounts(slot, blob)
            Log.i(TAG, "removed $n accounts of $pkg@$slot (kept in the trash)")
        }

        override fun importAccounts(pkg: String, slot: Int, blob: ByteArray): Int =
            BAccountManager.get().importAccounts(slot, pkg, blob).also { Log.i(TAG, "restored $it accounts of $pkg into slot $slot") }

        override fun uninstall(pkg: String, slot: Int) {
            try {
                core().uninstallPackageAsUser(pkg, slot)
            } catch (t: Throwable) {
                // committed with deferred quarantine cleanup is success (see Engine.delete before 0.2.22)
                if (t.message?.contains("Uninstall committed but quarantine cleanup") != true) throw t
                CrashLog.note("delete committed, quarantine cleanup deferred: $pkg@$slot")
            }
        }

        override fun install(pkg: String, slot: Int) {
            runCatching { core().createUser(slot) }
            val r = core().installPackageAsUser(pkg, slot)
            if (r == null || !r.success) throw IllegalStateException(r?.msg ?: "install failed")
            CloneLabels.clear(pkg, slot)
            CloneLook.resetFor(pkg, slot)
            // 0.2.23: a restored copy comes back on the main grid (in no folder)
            HomeLayoutStore.forget(app, pkg, slot)
        }

        override fun occupiedSlots(pkg: String): Set<Int> =
            CloneList.slotsOf(CloneList.union(Engine.listClonesAll(app), Engine.listClonesFromDiskAll(app)), pkg).toSet()

        override fun phoneHas(pkg: String): Boolean =
            runCatching { app.packageManager.getApplicationInfo(pkg, 0); true }.getOrDefault(false)

        override fun afterRestore(pkg: String, slot: Int, customName: String) {
            CloneLabels.set(pkg, slot, customName.ifEmpty { null })
            CloneLook.invalidate()
            Engine.syncGoogleServices(app, slot)
        }
    }

    private object NoEngine : CloneTrash.Ops {
        override fun parts(pkg: String, slot: Int) = emptyMap<String, File>()
        override fun keysDir(pkg: String, slot: Int) = File("/nonexistent")
        override fun stop(pkg: String, slot: Int) = no()
        override fun isInstalled(pkg: String, slot: Int): Boolean = no()
        override fun exportAccounts(pkg: String, slot: Int): ByteArray? = no()
        override fun removeAccounts(pkg: String, slot: Int, blob: ByteArray) = no()
        override fun importAccounts(pkg: String, slot: Int, blob: ByteArray): Int = no()
        override fun uninstall(pkg: String, slot: Int) = no()
        override fun install(pkg: String, slot: Int) = no()
        override fun occupiedSlots(pkg: String): Set<Int> = no()
        override fun phoneHas(pkg: String): Boolean = no()
        private fun no(): Nothing = throw IllegalStateException("engine call from the file-only trash reader")
    }

    // ---- reading (any thread) ----

    /** «کلون‌های حذف‌شده», newest first. */
    fun list(): List<CloneTrash.Entry> = runCatching { reader().list() }
        .onFailure { CrashLog.record("trash list", it) }.getOrDefault(emptyList())

    fun bytes(e: CloneTrash.Entry): Long = runCatching { reader().bytes(e) }.getOrDefault(0L)

    /** Copies being deleted right now ("pkg@slot"); never listed on the main screen. */
    fun hiddenKeys(): Set<String> = runCatching { reader().hiddenKeys() }.getOrDefault(emptySet())

    // ---- engine thread ----

    @Volatile private var recovering = false

    /**
     * Before any engine task: finishes a delete / restore / purge a kill interrupted and removes
     * entries older than 30 days. Cheap when there is nothing to do. Never throws.
     */
    fun recoverIfNeeded(context: Context) {
        if (recovering) return
        try {
            recovering = true
            val r = reader()
            if (!runCatching { r.needsRecovery() }.getOrDefault(false)) return
            val report = trash(context).recover()
            Log.i(TAG, "recovery: deletes=${report.finishedDeletes} restores=${report.finishedRestores} purged=${report.purged} failed=${report.failed}")
            if (report.failed.isNotEmpty()) CrashLog.note("trash recovery failed: ${report.failed}")
        } catch (t: Throwable) {
            CrashLog.record("trash recovery", t)
        } finally {
            recovering = false
        }
    }

    /** «حذف»: into the trash. Throws (copy untouched) when it fails before anything was removed. */
    fun delete(context: Context, clone: Clone): CloneTrash.Entry {
        val e = trash(context).delete(clone.packageName, clone.slot, clone.appLabel, CloneLabels.get(clone.packageName, clone.slot))
        Log.i(TAG, "deleted ${clone.packageName}@${clone.slot} -> trash ${e.id} state=${e.state} accounts=${e.accounts}")
        if (e.state != CloneTrash.State.TRASHED) CrashLog.note("delete of ${clone.packageName}@${clone.slot} not finished (${e.state}); recovery finishes it")
        return e
    }

    /** «بازیابی»: returns the slot the copy is back in. */
    fun restore(context: Context, id: String): Int {
        val slot = trash(context).restore(id)
        Log.i(TAG, "restored trash $id into slot $slot")
        return slot
    }

    /** «حذف دائمی». */
    fun purge(context: Context, id: String) {
        trash(context).purge(id)
        Log.i(TAG, "purged trash $id")
    }
}
