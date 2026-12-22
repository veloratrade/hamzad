package com.velora.multiclone.core.backup

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «نسخه‌های کنار گذاشته‌شده»: what a REPLACE restore moved aside, and putting it back.
 *
 * Layout (the same as BackupService has written since 0.2.9):
 *   <internal>/restore-safety/<stamp>/<pkg>@<slot>/data|de
 *   <external>/restore-safety/<stamp>/<pkg>@<slot>/ext
 *   <keystore>/removed/<slot>/<pkg>.restore-<stamp>          (the copy's software keys)
 *
 * Everything here only renames. Nothing is ever deleted: putting a copy's old data back first
 * moves its current data aside under a new stamp, so that state can be put back in turn. A move
 * that fails part-way is rolled back (every rename done so far is renamed back).
 */
object RestoreSafety {
    const val DIR = "restore-safety"
    const val KEYS_TAG_PREFIX = "restore-"
    /** Written next to the parts of an entry made by [undo]: which stamp was put back. */
    const val ORIGIN_FILE = "origin.txt"
    /** The copy's custom name at the time its data was moved aside (empty = default name). */
    const val NAME_FILE = "name.txt"

    private val STAMP = Regex("""\d{8}-\d{6}(-\d+)?""")

    /** [external]: the external virtual root (null when the engine has none). */
    data class Roots(val internal: File, val external: File?, val keystore: File)

    data class Part(val name: String, val dir: File, val bytes: Long)

    data class Entry(
        val stamp: String,
        val packageName: String,
        val slot: Int,
        val parts: List<Part>,
        /** The software-keys folder moved aside with this entry, or null. */
        val keysDir: File?,
        /** Stamp this entry's data replaced via [undo] (it is the data from a backup), or null. */
        val undoOf: String? = null,
        /** The copy's custom name when it was moved aside, when known ("" = default name). */
        val customName: String? = null,
    ) {
        val key get() = BackupArchive.cloneKey(packageName, slot)
        val bytes get() = parts.sumOf { it.bytes } + (keysDir?.let { RestoreSafety.du(it) } ?: 0L)
        val isEmpty get() = parts.isEmpty() && keysDir == null
    }

    data class Stamp(val stamp: String, val at: Long?, val entries: List<Entry>)

    /** Where a copy's data lives now: part name -> folder, and its software-keys folder. */
    data class Target(val parts: Map<String, File>, val keysDir: File)

    class UndoFailed(message: String, val rolledBack: Boolean, val stuck: List<Pair<File, File>>) : IOException(message)

    /** "yyyyMMdd-HHmmss[-n]" -> epoch millis (local time), or null. */
    fun parseStamp(stamp: String): Long? {
        if (!STAMP.matches(stamp)) return null
        return runCatching {
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { isLenient = false }.parse(stamp.substring(0, 15))?.time
        }.getOrNull()
    }

    fun formatStamp(at: Long): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(at))

    private fun baseFor(roots: Roots, part: String): File? =
        if (part == BackupArchive.PART_EXT) roots.external else roots.internal

    fun partDir(roots: Roots, stamp: String, pkg: String, slot: Int, part: String): File? =
        baseFor(roots, part)?.let { File(it, "$DIR/$stamp/${BackupArchive.cloneKey(pkg, slot)}/$part") }

    fun entryDir(base: File, stamp: String, pkg: String, slot: Int) =
        File(base, "$DIR/$stamp/${BackupArchive.cloneKey(pkg, slot)}")

    /** Same path as top.niunaijun.blackbox.core.softks.FullRestore.moveAside(slot, pkg, "restore-<stamp>"). */
    fun keysAsideDir(roots: Roots, stamp: String, pkg: String, slot: Int) =
        File(roots.keystore, "removed/$slot/$pkg.$KEYS_TAG_PREFIX$stamp")

    /** "<pkg>@<slot>" -> (pkg, slot), or null. */
    fun parseKey(key: String): Pair<String, Int>? {
        val at = key.lastIndexOf('@')
        if (at <= 0) return null
        val slot = key.substring(at + 1).toIntOrNull() ?: return null
        if (slot < 0) return null
        return key.substring(0, at) to slot
    }

    /** Every stamp with something still aside, newest first. Entries already put back are left out. */
    fun list(roots: Roots): List<Stamp> {
        // (stamp, key) -> parts
        val parts = LinkedHashMap<Pair<String, String>, MutableList<Part>>()
        val origin = HashMap<Pair<String, String>, String>()
        val names = HashMap<Pair<String, String>, String>()
        for (base in listOfNotNull(roots.internal, roots.external).distinctBy { it.absolutePath }) {
            val safety = File(base, DIR)
            for (s in safety.listFiles().orEmpty().filter { it.isDirectory && parseStamp(it.name) != null }) {
                for (e in s.listFiles().orEmpty().filter { it.isDirectory }) {
                    if (parseKey(e.name) == null) continue
                    val k = s.name to e.name
                    for (p in BackupArchive.PARTS) {
                        val isExtPart = p == BackupArchive.PART_EXT
                        val inRightRoot = if (isExtPart) base == roots.external else base == roots.internal
                        val d = File(e, p)
                        if (inRightRoot && d.isDirectory) parts.getOrPut(k) { ArrayList() } += Part(p, d, du(d))
                    }
                    readSmall(File(e, ORIGIN_FILE))?.removePrefix("undo:")?.let { origin[k] = it }
                    readSmall(File(e, NAME_FILE))?.let { names[k] = it }
                }
            }
        }
        // keys: removed/<slot>/<pkg>.restore-<stamp>
        val keys = HashMap<Pair<String, String>, File>()
        for (slotDir in File(roots.keystore, "removed").listFiles().orEmpty().filter { it.isDirectory }) {
            val slot = slotDir.name.toIntOrNull() ?: continue
            for (d in slotDir.listFiles().orEmpty().filter { it.isDirectory }) {
                val i = d.name.lastIndexOf(".$KEYS_TAG_PREFIX")
                if (i <= 0) continue
                val stamp = d.name.substring(i + 1 + KEYS_TAG_PREFIX.length)
                if (parseStamp(stamp) == null) continue
                keys[stamp to BackupArchive.cloneKey(d.name.substring(0, i), slot)] = d
            }
        }
        val all = LinkedHashSet<Pair<String, String>>().apply { addAll(parts.keys); addAll(keys.keys) }
        return all.mapNotNull { k ->
            val (pkg, slot) = parseKey(k.second) ?: return@mapNotNull null
            Entry(k.first, pkg, slot, parts[k].orEmpty().sortedBy { BackupArchive.PARTS.indexOf(it.name) }, keys[k], origin[k], names[k])
        }.filter { !it.isEmpty }
            .groupBy { it.stamp }
            .map { (s, es) -> Stamp(s, parseStamp(s), es.sortedWith(compareBy({ it.packageName }, { it.slot }))) }
            .sortedByDescending { it.stamp }
    }

    /** A stamp not used yet in any of the three places (adds "-1", "-2"... within the same second). */
    fun newStamp(roots: Roots, at: Long): String {
        val base = formatStamp(at)
        fun name(n: Int) = if (n == 0) base else "$base-$n"
        fun used(s: String) = listOfNotNull(roots.internal, roots.external).any { File(it, "$DIR/$s").exists() } ||
            File(roots.keystore, "removed").listFiles().orEmpty().any { sd ->
                sd.listFiles().orEmpty().any { it.name.endsWith(".$KEYS_TAG_PREFIX$s") }
            }
        var n = 0
        while (used(name(n))) n++
        return name(n)
    }

    /** Renames, remembered so they can be undone in reverse order when a later one fails. */
    class Journal {
        val moves = ArrayList<Pair<File, File>>()

        fun move(from: File, to: File, what: String) {
            if (to.exists()) throw IOException("$what: destination already exists: $to")
            to.parentFile?.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("$what: cannot create $it") }
            if (!from.renameTo(to)) throw IOException("$what: rename failed $from -> $to")
            moves += from to to
        }

        /** Renames everything back; returns the moves that could not be undone (none = fully rolled back). */
        fun rollback(): List<Pair<File, File>> {
            val stuck = ArrayList<Pair<File, File>>()
            for ((from, to) in moves.asReversed()) {
                val ok = !from.exists() && (from.parentFile?.let { it.isDirectory || it.mkdirs() } ?: true) && to.renameTo(from)
                if (!ok) stuck += from to to
            }
            moves.clear()
            return stuck
        }
    }

    /**
     * Moves a copy's current data aside under [stamp] (REPLACE restore, and the first half of
     * [undo]). [customName]: the copy's current custom name, kept next to the data. On failure
     * everything moved so far is moved back and the error is rethrown.
     */
    fun moveAside(roots: Roots, pkg: String, slot: Int, target: Target, stamp: String, customName: String? = null, origin: String? = null, journal: Journal = Journal()) {
        val start = journal.moves.size
        try {
            moveAsideInto(roots, pkg, slot, target, stamp, customName, origin, journal)
        } catch (t: Throwable) {
            val mine = Journal().apply { moves.addAll(journal.moves.subList(start, journal.moves.size)) }
            while (journal.moves.size > start) journal.moves.removeAt(journal.moves.size - 1)
            val stuck = mine.rollback()
            if (stuck.isNotEmpty()) throw UndoFailed((t.message ?: "move aside failed") + "; not moved back: " + stuck.joinToString { "${it.second} (belongs at ${it.first})" }, false, stuck)
            throw t
        }
    }

    private fun moveAsideInto(roots: Roots, pkg: String, slot: Int, target: Target, stamp: String, customName: String?, origin: String?, journal: Journal) {
        var any = false
        for ((part, dir) in target.parts) {
            if (!dir.exists()) continue
            val dest = partDir(roots, stamp, pkg, slot, part) ?: throw IOException("no root for part $part of $pkg@$slot")
            journal.move(dir, dest, "move current $part of $pkg@$slot aside")
            any = true
        }
        if (target.keysDir.exists()) {
            journal.move(target.keysDir, keysAsideDir(roots, stamp, pkg, slot), "move keys of $pkg@$slot aside")
            any = true
        }
        if (any) {
            val e = entryDir(roots.internal, stamp, pkg, slot)
            e.mkdirs()
            if (customName != null) runCatching { File(e, NAME_FILE).writeText(customName) }
            if (origin != null) runCatching { File(e, ORIGIN_FILE).writeText("undo:$origin") }
        }
    }

    data class UndoResult(
        /** Stamp the copy's data from before the undo (the restored backup) now sits under; null = it had none. */
        val newStamp: String?,
        val partsBack: List<String>,
        val keysBack: Boolean,
    )

    /**
     * Puts [entry] back in place of the copy's current data: current data aside under a new
     * stamp, then every part and the keys of [entry] renamed back. All or nothing: on a failure
     * every rename is undone and [UndoFailed] says so (rolledBack=false lists what is left where).
     */
    fun undo(roots: Roots, entry: Entry, target: Target, now: Long, currentName: String? = null): UndoResult {
        // preflight: nothing is moved unless every move can be attempted
        for (p in entry.parts) {
            if (!p.dir.isDirectory) throw UndoFailed("missing ${p.dir}", true, emptyList())
            if (target.parts[p.name] == null) throw UndoFailed("no place for part ${p.name} on this phone", true, emptyList())
        }
        if (entry.keysDir != null && !entry.keysDir.isDirectory) throw UndoFailed("missing ${entry.keysDir}", true, emptyList())
        val hasCurrent = target.parts.values.any { it.exists() } || target.keysDir.exists()
        val stamp = newStamp(roots, now)
        val journal = Journal()
        try {
            if (hasCurrent) moveAsideInto(roots, entry.packageName, entry.slot, target, stamp, currentName, entry.stamp, journal)
            for (p in entry.parts) journal.move(p.dir, target.parts.getValue(p.name), "put ${p.name} of ${entry.key} back")
            if (entry.keysDir != null) journal.move(entry.keysDir, target.keysDir, "put keys of ${entry.key} back")
        } catch (t: Throwable) {
            val stuck = journal.rollback()
            if (stuck.isEmpty()) throw UndoFailed(t.message ?: t.javaClass.simpleName, true, emptyList())
            throw UndoFailed((t.message ?: t.javaClass.simpleName) + "; not moved back: " +
                stuck.joinToString { "${it.second} (belongs at ${it.first})" }, false, stuck)
        }
        return UndoResult(if (hasCurrent) stamp else null, entry.parts.map { it.name }, entry.keysDir != null)
    }

    private fun readSmall(f: File): String? = runCatching { if (f.isFile && f.length() < 4096) f.readText() else null }.getOrNull()

    fun du(f: File): Long {
        if (!f.exists()) return 0
        var n = 0L
        f.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { if (it.isFile && !Files.isSymbolicLink(it.toPath())) n += it.length() }
        return n
    }
}
