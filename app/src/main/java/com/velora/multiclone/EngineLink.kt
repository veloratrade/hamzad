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
     */
    fun ensureServer() {
        if (answers()) return
        val steps = ArrayList<String>()
        for (attempt in 1..4) {
            runCatching { BlackBoxCore.get().resetServiceConnections() }
            if (attempt == 3 && waitForStartingServer(steps)) {
                lastRecovery = "engine server answered after ${steps.joinToString(", ")}"
                CrashLog.note(lastRecovery!!)
                return
            }
            if (attempt == 3) {
                val killed = killServer()
                steps += "restart:black(pids=$killed)"
                SystemClock.sleep(800)
                // 0.2.5: no ":black" at all (phone: pids=[] and every poke failed) -> bind
                // again, which makes Android start it, then give it time to load.
                if (kind == Kind.MAIN) {
                    rebind("server not answering")
                    steps += "rebind"
                    SystemClock.sleep(1500)
                }
                // 0.2.21: give the server that is starting now time to answer (EngineRecovery.keepWaitingForNewServer)
                if (waitForNewServer(steps)) {
                    lastRecovery = "engine server recovered after ${steps.joinToString(", ")}"
                    CrashLog.note(lastRecovery!!)
                    return
                }
            }
            val poked = withTimeout(6000) { BlackBoxCore.get().pokeServerProcess() } == true
            steps += "poke=$poked"
            SystemClock.sleep(300L * attempt)
            if (answers()) {
                lastRecovery = "engine server recovered after ${steps.joinToString(", ")}"
                CrashLog.note(lastRecovery!!)
                return
            }
        }
        val msg = "engine server not answering after ${steps.joinToString(", ")}"
        CrashLog.note(msg)
        throw Engine.EngineUnreachable(msg)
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

    /**
     * 0.2.21: after a restart or rebind, asks the new ":black" every 2 s while it is still starting
     * (bounded by [com.velora.multiclone.core.EngineRecovery.keepWaitingForNewServer]). Each ask
     * also goes through the server's provider, which makes Android start the process if needed.
     */
    private fun waitForNewServer(steps: MutableList<String>): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        var asks = 0
        while (com.velora.multiclone.core.EngineRecovery.keepWaitingForNewServer(serverAgeMs(), SystemClock.elapsedRealtime() - t0)) {
            runCatching { BlackBoxCore.get().resetServiceConnections() }
            asks++
            if (answers()) {
                steps += "new server answered after ${(SystemClock.elapsedRealtime() - t0) / 1000}s"
                return true
            }
            SystemClock.sleep(2000)
        }
        val age = serverAgeMs()
        steps += "new server silent ${(SystemClock.elapsedRealtime() - t0) / 1000}s (asks=$asks, age=${age?.let { "${it / 1000}s" } ?: "none"})"
        return false
    }

    /** Age of this app's ":black" process in ms, or null when there is none / unknown. */
    private fun serverAgeMs(): Long? = runCatching {
        val want = MultiCloneApp.appContext.packageName + SERVER_SUFFIX
        val me = Process.myUid()
        val pid = File("/proc").listFiles()?.firstOrNull { d ->
            val p = d.name.toIntOrNull() ?: return@firstOrNull false
            p != Process.myPid() && uidOf(d) == me &&
                runCatching { File(d, "cmdline").readText().substringBefore('\u0000') }.getOrNull() == want
        } ?: return null
        // starttime = field 22 of /proc/<pid>/stat, in clock ticks (USER_HZ = 100 on Android).
        val stat = File(pid, "stat").readText()
        val fields = stat.substringAfterLast(')').trim().split(' ')
        val startTicks = fields[19].toLong()
        val uptimeMs = (File("/proc/uptime").readText().split(' ')[0].toDouble() * 1000).toLong()
        uptimeMs - startTicks * 10
    }.getOrNull()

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

    /** Kills this app's ":black" process(es) found in /proc. Only processes of our own Linux user. */
    private fun killServer(): List<Int> {
        val me = Process.myUid()
        val want = MultiCloneApp.appContext.packageName + SERVER_SUFFIX
        val killed = ArrayList<Int>()
        File("/proc").listFiles()?.forEach { d ->
            val pid = d.name.toIntOrNull() ?: return@forEach
            val cmd = runCatching { File(d, "cmdline").readText().substringBefore('\u0000') }.getOrNull()
            if (cmd == want && pid != Process.myPid() && uidOf(d) == me) {
                Process.killProcess(pid)
                killed += pid
            }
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
