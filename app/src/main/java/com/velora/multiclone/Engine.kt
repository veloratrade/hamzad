package com.velora.multiclone

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import com.velora.multiclone.core.AddReport
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneList
import com.velora.multiclone.core.ClonePlanner
import com.velora.multiclone.core.GmsPolicy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.EngineServerException
import top.niunaijun.blackbox.core.GmsCore

/** All engine calls go through one background thread; results come back on the UI thread. */
object Engine {
    private const val TAG = "MultiCloneEngine"
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "multiclone-engine") }
    private val main = Handler(Looper.getMainLooper())

    /**
     * Runs [task] on the engine thread. Before it, the engine server is checked with a real
     * query and recovered when it does not answer (EngineLink.ensureServer), so a task never
     * runs against a dead or frozen server. [retryOnServerError] re-runs a task that failed on a
     * server error once more after another recovery: only for read-only tasks (listing,
     * checking), never for adding, deleting or launching.
     */
    fun <T> run(task: () -> T, done: (Result<T>) -> Unit) = run(false, task, done)

    fun <T> read(task: () -> T, done: (Result<T>) -> Unit) = run(true, task, done)

    private fun <T> run(retryOnServerError: Boolean, task: () -> T, done: (Result<T>) -> Unit) {
        worker.execute {
            val result = try {
                MultiCloneApp.initError?.let { throw EngineUnavailable(it) }
                waitForServices()
                EngineLink.ensureServer()
                Result.success(
                    try {
                        task()
                    } catch (t: Throwable) {
                        if (!retryOnServerError || !isServerError(t)) throw t
                        Log.w(TAG, "engine task hit a server error, recovering and retrying once", t)
                        EngineLink.ensureServer()
                        task()
                    }
                )
            } catch (t: Throwable) { // Errors too (e.g. NoSuchMethodError on a new Android)
                Result.failure(t)
            }
            result.exceptionOrNull()?.let { CrashLog.record("engine task failed", it) }
            main.post { done(result) }
        }
    }

    /** True when [t] (or a cause) means the engine server could not be asked. */
    fun isServerError(t: Throwable?): Boolean {
        var c = t
        var depth = 0
        while (c != null && depth++ < 10) {
            if (c is EngineServerException || c is EngineUnreachable || c is RemoteException) return true
            c = c.cause
        }
        return false
    }

    /** The engine's server process starts lazily; wait briefly for it on first use. */
    private fun waitForServices() {
        val latch = CountDownLatch(1)
        runCatching { BlackBoxCore.get().addServiceAvailableCallback { latch.countDown() } }
            .onFailure { latch.countDown() }
        latch.await(8, TimeUnit.SECONDS)
    }

    /** The engine server process does not answer even after recovery; nothing was changed. */
    class EngineUnreachable(message: String) : IllegalStateException(message)

    /** The engine did not start in this process; carries the start-up error. */
    class EngineUnavailable(cause: Throwable) :
        IllegalStateException("موتور راه‌اندازی نشد: ${cause.javaClass.simpleName}: ${cause.message}", cause)

    private fun core() = BlackBoxCore.get()

    fun appLabel(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    /**
     * Every installed copy, across all virtual user slots. Call on the engine thread.
     * Throws when the engine server could not be asked: an unreachable server must never read
     * as "no copies" (0.2.1 showed an empty list then, and adding would have reused slot 0).
     */
    fun listClones(context: Context): List<Clone> {
        val out = ArrayList<Clone>()
        val users = core().usersStrict
        for (user in users) {
            val apps = core().getInstalledApplicationsStrict(0, user.id)
            for (ai in apps) {
                if (ai?.packageName == null) continue
                // Google services installed into a slot for its copies are not copies themselves.
                if (GmsPolicy.isGooglePackage(ai.packageName) ||
                    GmsCore.isGoogleAppOrService(ai.packageName)) continue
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
                if (r != null && r.success) {
                    created += slot
                    syncGoogleServices(context, slot)
                } else failed[slot] = r?.msg ?: "نامشخص"
            } catch (t: Throwable) {
                failed[slot] = t.message ?: t.javaClass.simpleName
            }
        }
        return AddReport(label, created, failed, plan.skipped)
    }

    /** Applies «سرویس‌های گوگل در نسخه‌ها» to [slot]; never throws (a copy still launches). */
    fun syncGoogleServices(context: Context, slot: Int) {
        try {
            val enabled = Settings.googleServices(context)
            val phoneHasGms = runCatching { core().isSupportGms }.getOrDefault(false)
            val installed = runCatching { core().isInstallGms(slot) }.getOrDefault(false)
            when (GmsPolicy.decide(enabled, phoneHasGms, installed)) {
                GmsPolicy.Action.INSTALL -> {
                    val r = core().installGms(slot)
                    if (r == null || !r.success) {
                        CrashLog.note("Google services not installed in slot $slot: ${r?.msg}")
                    } else Log.i(TAG, "Google services installed in slot $slot")
                }
                GmsPolicy.Action.REMOVE -> {
                    core().uninstallGms(slot)
                    Log.i(TAG, "Google services removed from slot $slot")
                }
                GmsPolicy.Action.NONE -> Unit
            }
        } catch (t: Throwable) {
            CrashLog.record("syncGoogleServices($slot)", t)
        }
    }

    /** Opens a copy. Returns false when the engine reports it could not. Call on the engine thread. */
    fun launch(context: Context, clone: Clone): Boolean {
        syncGoogleServices(context, clone.slot)
        return core().launchApk(clone.packageName, clone.slot)
    }

    fun delete(context: Context, clone: Clone) {
        runCatching { core().stopPackage(clone.packageName, clone.slot) }
        core().uninstallPackageAsUser(clone.packageName, clone.slot)
        // Unknown (server error after the uninstall): keep Google services rather than guess.
        val left = runCatching { listClones(context) }.getOrNull()?.count { it.slot == clone.slot } ?: return
        if (GmsPolicy.removeAfterDelete(left)) {
            runCatching { if (core().isInstallGms(clone.slot)) core().uninstallGms(clone.slot) }
                .onFailure { CrashLog.record("uninstallGms(${clone.slot})", it) }
        }
    }

    /** Throws when the server could not be asked (a shortcut must not report a live copy as gone). */
    fun isInstalled(pkg: String, slot: Int): Boolean = core().isInstalledStrict(pkg, slot)
}
