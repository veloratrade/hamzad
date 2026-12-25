package com.velora.multiclone.core.backup

import java.io.File
import java.io.OutputStream

/**
 * 0.2.22 «پشتیبان رمزدار»: one encrypted backup file goes to every place the user set up (the
 * phone folder and/or Google Drive). A place that fails (no network, folder access withdrawn,
 * Drive consent revoked) never stops the others; each place prunes only this install's older
 * backups after its own write succeeded. JVM-tested with fake places (Drive is mocked there).
 */
object SafeSync {
    /** A place backups are kept in (the app implements the phone folder (SAF) and Drive). */
    interface Place {
        val where: SafeBackup.Where
        fun list(): List<SafeBackup.Stored>
        /** Stores [file] (already encrypted); returns what was stored. */
        fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored
        fun download(s: SafeBackup.Stored, out: OutputStream)
        fun delete(s: SafeBackup.Stored)
    }

    data class Outcome(
        val written: List<SafeBackup.Where>,
        val errors: Map<SafeBackup.Where, Throwable>,
        val pruned: Int,
    ) {
        val anyWritten: Boolean get() = written.isNotEmpty()
    }

    fun distribute(
        file: File,
        createdAt: Long,
        installId: String,
        cloneCount: Int,
        places: List<Place>,
        keep: Int = SafeBackup.KEEP_PER_INSTALL,
    ): Outcome {
        val written = ArrayList<SafeBackup.Where>()
        val errors = LinkedHashMap<SafeBackup.Where, Throwable>()
        var pruned = 0
        for (p in places) {
            try {
                p.put(file, createdAt, installId, cloneCount)
                written += p.where
            } catch (t: Throwable) {
                errors[p.where] = t
                continue
            }
            // pruning problems never count as a failed backup
            runCatching {
                for (old in SafeBackup.toPrune(p.list(), installId, keep)) {
                    runCatching { p.delete(old); pruned++ }
                }
            }
        }
        return Outcome(written, errors, pruned)
    }

    /** Every backup found in [places], newest first, and the places that could not be read. */
    fun listAll(places: List<Place>): Pair<List<SafeBackup.Stored>, Map<SafeBackup.Where, Throwable>> {
        val all = ArrayList<SafeBackup.Stored>()
        val errors = LinkedHashMap<SafeBackup.Where, Throwable>()
        for (p in places) {
            try {
                all += p.list()
            } catch (t: Throwable) {
                errors[p.where] = t
            }
        }
        return all.sortedWith(compareByDescending<SafeBackup.Stored> { it.createdAt }.thenBy { it.where }) to errors
    }
}
