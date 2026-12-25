package com.velora.multiclone.core.trash

import com.velora.multiclone.core.ClonePlanner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Properties

/**
 * «کلون‌های حذف‌شده» (0.2.22, owner 2026-12-25: «درستش کن که حذف شد بشه، با بازیابی برگردون»).
 *
 * «حذف» no longer destroys a copy at once. Its data (data, de, ext), its software keys and its
 * AccountManager accounts go into a trash entry, then the copy is uninstalled from its slot. The
 * slot is then really empty: a new copy of the same app there starts with no files and no
 * accounts. «بازیابی» puts the entry back (into its old slot, or a free slot of the same app when
 * that one is taken again; a live copy is never overwritten). Entries are kept [RETENTION_DAYS]
 * days, then removed for good; «حذف دائمی» does that at once.
 *
 * Layout:
 *   <internal>/trash/<id>/entry.properties   state machine (written first, atomically)
 *   <internal>/trash/<id>/data|de|keys       the copy's CE/DE data and software keys
 *   <internal>/trash/<id>/accounts.bin       its accounts (AccountsCodec bytes) | accounts.none
 *   <external>/trash/<id>/ext                its external data
 * Finished / purged entries are first renamed to "trash/.done-<id>" and then deleted, so a kill
 * part-way never leaves a half entry that looks real.
 *
 * Every step is idempotent and checks the disk, so [recover] (run before any engine task after a
 * start) finishes a delete, restore or purge that a kill interrupted at any point.
 *
 * Pure JVM; the engine is behind [Ops] (CloneTrashTest).
 */
class CloneTrash(
    private val roots: Roots,
    private val ops: Ops,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Debug hook after each step (the smoke kills Hamzad here). */
    private val stepHook: (String) -> Unit = {},
) {
    data class Roots(val internal: File, val external: File?)

    enum class State { DELETING, TRASHED, RESTORING, PURGING }

    data class Entry(
        val id: String,
        val packageName: String,
        val slot: Int,
        val label: String,
        /** The copy's custom name at delete time ("" = default name). */
        val customName: String,
        val deletedAt: Long,
        val state: State,
        /** Slot a restore puts it in; -1 until a restore starts. */
        val target: Int = -1,
        /** Accounts exported at delete time (-1 = not yet known). */
        val accounts: Int = -1,
    ) {
        val expiresAt get() = deletedAt + RETENTION_MS
        val key get() = "$packageName@$slot"
    }

    /** What the engine must do; implemented by the app (TrashService). */
    interface Ops {
        /** The copy's live data folders: part name ([PART_DATA], [PART_DE], [PART_EXT]) -> folder. */
        fun parts(pkg: String, slot: Int): Map<String, File>
        fun keysDir(pkg: String, slot: Int): File
        fun stop(pkg: String, slot: Int)
        fun isInstalled(pkg: String, slot: Int): Boolean
        /** The copy's own accounts (types its app authenticates) in [slot]; null = none. Throws when the engine can't be asked. */
        fun exportAccounts(pkg: String, slot: Int): ByteArray?
        /** Removes exactly the accounts in [blob] from [slot] (missing ones are fine). */
        fun removeAccounts(pkg: String, slot: Int, blob: ByteArray)
        /** Adds/updates the accounts in [blob] in [slot]; returns how many, -1 = failed. */
        fun importAccounts(pkg: String, slot: Int, blob: ByteArray): Int
        fun uninstall(pkg: String, slot: Int)
        /** Installs a new (empty) copy of [pkg] into [slot]; throws on failure. */
        fun install(pkg: String, slot: Int)
        /** Slots of [pkg] in use (live + saved on disk). */
        fun occupiedSlots(pkg: String): Set<Int>
        /** The phone still has the app (a restore needs it to install the copy). */
        fun phoneHas(pkg: String): Boolean
        /** After the data is back: name, look, Google services for [slot]. */
        fun afterRestore(pkg: String, slot: Int, customName: String) {}
    }

    /** Thrown by a test [stepHook] to stop mid-way like a kill (nothing is rolled back). */
    open class HookAbort(step: String) : Error("stopped at $step")

    class TrashException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause)
    enum class Reason { NOT_FOUND, APP_MISSING, NO_FREE_SLOT, BUSY }

    data class RecoverReport(val finishedDeletes: Int, val finishedRestores: Int, val purged: Int, val failed: Map<String, String>)

    private val internalTrash get() = File(roots.internal, DIR)
    private val externalTrash get() = roots.external?.let { File(it, DIR) }

    private fun entryDir(id: String) = File(internalTrash, id)
    private fun externalEntryDir(id: String) = externalTrash?.let { File(it, id) }
    private fun metaFile(id: String) = File(entryDir(id), META)

    fun trashPart(id: String, part: String): File? =
        if (part == PART_EXT) externalEntryDir(id)?.let { File(it, PART_EXT) } else File(entryDir(id), part)

    private fun keysFile(id: String) = File(entryDir(id), KEYS)
    private fun accountsFile(id: String) = File(entryDir(id), ACCOUNTS)
    private fun noAccountsFile(id: String) = File(entryDir(id), NO_ACCOUNTS)
    private fun importedFile(id: String) = File(entryDir(id), IMPORTED)

    // ---------------------------------------------------------------- reading

    /** Every entry with a readable meta (any state), newest first. Files only, no engine. */
    fun all(): List<Entry> = internalTrash.listFiles().orEmpty()
        .filter { it.isDirectory && !it.name.startsWith(".") && isValidId(it.name) }
        .mapNotNull { read(it.name) }
        .sortedByDescending { it.deletedAt }

    /** The deleted copies the user can restore or purge («کلون‌های حذف‌شده»). */
    fun list(): List<Entry> = all().filter { it.state == State.TRASHED }

    /** "pkg@slot" of copies being deleted right now: the main screen must not show them. */
    fun hiddenKeys(): Set<String> = all().filter { it.state == State.DELETING }.map { it.key }.toSet()

    /** True when [recover] has something to do (cheap: lists one folder). */
    fun needsRecovery(now: Long = clock()): Boolean {
        val dirs = internalTrash.listFiles().orEmpty()
        if (dirs.any { it.name.startsWith(DONE_PREFIX) }) return true
        if (externalTrash?.listFiles().orEmpty().any { it.name.startsWith(DONE_PREFIX) || !File(internalTrash, it.name).isDirectory }) return true
        return dirs.filter { it.isDirectory && isValidId(it.name) }.any { d ->
            val e = read(d.name) ?: return@any true
            e.state != State.TRASHED || now >= e.expiresAt
        }
    }

    fun get(id: String): Entry? = if (isValidId(id)) read(id) else null

    fun bytes(e: Entry): Long = du(entryDir(e.id)) + (externalEntryDir(e.id)?.let { du(it) } ?: 0L)

    // ---------------------------------------------------------------- delete

    /**
     * «حذف»: moves the copy into the trash and uninstalls it from [slot]. When it fails before
     * anything irreversible (accounts removed / uninstall), everything is put back and the error
     * is thrown: the copy is still there, untouched. A failure after that leaves the entry in
     * DELETING (the copy is hidden) and [recover] finishes it; the entry is returned.
     */
    fun delete(pkg: String, slot: Int, label: String, customName: String?): Entry {
        val id = newId(pkg, slot)
        val e = Entry(id, pkg, slot, label, customName ?: "", clock(), State.DELETING)
        if (!entryDir(id).mkdirs()) throw IOException("cannot create trash entry $id")
        writeMeta(e)
        stepHook("delete:entry")
        try {
            prepareDelete(e)
        } catch (t: Throwable) {
            if (t is HookAbort) throw t
            val stuck = rollbackPrepare(e)
            if (stuck.isEmpty()) {
                deleteEntryFiles(id)
            }
            throw t
        }
        return try {
            commitDelete(e)
        } catch (t: Throwable) {
            if (t is HookAbort) throw t
            // past the point of no return: recovery finishes it
            e
        }
    }

    /** Reversible half: accounts copied (not removed yet), data and keys renamed into the entry. */
    private fun prepareDelete(e: Entry) {
        runCatching { ops.stop(e.packageName, e.slot) }
        if (!accountsFile(e.id).isFile && !noAccountsFile(e.id).isFile) {
            val blob = ops.exportAccounts(e.packageName, e.slot)
            if (blob == null || blob.isEmpty()) noAccountsFile(e.id).createNewFile() else writeAtomic(accountsFile(e.id), blob)
        }
        stepHook("delete:accounts-exported")
        for ((part, live) in ops.parts(e.packageName, e.slot)) {
            val dest = trashPart(e.id, part) ?: continue
            if (exists(live) && !exists(dest)) rename(live, dest, "move $part of ${e.key} to trash")
        }
        stepHook("delete:moved")
        val keys = ops.keysDir(e.packageName, e.slot)
        if (exists(keys) && !exists(keysFile(e.id))) rename(keys, keysFile(e.id), "move keys of ${e.key} to trash")
        stepHook("delete:keys")
    }

    /** Puts back what [prepareDelete] moved; returns what could not be moved back. */
    private fun rollbackPrepare(e: Entry): List<File> {
        val stuck = ArrayList<File>()
        for ((part, live) in ops.parts(e.packageName, e.slot)) {
            val src = trashPart(e.id, part) ?: continue
            if (exists(src)) {
                if (exists(live) || !mkParent(live) || !src.renameTo(live)) stuck += src
            }
        }
        val keys = ops.keysDir(e.packageName, e.slot)
        if (exists(keysFile(e.id))) {
            if (exists(keys) || !mkParent(keys) || !keysFile(e.id).renameTo(keys)) stuck += keysFile(e.id)
        }
        return stuck
    }

    /** Irreversible half: the slot's accounts of the copy removed, copy uninstalled, TRASHED. */
    private fun commitDelete(e: Entry): Entry {
        if (accountsFile(e.id).isFile) ops.removeAccounts(e.packageName, e.slot, accountsFile(e.id).readBytes())
        stepHook("delete:accounts-removed")
        if (ops.isInstalled(e.packageName, e.slot)) ops.uninstall(e.packageName, e.slot)
        stepHook("delete:uninstalled")
        // the engine may have made a fresh empty folder meanwhile (a start between the steps)
        for ((part, live) in ops.parts(e.packageName, e.slot)) {
            if (exists(live) && exists(trashPart(e.id, part) ?: continue) && !ops.isInstalled(e.packageName, e.slot)) safeDelete(live)
        }
        val n = accountCount(e.id)
        val done = e.copy(state = State.TRASHED, accounts = n)
        writeMeta(done)
        return done
    }

    private fun accountCount(id: String): Int = when {
        accountsFile(id).isFile -> ACCOUNT_COUNT.invoke(accountsFile(id).readBytes())
        else -> 0
    }

    // ---------------------------------------------------------------- restore

    /** The slot [e] would be restored into now: its own slot when free, else the lowest free one. */
    fun targetSlot(e: Entry, occupied: Set<Int> = ops.occupiedSlots(e.packageName)): Int? {
        val taken = HashSet(occupied)
        // slots other restores of this app are about to take
        all().filter { it.state == State.RESTORING && it.packageName == e.packageName && it.id != e.id && it.target >= 0 }
            .forEach { taken += it.target }
        if (e.slot !in taken) return e.slot
        return ClonePlanner.plan(taken, 1).slots.firstOrNull()
    }

    /** «بازیابی»: returns the slot the copy is back in. */
    fun restore(id: String): Int {
        val e = get(id) ?: throw TrashException(Reason.NOT_FOUND, "deleted copy $id not found")
        if (e.state == State.RESTORING) return continueRestore(e)
        if (e.state != State.TRASHED) throw TrashException(Reason.BUSY, "deleted copy ${e.key} is ${e.state}")
        if (!ops.phoneHas(e.packageName)) throw TrashException(Reason.APP_MISSING, "${e.packageName} is not on the phone")
        val t = targetSlot(e) ?: throw TrashException(Reason.NO_FREE_SLOT, "no free slot for ${e.packageName}")
        val r = e.copy(state = State.RESTORING, target = t)
        writeMeta(r)
        stepHook("restore:target")
        return try {
            continueRestore(r)
        } catch (x: Throwable) {
            if (x !is HookAbort) revertIfUntouched(r)
            throw x
        }
    }

    /**
     * A restore that failed before anything was moved (the install of the empty copy failed, e.g.
     * the phone app is gone) goes back to the list instead of staying half-done.
     */
    private fun revertIfUntouched(e: Entry): Boolean {
        val untouched = !ops.isInstalled(e.packageName, e.target) && !importedFile(e.id).isFile
        if (!untouched) return false
        writeMeta(e.copy(state = State.TRASHED, target = -1))
        return true
    }

    private fun continueRestore(e: Entry): Int {
        val pkg = e.packageName
        val t = e.target
        require(t >= 0) { "restore of ${e.key} has no target slot" }
        if (!ops.isInstalled(pkg, t)) ops.install(pkg, t)
        stepHook("restore:installed")
        runCatching { ops.stop(pkg, t) }
        val live = ops.parts(pkg, t)
        for (part in PARTS) {
            val src = trashPart(e.id, part) ?: continue
            if (!exists(src)) continue
            val dest = live[part] ?: throw IOException("no place for $part of ${e.key} on this phone")
            // dest is the empty folder the install just made (the target slot was free)
            if (exists(dest)) safeDelete(dest)
            rename(src, dest, "put $part of ${e.key} back into slot $t")
        }
        stepHook("restore:moved")
        if (accountsFile(e.id).isFile && !importedFile(e.id).isFile) {
            val n = ops.importAccounts(pkg, t, accountsFile(e.id).readBytes())
            if (n < 0) throw IOException("accounts of ${e.key} not restored")
            importedFile(e.id).createNewFile()
        }
        stepHook("restore:accounts")
        if (exists(keysFile(e.id))) {
            val keys = ops.keysDir(pkg, t)
            if (exists(keys)) safeDelete(keys)
            rename(keysFile(e.id), keys, "put keys of ${e.key} back into slot $t")
        }
        stepHook("restore:keys")
        ops.afterRestore(pkg, t, e.customName)
        deleteEntryFiles(e.id)
        stepHook("restore:done")
        return t
    }

    // ---------------------------------------------------------------- purge

    /** «حذف دائمی»: the entry with its data, keys and accounts is removed for good. */
    fun purge(id: String) {
        val e = get(id) ?: run { deleteEntryFiles(id); return }
        if (e.state == State.DELETING || e.state == State.RESTORING) throw TrashException(Reason.BUSY, "deleted copy ${e.key} is ${e.state}")
        if (e.state != State.PURGING) writeMeta(e.copy(state = State.PURGING))
        stepHook("purge:marked")
        deleteEntryFiles(id)
    }

    // ---------------------------------------------------------------- recovery

    /**
     * Finishes whatever a kill interrupted and removes entries older than [RETENTION_DAYS]
     * days. A delete is always finished (never rolled back: the user asked for it), a restore
     * is finished into the slot it had chosen, a purge is finished. Never throws.
     */
    fun recover(now: Long = clock()): RecoverReport {
        var deletes = 0; var restores = 0; var purged = 0
        val failed = LinkedHashMap<String, String>()
        // leftovers of finished entries
        for (d in internalTrash.listFiles().orEmpty()) if (d.name.startsWith(DONE_PREFIX)) safeDelete(d)
        for (d in externalTrash?.listFiles().orEmpty()) {
            if (d.name.startsWith(DONE_PREFIX)) { safeDelete(d); continue }
            if (!File(internalTrash, d.name).isDirectory) safeDelete(d) // its internal entry is gone
        }
        for (d in internalTrash.listFiles().orEmpty()) {
            if (!d.isDirectory || d.name.startsWith(".") || !isValidId(d.name)) continue
            val e = read(d.name)
            try {
                if (e == null) {
                    // meta is written before anything is moved: no meta = nothing of the copy here
                    if (d.listFiles().orEmpty().none { it.name in setOf(PART_DATA, PART_DE, KEYS, ACCOUNTS) }) safeDelete(d)
                    else failed[d.name] = "entry without meta"
                    continue
                }
                when (e.state) {
                    State.DELETING -> { prepareDelete(e); commitDelete(e); deletes++ }
                    State.RESTORING -> try {
                        continueRestore(e); restores++
                    } catch (x: Throwable) {
                        if (!runCatching { revertIfUntouched(e) }.getOrDefault(false)) throw x
                        failed[e.key] = "restore undone: " + (x.message ?: x.javaClass.simpleName)
                    }
                    State.PURGING -> { deleteEntryFiles(e.id); purged++ }
                    State.TRASHED -> if (now >= e.expiresAt) { purge(e.id); purged++ }
                }
            } catch (t: Throwable) {
                failed[e?.key ?: d.name] = (t.message ?: t.javaClass.simpleName)
            }
        }
        return RecoverReport(deletes, restores, purged, failed)
    }

    // ---------------------------------------------------------------- files

    private fun deleteEntryFiles(id: String) {
        val internal = entryDir(id)
        if (internal.exists()) {
            val done = File(internalTrash, "$DONE_PREFIX$id")
            if (done.exists()) safeDelete(done)
            if (!internal.renameTo(done)) throw IOException("cannot retire trash entry $id")
        }
        externalEntryDir(id)?.let { ext ->
            if (ext.exists()) {
                val done = File(externalTrash, "$DONE_PREFIX$id")
                if (done.exists()) safeDelete(done)
                if (!ext.renameTo(done)) safeDelete(ext)
            }
        }
        File(internalTrash, "$DONE_PREFIX$id").let { if (it.exists()) safeDelete(it) }
        externalTrash?.let { File(it, "$DONE_PREFIX$id") }?.let { if (it.exists()) safeDelete(it) }
    }

    private fun newId(pkg: String, slot: Int): String {
        var at = clock()
        while (true) {
            val id = "$at-$slot-${pkg.replace(Regex("[^A-Za-z0-9._]"), "_")}"
            if (!entryDir(id).exists() && !File(internalTrash, "$DONE_PREFIX$id").exists()) return id
            at++
        }
    }

    private fun writeMeta(e: Entry) {
        val p = Properties()
        p["version"] = "1"
        p["id"] = e.id
        p["package"] = e.packageName
        p["slot"] = e.slot.toString()
        p["label"] = e.label
        p["name"] = e.customName
        p["deletedAt"] = e.deletedAt.toString()
        p["state"] = e.state.name
        p["target"] = e.target.toString()
        p["accounts"] = e.accounts.toString()
        val out = java.io.ByteArrayOutputStream()
        java.io.OutputStreamWriter(out, Charsets.UTF_8).use { p.store(it, null) }
        writeAtomic(metaFile(e.id), out.toByteArray())
    }

    private fun read(id: String): Entry? = runCatching {
        val f = metaFile(id)
        if (!f.isFile) return null
        val p = Properties()
        f.reader(Charsets.UTF_8).use { p.load(it) }
        Entry(
            id = p.getProperty("id")?.takeIf { it == id } ?: return null,
            packageName = p.getProperty("package") ?: return null,
            slot = p.getProperty("slot")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null,
            label = p.getProperty("label") ?: "",
            customName = p.getProperty("name") ?: "",
            deletedAt = p.getProperty("deletedAt")?.toLongOrNull() ?: return null,
            state = State.valueOf(p.getProperty("state") ?: return null),
            target = p.getProperty("target")?.toIntOrNull() ?: -1,
            accounts = p.getProperty("accounts")?.toIntOrNull() ?: -1,
        )
    }.getOrNull()

    private fun writeAtomic(f: File, bytes: ByteArray) {
        mkParent(f)
        val tmp = File(f.parentFile, f.name + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(f)) {
            // some file systems do not replace on rename
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("cannot write $f")
        }
    }

    private fun rename(from: File, to: File, what: String) {
        if (!mkParent(to)) throw IOException("$what: cannot create ${to.parentFile}")
        if (!from.renameTo(to)) throw IOException("$what: rename failed $from -> $to")
    }

    companion object {
        const val DIR = "trash"
        const val META = "entry.properties"
        const val KEYS = "keys"
        const val ACCOUNTS = "accounts.bin"
        const val NO_ACCOUNTS = "accounts.none"
        const val IMPORTED = "accounts.imported"
        const val DONE_PREFIX = ".done-"
        const val PART_DATA = "data"
        const val PART_DE = "de"
        const val PART_EXT = "ext"
        val PARTS = listOf(PART_DATA, PART_DE, PART_EXT)

        /** Owner 2026-12-25: a deleted copy is kept 30 days (not 7), then removed for good. */
        const val RETENTION_DAYS = 30
        const val RETENTION_MS = RETENTION_DAYS * 24L * 60 * 60 * 1000

        /** Number of accounts in an export blob; set by the app (AccountsCodec lives in the engine). */
        @JvmStatic var ACCOUNT_COUNT: (ByteArray) -> Int = { if (it.isEmpty()) 0 else 1 }

        private val ID = Regex("""\d{10,16}-\d{1,4}-[A-Za-z0-9._]{1,200}""")
        fun isValidId(id: String) = ID.matches(id)

        /** Days left before [e] is removed for good (0 = today), never negative. */
        fun daysLeft(e: Entry, now: Long): Int {
            val left = e.expiresAt - now
            if (left <= 0) return 0
            return ((left + 24L * 60 * 60 * 1000 - 1) / (24L * 60 * 60 * 1000)).toInt()
        }

        /** Exists, symlinks included (a dangling link still exists for our purposes). */
        internal fun exists(f: File) = f.exists() || Files.isSymbolicLink(f.toPath())

        private fun mkParent(f: File): Boolean = f.parentFile?.let { it.isDirectory || it.mkdirs() || it.isDirectory } ?: true

        /**
         * Deletes [f] without ever following a symbolic link: a copy's data folder holds "lib" ->
         * the app's native libraries, which File.deleteRecursively would empty.
         */
        fun safeDelete(f: File) {
            val path = f.toPath()
            if (Files.isSymbolicLink(path)) { f.delete(); return }
            if (f.isDirectory) f.listFiles()?.forEach { safeDelete(it) }
            f.delete()
        }

        fun du(f: File): Long {
            val path = f.toPath()
            if (!f.exists() || Files.isSymbolicLink(path)) return 0
            if (f.isFile) return f.length()
            return f.listFiles().orEmpty().sumOf { du(it) }
        }
    }
}
