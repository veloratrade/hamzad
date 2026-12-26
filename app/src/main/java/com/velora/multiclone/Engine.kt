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
                // «کلون‌های حذف‌شده»: finish a delete/restore a kill interrupted before anything else
                TrashService.recoverIfNeeded(BlackBoxCore.getContext())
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
    fun listClones(context: Context): List<Clone> = withoutDeleting(listClonesAll(context))

    /** «کلون‌های حذف‌شده»: a copy whose delete is still being finished is never shown. */
    private fun withoutDeleting(list: List<Clone>): List<Clone> {
        val hidden = TrashService.hiddenKeys()
        if (hidden.isEmpty()) return list
        return list.filter { "${it.packageName}@${it.slot}" !in hidden }
    }

    /** Every installed copy, including one being deleted (slot planning). Engine thread. */
    fun listClonesAll(context: Context): List<Clone> {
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
        // Clone identity: every listed copy has its accent color (presentation store only).
        CloneLook.ensure(out)
        return CloneList.sorted(out)
    }

    /**
     * 0.2.5: the copies saved on disk, read without the engine server (PersistedClones). Used
     * to show the list at once and whenever the server does not answer, so copies never vanish
     * from the screen because ":black" is busy or restarting. Any thread; never throws.
     */
    fun listClonesFromDisk(context: Context): List<Clone> = withoutDeleting(listClonesFromDiskAll(context))

    fun listClonesFromDiskAll(context: Context): List<Clone> = runCatching {
        val out = ArrayList<Clone>()
        for ((pkg, slots) in top.niunaijun.blackbox.core.system.pm.PersistedClones.read()) {
            if (GmsPolicy.isGooglePackage(pkg) || GmsCore.isGoogleAppOrService(pkg)) continue
            for (slot in slots) out += Clone(pkg, slot, appLabel(context, pkg), CloneLabels.get(pkg, slot))
        }
        CloneLook.ensure(out)
        CloneList.sorted(out)
    }.onFailure { CrashLog.record("listClonesFromDisk", it) }.getOrDefault(emptyList())

    /** Slots that have Google Play services on disk (for the card chip without the server). */
    fun googleSlotsFromDisk(): Set<Int> = runCatching {
        top.niunaijun.blackbox.core.system.pm.PersistedClones.read()["com.google.android.gms"]?.toSet() ?: emptySet()
    }.getOrDefault(emptySet())

    /** Creates [count] new independent copies of [pkg]. Call on the engine thread. */
    fun addClones(context: Context, pkg: String, count: Int): AddReport {
        val label = appLabel(context, pkg)
        // 0.2.22: delete -> re-clone. A committed delete may leave a deferred quarantine
        // journal; reconcile it first so the same app/slot can be cloned again. If it is
        // still unresolved, fail clearly instead of colliding with stale slot state.
        try {
            core().recoverUninstallTransactions(pkg)
        } catch (t: Throwable) {
            throw IllegalStateException("پاک‌سازی حذف قبلی کامل نشده است؛ چند لحظه بعد دوباره تلاش کنید", t)
        }
        // Occupied = live + on-disk. A clone the engine did not load still owns its slot;
        // reusing it would collide with its data and make the new clone fail.
        val existing = CloneList.slotsOf(CloneList.union(listClonesAll(context), listClonesFromDiskAll(context)), pkg)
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
                    // ... and a fresh accent color (assigned when the list is next read).
                    CloneLook.resetFor(pkg, slot)
                    // 0.2.23: and starts on the main grid, in no folder
                    HomeLayoutStore.forget(context, pkg, slot)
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
            val enabled = Settings.googleServices(context)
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
    fun launch(context: Context, clone: Clone, source: String? = null): Boolean {
        // The copy's task in recents reads its color from the presentation store: make sure
        // it is there before the copy's first activity starts.
        CloneLook.ensure(listOf(clone))
        // 0.2.22 recovery (reports #23/#24): a stale committed uninstall journal for this
        // package must never make its remaining clones unlaunchable. Reconcile first
        // (deferred quarantine GC is non-blocking), then launch; one retry after recovery.
        runCatching { core().recoverUninstallTransactions(clone.packageName) }
            .onFailure { CrashLog.note("launch reconcile deferred for ${clone.packageName}: ${it.message}") }
        syncGoogleServices(context, clone.slot)
        var ok = core().launchApk(clone.packageName, clone.slot)
        // 0.2.22 (case D): launchApk itself now reloads the package and retries for ~4 s when the
        // copy has no launch activity yet. When that bounded wait already ran against a live
        // engine, do not wait a second time; the engine-recovery retry is for other failures.
        if (!ok && core().lastLaunchWaitedForPackage()) {
            CrashLog.note("launch returned false for ${clone.packageName}@${clone.slot} after the package reload wait")
        } else if (!ok) {
            CrashLog.note("launch returned false for ${clone.packageName}@${clone.slot}; recovering engine and retrying once")
            runCatching { EngineLink.ensureServer() }
            runCatching { core().recoverUninstallTransactions(clone.packageName) }
            ok = core().launchApk(clone.packageName, clone.slot)
        }
        // 0.2.21: a user's launch is watched; ending on Hamzad's own screen is reported (LaunchWatch)
        if (source != null) runCatching {
            val component = runCatching {
                BlackBoxCore.getBPackageManager().getLaunchIntentForPackage(clone.packageName, clone.slot)?.component?.flattenToShortString()
            }.getOrNull()
            LaunchWatch.watch(context, clone, ok, component, source)
        }
        // 0.2.15 «اجرای نسخه‌ها»: keeps Hamzad, its engine and the running copies important to
        // Android while copies run (EngineKeepService); ends by itself when none runs.
        if (ok) EngineKeepService.start(context)
        return ok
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

    /**
     * «حذف» (0.2.22, owner: «درستش کن که حذف شد بشه، با بازیابی برگردون»): the copy goes into
     * «کلون‌های حذف‌شده» with its data, software keys and AccountManager accounts (TrashService),
     * and is uninstalled, so a new copy in this slot starts with nothing. Kept 30 days.
     */
    fun delete(context: Context, clone: Clone) {
        TrashService.delete(context, clone)
        CloneLabels.clear(clone.packageName, clone.slot)
        // 0.2.23: a deleted copy leaves its folder / place on the home grid (only Hamzad's own settings)
        HomeLayoutStore.forget(context, clone.packageName, clone.slot)
        // Unknown (server error after the uninstall): keep Google services rather than guess.
        val left = runCatching { listClonesAll(context) }.getOrNull()?.count { it.slot == clone.slot } ?: return
        if (GmsPolicy.removeAfterDelete(left)) {
            runCatching { if (core().isInstallGms(clone.slot)) core().uninstallGms(clone.slot) }
                .onFailure { CrashLog.record("uninstallGms(${clone.slot})", it) }
        }
    }

    /** 0.2.14 «توقف» in the copy sheet: stops every process of the copy. Throws on engine errors. */
    fun stop(clone: Clone) {
        core().stopPackage(clone.packageName, clone.slot)
    }

    /** «پاک کردن حافظه‌ی موقت» (0.2.8): stops the copy, then empties its cache folders. Returns bytes freed. */
    fun clearCache(clone: Clone): Long {
        runCatching { core().stopPackage(clone.packageName, clone.slot) }
        return CloneStatus.clearCache(clone)
    }

    /** Throws when the server could not be asked (a shortcut must not report a live copy as gone). */
    fun isInstalled(pkg: String, slot: Int): Boolean = core().isInstalledStrict(pkg, slot)
}
