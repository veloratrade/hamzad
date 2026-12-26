package com.velora.multiclone

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.BlackBoxCore

/**
 * Keeps the engine server process (":black") reachable and recovers it when it is not.
 *
 * Why (0.2.1 report, Samsung Android 17): ":black" only ever hosted a content provider that
 * the other processes call briefly, so Android ranked it as an empty cached process even while
 * the app or a copy was on screen. It then stopped answering binder calls (FAILED_TRANSACTION
 * while still alive), was later killed, and the main screen showed "no copies"; a copy left
 * running without its server got a second process for the same app (stop/reopen loop).
 *
 * - The main process and every copy process (":pN") bind [KeepAliveService], which runs in
 *   ":black". A bound service takes its clients' importance, so ":black" stays as important as
 *   whatever is on screen, and BIND_AUTO_CREATE makes Android restart it if it is killed.
 * - The bind is made in attachBaseContext, before the engine installs its hooks (the engine
 *   redirects bindService inside copy processes).
 * - A copy process whose server died ends itself: the new server does not know it, and keeping
 *   it alive is what produced two processes of the same copy.
 * - [ensureServer] (main process, engine thread) checks the server with a real query and, when
 *   it does not answer, drops cached binders, pokes the provider, and as a last resort restarts
 *   ":black" (same Linux user, so killProcess is allowed). Copy data on disk is never touched.
 */
object EngineLink {
    private const val TAG = "MultiCloneLink"
    private const val SERVER_SUFFIX = ":black"

    enum class Kind { MAIN, SERVER, COPY, OTHER }

    @Volatile var kind: Kind = Kind.OTHER
        private set
    @Volatile private var bound = false
    @Volatile private var connectedAt = 0L
    @Volatile var lastRecovery: String? = null
        private set

    private const val RECONNECT_MS = 5_000L
    private val reconnect by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private val probe = Executors.newCachedThreadPool { r -> Thread(r, "multiclone-probe").apply { isDaemon = true } }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            connectedAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "engine server connected (${kind})")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val at = SystemClock.elapsedRealtime()
            serverGone("disconnected")
            // 0.2.15: Android normally restarts ":black" for this binding at once; when it is not
            // back after a few seconds (restart delayed or dropped), bind again.
            if (kind == Kind.MAIN) {
                reconnect.postDelayed({
                    if (connectedAt < at) rebind("not back ${RECONNECT_MS / 1000}s after disconnect")
                }, RECONNECT_MS)
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            serverGone("binding died")
            // 0.2.5: after onBindingDied Android never restarts the binding by itself; without
            // a new bind ":black" lost its importance for good (cached -> frozen/killed) and the
            // list stayed unreadable. The main process binds again.
            if (kind == Kind.MAIN) rebind("binding died")
        }

        override fun onNullBinding(name: ComponentName?) {
            Log.w(TAG, "engine server null binding (${kind})")
        }
    }

    private fun serverGone(why: String) {
        Log.w(TAG, "engine server $why (${kind})")
        when (kind) {
            Kind.COPY -> {
                // The restarted server has no record of this process; a second process of the same
                // copy would then be started over the same data. End this one instead.
                CrashLog.note("copy process ${CrashLog.processName()} ended: engine server $why")
                // 0.2.15: the reason shows in Android's exit history («علت‌های توقف»).
                if (Build.VERSION.SDK_INT >= 30) runCatching {
                    (MultiCloneApp.appContext.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
                        .setProcessStateSummary("engine-gone:$why".toByteArray())
                }
                Process.killProcess(Process.myPid())
            }
            Kind.MAIN -> runCatching { BlackBoxCore.get().resetServiceConnections() }
            else -> Unit
        }
    }

    @Volatile private var bindContext: Context? = null

    /** Main process: drop the old binding and bind again (starts ":black" if it is gone). */
    fun rebind(why: String) {
        val ctx = bindContext ?: return
        Log.w(TAG, "rebinding engine server ($why)")
        runCatching { ctx.unbindService(connection) }
        bound = false
        bind(ctx)
    }

    /** Call first thing in Application.attachBaseContext, before the engine starts. */
    fun attach(base: Context) {
        val name = processName(base)
        kind = when {
            name == base.packageName -> Kind.MAIN
            name.endsWith(SERVER_SUFFIX) -> Kind.SERVER
            name.startsWith(base.packageName + ":p") -> Kind.COPY
            else -> Kind.OTHER
        }
        if (kind == Kind.MAIN || kind == Kind.COPY) bind(base)
    }

    private fun bind(context: Context) {
        if (bound) return
        bindContext = context
        bound = runCatching {
            context.bindService(
                Intent(context, KeepAliveService::class.java),
                connection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
            )
        }.onFailure { Log.w(TAG, "bind engine server failed", it) }.getOrDefault(false)
        if (!bound) Log.w(TAG, "engine server bind refused (${kind})")
    }

    /**
     * Main process, engine thread. Returns normally when the server answers a real query;
     * otherwise recovers it or throws [Engine.EngineUnreachable]. Never deletes anything.
     *
     * 0.2.22 (phone reports #14/#15): the hung ":black" was alive but invisible to the /proc scan
     * ("restart:black(pids=[])" every time), so it was never killed and never came back. Now its
     * pid comes from ActivityManager too; it is killed, bound again and actively started (provider
     * call) with bounded waits and two restart rounds; a failure is reported automatically.
     */
    fun ensureServer() {
        if (answers()) return
        val steps = ArrayList<String>()
        runCatching { BlackBoxCore.get().resetServiceConnections() }
        val poked = withTimeout(6000) { BlackBoxCore.get().pokeServerProcess() } == true
        steps += "poke=$poked"
        if (answers()) return recovered(steps)
        if (waitForStartingServer(steps)) return recovered(steps)
        for ((round, pause) in com.velora.multiclone.core.EngineRecovery.RESTART_BACKOFF_MS.withIndex()) {
            if (pause > 0) SystemClock.sleep(pause)
            val before = serverPids()
            val killed = killServer(before)
            steps += "restart${round + 1}:black(pids=$killed)"
            if (kind == Kind.MAIN) {
                rebind("server not answering")
                steps += "rebind"
            }
            if (waitAfterRestart(killed, steps)) return recovered(steps)
        }
        val msg = "engine server not answering after ${steps.joinToString(", ")}"
        CrashLog.note(msg)
        reportFailure(msg)
        throw Engine.EngineUnreachable(msg)
    }

    private fun recovered(steps: List<String>) {
        lastRecovery = "engine server recovered after ${steps.joinToString(", ")}"
        Log.i(TAG, lastRecovery!!)
        CrashLog.note(lastRecovery!!)
    }

    @Volatile private var lastFailureReportAt: Long? = null

    /** Automatic non-fatal report (label nonfatal) through the existing report path; rate-limited. */
    private fun reportFailure(msg: String) {
        val now = System.currentTimeMillis()
        if (!com.velora.multiclone.core.EngineRecovery.recoveryReportDue(lastFailureReportAt, now)) return
        lastFailureReportAt = now
        val detail = "engine :black did not come back after restart\n$msg\n" +
            "black pids now=${serverPids()} copies running=${runCatching { EngineKeepService.runningCopyProcesses(MultiCloneApp.appContext) }.getOrNull()}"
        NonFatal.report(MultiCloneApp.appContext, com.velora.multiclone.core.EngineRecovery.EVENT_RECOVERY_FAILED, detail)
    }

    /**
     * 0.2.22: after a kill + rebind, keeps starting the engine (provider call = Android starts
     * ":black" for a foreground caller) and asking it, every ~1 s, within
     * [com.velora.multiclone.core.EngineRecovery.keepWaitingAfterRestart].
     */
    private fun waitAfterRestart(killed: List<Int>, steps: MutableList<String>): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        var asks = 0
        var now = serverPids()
        while (com.velora.multiclone.core.EngineRecovery.keepWaitingAfterRestart(killed, now, SystemClock.elapsedRealtime() - t0)) {
            runCatching { BlackBoxCore.get().resetServiceConnections() }
            if (now.isEmpty() || now.all { it in killed }) {
                if (kind == Kind.MAIN && !bound) bind(bindContext ?: MultiCloneApp.appContext)
                withTimeout(3000) { BlackBoxCore.get().pokeServerProcess() }
            }
            asks++
            if (answers()) {
                steps += "new server answered after ${(SystemClock.elapsedRealtime() - t0) / 1000}s (pids=${serverPids()})"
                return true
            }
            SystemClock.sleep(1000)
            now = serverPids()
        }
        steps += "new server silent ${(SystemClock.elapsedRealtime() - t0) / 1000}s (asks=$asks, pids=$now)"
        return false
    }

    /**
     * 0.2.4: a ":black" that started moments ago may still be loading its packages (after a
     * Play update of Google Play services in a slot it re-reads that big package at start).
     * Killing it then only starts the same load again, and the list never comes back
     * (hypothesis for 0.2.3 on the owner's phone: no copies shown). Give a young server up to
     * 20 s more before the restart. Returns true when it answered meanwhile.
     */
    private fun waitForStartingServer(steps: MutableList<String>): Boolean {
        val age = serverAgeMs() ?: return false
        if (age > 60_000) return false
        val until = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < until) {
            SystemClock.sleep(3000)
            runCatching { BlackBoxCore.get().resetServiceConnections() }
            if (answers()) {
                steps += "waited for starting server (age ${age / 1000}s)"
                return true
            }
        }
        steps += "starting server (age ${age / 1000}s) did not answer in 20s"
        return false
    }

    /** Age of this app's ":black" process in ms, or null when there is none / unknown. */
    private fun serverAgeMs(): Long? = runCatching {
        val pid = serverPids().firstOrNull() ?: return null
        // starttime = field 22 of /proc/<pid>/stat, in clock ticks (USER_HZ = 100 on Android).
        val stat = File("/proc/$pid/stat").readText()
        val fields = stat.substringAfterLast(')').trim().split(' ')
        val startTicks = fields[19].toLong()
        val uptimeMs = (File("/proc/uptime").readText().split(' ')[0].toDouble() * 1000).toLong()
        uptimeMs - startTicks * 10
    }.getOrNull()

    /**
     * 0.2.22: pids of this app's ":black" from ActivityManager (own processes; works where the
     * /proc scan saw nothing on Android 17) merged with the /proc scan.
     */
    private fun serverPids(): List<Int> {
        val ctx = MultiCloneApp.appContext
        val procs = ArrayList<Pair<Int, String>>()
        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.runningAppProcesses.orEmpty().forEach { procs += it.pid to it.processName }
        }
        runCatching {
            val me = Process.myUid()
            File("/proc").listFiles()?.forEach { d ->
                val pid = d.name.toIntOrNull() ?: return@forEach
                val cmd = runCatching { File(d, "cmdline").readText().substringBefore('\u0000') }.getOrNull() ?: return@forEach
                if (uidOf(d) == me) procs += pid to cmd
            }
        }
        return com.velora.multiclone.core.EngineRecovery.serverPids(procs, ctx.packageName, Process.myPid())
    }

    /** One real read from the server (users list), bounded in time so a hung server cannot hang us. */
    private fun answers(): Boolean {
        val r = withTimeout(4000) { BlackBoxCore.get().getUsersStrict(); true }
        return r == true
    }

    private fun <T> withTimeout(ms: Long, block: () -> T): T? {
        val f = probe.submit(Callable { block() })
        return try {
            f.get(ms, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            Log.w(TAG, "server check failed: ${t.cause ?: t}")
            f.cancel(true)
            null
        }
    }

    /** Kills this app's ":black" process(es) (same Linux user, so killProcess is allowed). */
    private fun killServer(pids: List<Int>): List<Int> {
        val killed = ArrayList<Int>()
        for (pid in pids) {
            runCatching { Process.killProcess(pid) }.onSuccess { killed += pid }
        }
        Log.w(TAG, "restarted engine server, killed $killed")
        return killed
    }

    private fun uidOf(procDir: File): Int? = runCatching {
        procDir.resolve("status").readLines().first { it.startsWith("Uid:") }
            .split(Regex("\\s+"))[1].toInt()
    }.getOrNull()

    private fun processName(base: Context): String {
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching { android.app.Application.getProcessName() }.getOrNull()?.let { return it }
        }
        return runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000') }
            .getOrNull() ?: base.packageName
    }
}

/**
 * Runs in the engine's ":black" process (see AndroidManifest). It does nothing itself: being
 * bound by the main and copy processes is what keeps ":black" as important as they are.
 */
class KeepAliveService : Service() {
    private val binder = Binder()
    override fun onBind(intent: Intent?): IBinder = binder
}
