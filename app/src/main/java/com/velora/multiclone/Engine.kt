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
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.ClonePlanner
import com.velora.multiclone.core.GmsPolicy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.CloneLabels
import top.niunaijun.blackbox.core.env.BEnvironment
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
                out += Clone(ai.packageName, user.id, appLabel(context, ai.packageName),
                    CloneLabels.get(ai.packageName, user.id))
            }
        }
        return CloneList.sorted(out)
    }

    /** What a copy's card shows besides its name. */
    data class Row(val clone: Clone, val running: Boolean, val google: Boolean)

    /** [listClones] plus each copy's status (running, Google Play services). Engine thread. */
    fun listRows(context: Context): List<Row> {
        val clones = listClones(context)
        val google = HashMap<Int, Boolean>()
        return clones.map { c ->
            Row(c, isRunning(c), google.getOrPut(c.slot) { GmsPolicy.hasGms(googleInSlot(c.slot)) })
        }
    }

    fun row(context: Context, pkg: String, slot: Int): Row? =
        listClones(context).firstOrNull { it.packageName == pkg && it.slot == slot }
            ?.let { Row(it, isRunning(it), GmsPolicy.hasGms(googleInSlot(slot))) }

    private fun isRunning(c: Clone): Boolean = runCatching {
        BlackBoxCore.getBActivityManager().getRunningAppProcesses(c.packageName, c.slot)
            ?.mAppProcessInfoList?.isNotEmpty() == true
    }.getOrDefault(false)

    /** «فضای مصرفی»: the copy's private, device-protected and external data, in bytes. */
    fun storageBytes(c: Clone): Long = runCatching {
        listOf(
            BEnvironment.getDataDir(c.packageName, c.slot),
            BEnvironment.getDeDataDir(c.packageName, c.slot),
            BEnvironment.getExternalDataDir(c.packageName, c.slot),
        ).sumOf { dirSize(it) }
    }.getOrDefault(-1L)

    private fun dirSize(f: java.io.File): Long {
        if (!f.exists()) return 0
        if (java.nio.file.Files.isSymbolicLink(f.toPath())) return 0
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0
    }

    /** «اعلان‌ها» on a copy's screen. */
    fun notificationsOn(c: Clone): Boolean = !CloneLabels.isMuted(c.packageName, c.slot)

    fun setNotifications(c: Clone, on: Boolean): Boolean = CloneLabels.setMuted(c.packageName, c.slot, !on)

    /** «سرویس‌های گوگل» on a copy's screen (its slot); applied right away. Returns hasGms. */
    fun setGoogleForSlot(context: Context, slot: Int, on: Boolean): Boolean {
        Settings.setGoogleServicesForSlot(context, slot, on)
        return syncGoogleServices(context, slot)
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
                    // A new copy starts with the default name, even in a slot a renamed copy used.
                    CloneLabels.clear(pkg, slot)
                    syncGoogleServices(context, slot)
                } else failed[slot] = r?.msg ?: "نامشخص"
            } catch (t: Throwable) {
                failed[slot] = t.message ?: t.javaClass.simpleName
            }
        }
        return AddReport(label, created, failed, plan.skipped)
    }

    /**
     * Applies «سرویس‌های گوگل در نسخه‌ها» to [slot]; never throws (a copy still launches).
     * What to install or remove is decided only by [GmsPolicy.plan]; each package is installed on
     * its own, and a failed optional one never undoes the others (0.2.2 and older rolled back
     * Google Play services whenever any of ~16 Google packages failed, so copies never had it).
     * Returns whether the slot has Google Play services afterwards.
     */
    fun syncGoogleServices(context: Context, slot: Int): Boolean {
        try {
            val enabled = Settings.googleServicesForSlot(context, slot)
            val onPhone = GmsPolicy.GOOGLE_PACKAGES.filter { phoneHas(context, it) }.toSet()
            val before = googleInSlot(slot)
            val plan = GmsPolicy.plan(enabled, onPhone, before)
            if (plan.removeAll) {
                core().uninstallGms(slot)
                Log.i(TAG, "GMS slot $slot: removed (setting off)")
                return false
            }
            val failed = LinkedHashMap<String, String>()
            for (pkg in plan.install) {
                val r = runCatching { core().installPackageAsUser(pkg, slot) }
                val res = r.getOrNull()
                if (res == null || !res.success) {
                    failed[pkg] = res?.msg?.replace('\n', ' ') ?: r.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "?"
                }
            }
            val after = if (plan.isNoop) before else googleInSlot(slot)
            val has = GmsPolicy.hasGms(after)
            if (!plan.isNoop || !has) {
                Log.i(TAG, "GMS slot $slot: enabled=$enabled onPhone=$onPhone before=$before " +
                    "installed=${plan.install - failed.keys} failed=$failed inSlot=$after hasGms=$has")
            }
            for ((pkg, msg) in failed) CrashLog.note("Google package $pkg not installed in slot $slot: $msg")
            return has
        } catch (t: Throwable) {
            CrashLog.record("syncGoogleServices($slot)", t)
            return false
        }
    }

    private fun phoneHas(context: Context, pkg: String): Boolean = try {
        context.packageManager.getApplicationInfo(pkg, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Google packages (of [GmsPolicy.GOOGLE_PACKAGES]) installed in [slot]. */
    private fun googleInSlot(slot: Int): Set<String> =
        GmsPolicy.GOOGLE_PACKAGES.filter { runCatching { core().isInstalled(it, slot) }.getOrDefault(false) }.toSet()

    /** Opens a copy. Returns false when the engine reports it could not. Call on the engine thread. */
    fun launch(context: Context, clone: Clone): Boolean {
        syncGoogleServices(context, clone.slot)
        return core().launchApk(clone.packageName, clone.slot)
    }

    /**
     * «تغییر نام»: stores the copy's name ([input] empty = back to the default) and returns the
     * copy as the list will show it. Throws when the name could not be saved.
     */
    fun rename(clone: Clone, input: String?): Clone {
        val name = CloneNaming.normalize(input)
        check(CloneLabels.set(clone.packageName, clone.slot, name)) { "could not save the name" }
        return clone.copy(customName = name)
    }

    fun delete(context: Context, clone: Clone) {
        runCatching { core().stopPackage(clone.packageName, clone.slot) }
        core().uninstallPackageAsUser(clone.packageName, clone.slot)
        CloneLabels.clear(clone.packageName, clone.slot)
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
