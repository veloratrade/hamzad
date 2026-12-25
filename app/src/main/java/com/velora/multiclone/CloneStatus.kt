package com.velora.multiclone

import com.velora.multiclone.core.Clone
import java.io.File
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment

/**
 * What a copy's card shows besides its name: running now, Google Play services in its slot, and
 * (0.2.10) [needsApp]: its phone app is uninstalled/archived («نیاز به برنامه», MissingApps).
 */
data class CloneInfo(val clone: Clone, val running: Boolean, val googlePlay: Boolean, val needsApp: Boolean = false, val notLoaded: Boolean = false)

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

    /** The copy's cache folders (data/cache, data/code_cache, external Android/data/<pkg>/cache). */
    fun cacheDirs(clone: Clone): List<File> = runCatching {
        listOfNotNull(
            BEnvironment.getDataDir(clone.packageName, clone.slot)?.let { File(it, "cache") },
            BEnvironment.getDataDir(clone.packageName, clone.slot)?.let { File(it, "code_cache") },
            BEnvironment.getDeDataDir(clone.packageName, clone.slot)?.let { File(it, "cache") },
            BEnvironment.getExternalDataDir(clone.packageName, clone.slot)?.let { File(it, "cache") },
        )
    }.getOrDefault(emptyList())

    /** «حافظه‌ی موقت» of a copy in bytes (null = folders not available). Off the UI thread. */
    fun cacheBytes(clone: Clone): Long? = runCatching { cacheDirs(clone).sumOf { sizeOf(it) } }.getOrNull()

    /**
     * Deletes the contents of the copy's cache folders (the folders themselves stay). Only the
     * copy's own files: links are not followed. Returns the bytes freed. Stop the copy first.
     */
    fun clearCache(clone: Clone): Long {
        var freed = 0L
        for (dir in cacheDirs(clone)) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.forEach { child -> freed += deleteTree(child) }
        }
        return freed
    }

    private fun deleteTree(f: File): Long {
        if (java.nio.file.Files.isSymbolicLink(f.toPath())) { f.delete(); return 0 }
        var n = 0L
        if (f.isDirectory) f.listFiles()?.forEach { n += deleteTree(it) } else n += f.length()
        f.delete()
        return n
    }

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
