package com.velora.multiclone

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.velora.multiclone.core.AddReport
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneList
import com.velora.multiclone.core.ClonePlanner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.BlackBoxCore

/** All engine calls go through one background thread; results come back on the UI thread. */
object Engine {
    private const val TAG = "MultiCloneEngine"
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "multiclone-engine") }
    private val main = Handler(Looper.getMainLooper())

    fun <T> run(task: () -> T, done: (Result<T>) -> Unit) {
        worker.execute {
            val result = runCatching { waitForServices(); task() }
            result.exceptionOrNull()?.let { Log.e(TAG, "engine task failed", it) }
            main.post { done(result) }
        }
    }

    /** The engine's server process starts lazily; wait briefly for it on first use. */
    private fun waitForServices() {
        val latch = CountDownLatch(1)
        runCatching { BlackBoxCore.get().addServiceAvailableCallback { latch.countDown() } }
            .onFailure { latch.countDown() }
        latch.await(8, TimeUnit.SECONDS)
    }

    private fun core() = BlackBoxCore.get()

    fun appLabel(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    /** Every installed copy, across all virtual user slots. Call on the engine thread. */
    fun listClones(context: Context): List<Clone> {
        val out = ArrayList<Clone>()
        val users = core().users ?: emptyList()
        for (user in users) {
            val apps = runCatching { core().getInstalledApplications(0, user.id) }
                .getOrNull() ?: continue
            for (ai in apps) {
                if (ai?.packageName == null) continue
                out += Clone(ai.packageName, user.id, appLabel(context, ai.packageName))
            }
        }
        return CloneList.sorted(out)
    }

    /** Creates [count] new independent copies of [pkg]. Call on the engine thread. */
    fun addClones(context: Context, pkg: String, count: Int): AddReport {
        val label = appLabel(context, pkg)
        val existing = CloneList.slotsOf(listClones(context), pkg)
        val plan = ClonePlanner.plan(existing, count)
        val created = ArrayList<Int>()
        val failed = LinkedHashMap<Int, String>()
        for (slot in plan.slots) {
            try {
                runCatching { core().createUser(slot) }
                    .onFailure { Log.w(TAG, "createUser($slot): ${it.message}") }
                val r = core().installPackageAsUser(pkg, slot)
                if (r != null && r.success) created += slot
                else failed[slot] = r?.msg ?: "نامشخص"
            } catch (t: Throwable) {
                failed[slot] = t.message ?: t.javaClass.simpleName
            }
        }
        return AddReport(label, created, failed, plan.skipped)
    }

    fun launch(clone: Clone): Boolean = core().launchApk(clone.packageName, clone.slot)

    fun delete(clone: Clone) {
        runCatching { core().stopPackage(clone.packageName, clone.slot) }
        core().uninstallPackageAsUser(clone.packageName, clone.slot)
    }

    fun isInstalled(pkg: String, slot: Int): Boolean =
        runCatching { core().isInstalled(pkg, slot) }.getOrDefault(false)
}
