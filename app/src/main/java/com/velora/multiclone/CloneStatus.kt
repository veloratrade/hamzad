package com.velora.multiclone

import com.velora.multiclone.core.Clone
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment

/** What a copy's card shows besides its name: running now, and Google Play services in its slot. */
data class CloneInfo(val clone: Clone, val running: Boolean, val googlePlay: Boolean)

object CloneStatus {
    private const val GMS = "com.google.android.gms"

    /**
     * Call on the engine thread after the list was read. Never throws: a status that cannot be
     * read shows as "not running" / no chip; it must never turn a listed copy into an error.
     */
    fun of(clone: Clone): CloneInfo = CloneInfo(clone, running(clone), googlePlay(clone.slot))

    fun running(clone: Clone): Boolean = runCatching {
        val info = BlackBoxCore.getBActivityManager().getRunningAppProcesses(clone.packageName, clone.slot)
        info?.mAppProcessInfoList?.isNotEmpty() == true
    }.getOrDefault(false)

    fun googlePlay(slot: Int): Boolean =
        runCatching { BlackBoxCore.get().isInstalled(GMS, slot) }.getOrDefault(false)

    /**
     * «فضای مصرفی»: bytes in the copy's private data (data + device-protected data + its external
     * Android/data and obb folders inside the engine). Plain file walk, no engine call; run it on
     * a background thread. Null when the engine's folders are not available.
     */
    fun storageBytes(clone: Clone): Long? = runCatching {
        val dirs = listOf(
            BEnvironment.getDataDir(clone.packageName, clone.slot),
            BEnvironment.getDeDataDir(clone.packageName, clone.slot),
            BEnvironment.getExternalDataDir(clone.packageName, clone.slot),
            BEnvironment.getExternalObbDir(clone.packageName, clone.slot),
        )
        dirs.sumOf { sizeOf(it) }
    }.getOrNull()

    private fun sizeOf(f: File?): Long {
        if (f == null || !f.exists()) return 0
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(f)
        var seen = 0
        while (stack.isNotEmpty() && seen < 200_000) {
            val cur = stack.removeLast()
            seen++
            // do not follow links (lib -> /data/app/...): count only the copy's own files
            if (java.nio.file.Files.isSymbolicLink(cur.toPath())) continue
            if (cur.isDirectory) cur.listFiles()?.forEach { stack.addLast(it) } else total += cur.length()
        }
        return total
    }
}
