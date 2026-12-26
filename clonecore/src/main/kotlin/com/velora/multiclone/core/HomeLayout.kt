package com.velora.multiclone.core

/**
 * 0.2.23 «مدیریت کلون‌ها» (owner 2026-12-26): the user's own order of the home grid and its
 * folders. Kept only in Hamzad's own settings (never in the clone engine, never in a copy's data)
 * and in the encrypted backup. Pure rules, JVM-tested; the app only stores and draws the result.
 *
 * Model: [HomeLayout.top] is the grid from first to last, each entry a copy key ("pkg@slot",
 * [CloneIdentity.key]) or a folder reference ([HomeLayouts.folderRef]); each [HomeFolder] keeps its
 * copies in order. A key is in at most one place.
 *
 * Rules:
 *  - a layout that was never arranged is empty: the grid keeps the 0.2.13 order (pins, favorites,
 *    the rest); copies the layout does not know yet come after the arranged ones in that order;
 *  - a key whose copy is not listed right now (engine busy, phone app missing from the list) keeps
 *    its place and is only skipped when drawing, so a slow list never shuffles or empties folders;
 *  - deleting a folder never deletes a copy: its copies go back to the grid where the folder was;
 *  - a deleted (trashed) copy leaves its folder ([HomeLayouts.remove]); a restored one comes back on
 *    the main grid (its key is not in any folder any more).
 */
data class HomeFolder(val id: String, val name: String, val members: List<String>)

data class HomeLayout(val top: List<String> = emptyList(), val folders: List<HomeFolder> = emptyList()) {
    val isEmpty: Boolean get() = top.isEmpty() && folders.isEmpty()
    fun folder(id: String): HomeFolder? = folders.firstOrNull { it.id == id }
}

/** One cell of the home grid. */
sealed class HomeItem {
    abstract val id: String

    data class Copy(val key: String) : HomeItem() {
        override val id: String get() = key
    }

    /** [members]: the folder's copies that are listed now, in folder order. */
    data class Folder(val folder: HomeFolder, val members: List<String>) : HomeItem() {
        override val id: String get() = HomeLayouts.folderRef(folder.id)
    }
}

object HomeLayouts {
    const val FOLDER_PREFIX = "folder:"
    const val NAME_MAX = 40
    const val MAX_FOLDERS = 200
    private const val MAX_KEYS = 5000
    private const val FORMAT = 1
    val EMPTY = HomeLayout()

    fun folderRef(id: String) = FOLDER_PREFIX + id
    fun isFolderRef(s: String) = s.startsWith(FOLDER_PREFIX)
    fun folderIdOf(ref: String): String? = if (isFolderRef(ref)) ref.substring(FOLDER_PREFIX.length) else null

    /** A copy key as written by [CloneIdentity.key]: "<package>@<slot>". */
    fun isCopyKey(s: String): Boolean {
        val at = s.lastIndexOf('@')
        if (at <= 0 || at == s.length - 1 || s.length > 300) return false
        val slot = s.substring(at + 1).toIntOrNull() ?: return false
        val pkg = s.substring(0, at)
        return slot >= 0 && pkg.none { it.isWhitespace() || it == ':' || it == '@' }
    }

    // ---- names ----

    /** A folder name as stored: one line, trimmed, at most [NAME_MAX] characters; blank = null. */
    fun cleanName(raw: String?): String? {
        if (raw == null) return null
        val one = raw.map { if (it.isISOControl() || it == '\u2028' || it == '\u2029') ' ' else it }
            .joinToString("").replace(Regex("\\s+"), " ").trim()
        if (one.isEmpty()) return null
        return if (one.length <= NAME_MAX) one else one.substring(0, NAME_MAX).trimEnd()
    }

    /** «پوشهٔ ۱», «پوشهٔ ۲», …: the first such name not used yet. */
    fun nextFolderName(layout: HomeLayout): String {
        val used = layout.folders.map { it.name }.toSet()
        var n = 1
        while (defaultName(n) in used) n++
        return defaultName(n)
    }

    fun defaultName(n: Int) = "پوشهٔ " + PersianDigits.toPersian(n)

    /** "f1", "f2", …: the first id not used yet. */
    fun nextFolderId(layout: HomeLayout): String {
        val used = layout.folders.map { it.id }.toSet()
        var n = 1
        while ("f$n" in used) n++
        return "f$n"
    }

    // ---- reading ----

    /**
     * Repairs anything inconsistent (never throws): duplicate keys (first place wins, a folder's
     * copies counted at the folder's place), unknown entries, folder references without a folder
     * (dropped), folders missing from [HomeLayout.top] (put at the end), duplicate folder ids.
     */
    fun normalize(layout: HomeLayout): HomeLayout {
        val folders = LinkedHashMap<String, HomeFolder>()
        for (f in layout.folders) {
            if (f.id.isEmpty() || f.id in folders || folders.size >= MAX_FOLDERS) continue
            folders[f.id] = f.copy(name = cleanName(f.name) ?: f.id)
        }
        val seen = HashSet<String>()
        val placedFolders = LinkedHashSet<String>()
        val top = ArrayList<String>()
        val members = LinkedHashMap<String, MutableList<String>>()
        fun takeFolder(id: String) {
            if (!placedFolders.add(id)) return
            top += folderRef(id)
            val list = ArrayList<String>()
            for (k in folders.getValue(id).members) if (isCopyKey(k) && seen.add(k)) list += k
            members[id] = list
        }
        for (e in layout.top) {
            val fid = folderIdOf(e)
            when {
                fid != null -> if (fid in folders) takeFolder(fid)
                isCopyKey(e) -> if (seen.add(e)) top += e
            }
        }
        for (id in folders.keys) takeFolder(id)
        return HomeLayout(top, placedFolders.map { folders.getValue(it).copy(members = members.getValue(it)) })
    }

    /**
     * The grid to draw: [live] = the copies listed now, in the default order (pins, favorites, the
     * rest). Arranged entries first (skipping copies not listed now; folders always shown, also
     * empty ones), then listed copies the layout does not know yet, in [live] order.
     */
    fun resolve(layout: HomeLayout, live: List<String>): List<HomeItem> {
        val l = normalize(layout)
        val liveSet = live.toHashSet()
        val placed = HashSet<String>()
        val out = ArrayList<HomeItem>()
        for (e in l.top) {
            val fid = folderIdOf(e)
            if (fid != null) {
                val f = l.folder(fid) ?: continue
                placed += f.members
                out += HomeItem.Folder(f, f.members.filter { it in liveSet })
            } else {
                placed += e
                if (e in liveSet) out += HomeItem.Copy(e)
            }
        }
        for (k in live) if (k !in placed && placed.add(k)) out += HomeItem.Copy(k)
        return out
    }

    /** The layout with every listed copy it does not know yet appended to [HomeLayout.top]. */
    fun materialize(layout: HomeLayout, live: List<String>): HomeLayout {
        val l = normalize(layout)
        val known = HashSet<String>()
        known += l.top
        l.folders.forEach { known += it.members }
        val extra = live.filter { isCopyKey(it) && known.add(it) }
        return if (extra.isEmpty()) l else l.copy(top = l.top + extra)
    }

    /** Where [key] is: the folder id, or null when it is on the main grid (or nowhere). */
    fun folderOf(layout: HomeLayout, key: String): String? = layout.folders.firstOrNull { key in it.members }?.id

    // ---- changes (each returns the new layout; an impossible change returns the input) ----

    /**
     * Drag on the grid: [order] is the new order of the cells shown (ids of [resolve]'s items).
     * Entries not shown (copies not listed now) keep their positions. Anything else than a
     * permutation of the shown cells changes nothing.
     */
    fun reorder(layout: HomeLayout, live: List<String>, order: List<String>): HomeLayout {
        val full = materialize(layout, live)
        val shown = resolve(full, live).map { it.id }
        if (order.size != shown.size || order.toSet() != shown.toSet() || order.toSet().size != order.size) return layout
        val shownSet = shown.toHashSet()
        val it = order.iterator()
        val top = full.top.map { e -> if (e in shownSet) it.next() else e }
        return full.copy(top = top)
    }

    /** Takes [key] out of every place; returns the layout and its former place on the grid (index in top). */
    private fun detach(l: HomeLayout, key: String): Pair<HomeLayout, Int> {
        val idx = l.top.indexOf(key)
        val fid = folderOf(l, key)
        val at = if (idx >= 0) idx else if (fid != null) l.top.indexOf(folderRef(fid)) + 1 else l.top.size
        return HomeLayout(l.top.filter { it != key }, l.folders.map { f -> f.copy(members = f.members.filter { it != key }) }) to
            (if (idx >= 0) idx else at)
    }

    /**
     * Launcher-style: [dragKey] dropped on [targetId] (a copy key or a folder reference). On a copy:
     * a new folder named [name] takes the target's place with the target first, then the dragged
     * copy. On a folder: the copy goes into it (last). Returns the layout and the folder's id (null
     * when nothing changed: same cell, a folder dragged, unknown target, folder limit).
     */
    fun drop(layout: HomeLayout, live: List<String>, dragKey: String, targetId: String, name: String? = null): Pair<HomeLayout, String?> {
        if (!isCopyKey(dragKey) || dragKey == targetId) return layout to null
        val full = materialize(layout, live)
        val tfid = folderIdOf(targetId)
        if (tfid != null) {
            if (full.folder(tfid) == null) return layout to null
            return moveToFolder(layout, live, dragKey, tfid) to tfid
        }
        if (!isCopyKey(targetId)) return layout to null
        // the target in a folder (not on the grid): the dragged copy joins that folder
        folderOf(full, targetId)?.let { return moveToFolder(layout, live, dragKey, it) to it }
        if (targetId !in full.top) return layout to null
        if (full.folders.size >= MAX_FOLDERS) return layout to null
        val (d, _) = detach(full, dragKey)
        val id = nextFolderId(d)
        val folder = HomeFolder(id, cleanName(name) ?: nextFolderName(d), listOf(targetId, dragKey))
        val top = d.top.map { if (it == targetId) folderRef(id) else it }
        return HomeLayout(top, d.folders + folder) to id
    }

    /** «پوشهٔ جدید» on a copy: a new folder with just that copy, in the copy's place on the grid. */
    fun newFolder(layout: HomeLayout, live: List<String>, key: String, name: String? = null): Pair<HomeLayout, String?> {
        if (!isCopyKey(key)) return layout to null
        val full = materialize(layout, live)
        if (full.folders.size >= MAX_FOLDERS) return layout to null
        val (d, at) = detach(full, key)
        val id = nextFolderId(d)
        val folder = HomeFolder(id, cleanName(name) ?: nextFolderName(d), listOf(key))
        val top = d.top.toMutableList().apply { add(at.coerceIn(0, size), folderRef(id)) }
        return HomeLayout(top, d.folders + folder) to id
    }

    /** «انتقال به پوشه»: [key] goes last into folder [folderId], from the grid or another folder. */
    fun moveToFolder(layout: HomeLayout, live: List<String>, key: String, folderId: String): HomeLayout {
        if (!isCopyKey(key)) return layout
        val full = materialize(layout, live)
        val target = full.folder(folderId) ?: return layout
        if (key in target.members) return full
        val (d, _) = detach(full, key)
        return d.copy(folders = d.folders.map { if (it.id == folderId) it.copy(members = it.members + key) else it })
    }

    /** «خارج کردن از پوشه»: [key] back on the grid, right after its folder. */
    fun moveOut(layout: HomeLayout, live: List<String>, key: String): HomeLayout {
        val full = materialize(layout, live)
        if (folderOf(full, key) == null) return layout
        val (d, at) = detach(full, key)
        val top = d.top.toMutableList().apply { add(at.coerceIn(0, size), key) }
        return d.copy(top = top)
    }

    /** Folder order inside a folder (same rules as [reorder]); [order] = the shown members. */
    fun reorderFolder(layout: HomeLayout, live: List<String>, folderId: String, order: List<String>): HomeLayout {
        val full = materialize(layout, live)
        val f = full.folder(folderId) ?: return layout
        val liveSet = live.toHashSet()
        val shown = f.members.filter { it in liveSet }
        if (order.size != shown.size || order.toSet() != shown.toSet()) return layout
        val it = order.iterator()
        val members = f.members.map { m -> if (m in liveSet) it.next() else m }
        return full.copy(folders = full.folders.map { if (it.id == folderId) it.copy(members = members) else it })
    }

    /** «تغییر نام» of a folder; a blank name changes nothing. */
    fun rename(layout: HomeLayout, folderId: String, name: String?): HomeLayout {
        val clean = cleanName(name) ?: return layout
        if (layout.folder(folderId) == null) return layout
        return layout.copy(folders = layout.folders.map { if (it.id == folderId) it.copy(name = clean) else it })
    }

    /**
     * «حذف پوشه»: the folder goes; every copy in it (listed now or not) goes back to the grid where
     * the folder was, in folder order. No copy and no data is deleted.
     */
    fun deleteFolder(layout: HomeLayout, live: List<String>, folderId: String): HomeLayout {
        val full = materialize(layout, live)
        val f = full.folder(folderId) ?: return layout
        val ref = folderRef(folderId)
        val top = ArrayList<String>()
        for (e in full.top) if (e == ref) top += f.members else top += e
        return HomeLayout(top, full.folders.filter { it.id != folderId })
    }

    /** A copy was deleted (moved to «کلون‌های حذف‌شده») or its slot reused: it leaves every place. */
    fun remove(layout: HomeLayout, key: String): HomeLayout {
        if (key !in layout.top && layout.folders.none { key in it.members }) return layout
        return HomeLayout(layout.top.filter { it != key }, layout.folders.map { f -> f.copy(members = f.members.filter { it != key }) })
    }

    /**
     * «سنجاق» on an arranged grid: the copy moves to the front, after the copies at the front that
     * are pinned already (pin order kept), also one the layout did not know yet. A copy in a folder
     * stays there; a never-arranged grid is unchanged (the default order puts pins first anyway).
     */
    fun bringToFront(layout: HomeLayout, live: List<String>, key: String, isPinned: (String) -> Boolean): HomeLayout {
        if (layout.isEmpty || !isCopyKey(key)) return layout
        val full = materialize(layout, live)
        if (folderOf(full, key) != null) return layout
        val rest = full.top.filter { it != key }
        var at = 0
        while (at < rest.size && !isFolderRef(rest[at]) && isPinned(rest[at])) at++
        return full.copy(top = rest.toMutableList().apply { add(at, key) })
    }

    /** Only what concerns [keys] (the copies in a backup): other copies, and empty folders, left out. */
    fun restrictTo(layout: HomeLayout, keys: Set<String>): HomeLayout {
        val l = normalize(layout)
        val folders = l.folders.map { f -> f.copy(members = f.members.filter { it in keys }) }.filter { it.members.isNotEmpty() }
        val ids = folders.map { it.id }.toSet()
        val top = l.top.filter { e -> folderIdOf(e)?.let { it in ids } ?: (e in keys) }
        return HomeLayout(top, folders)
    }

    /**
     * Restore from a backup. [map]: backup copy key -> the key it was restored to on this phone.
     * The phone's own arrangement never moves; the restored copies leave any place they had here,
     * then come after it in the backup's order: a restored copy that was in a backup folder goes
     * into the phone's folder of the same name (or a new one with that name), the others on the
     * grid. A backup without an arrangement (older versions) leaves them on the main grid.
     */
    fun restore(current: HomeLayout, backup: HomeLayout?, map: Map<String, String>): HomeLayout {
        var l = normalize(current)
        for (k in map.values) l = remove(l, k)
        if (backup == null || map.isEmpty()) return l
        val b = normalize(backup)
        val top = l.top.toMutableList()
        val folders = l.folders.toMutableList()
        for (e in b.top) {
            val fid = folderIdOf(e)
            if (fid == null) {
                val k = map[e] ?: continue
                if (k !in top) top += k
                continue
            }
            val bf = b.folder(fid) ?: continue
            val mapped = bf.members.mapNotNull { map[it] }.distinct()
            if (mapped.isEmpty()) continue
            val i = folders.indexOfFirst { it.name == bf.name }
            if (i >= 0) {
                folders[i] = folders[i].copy(members = folders[i].members + mapped.filter { it !in folders[i].members })
            } else if (folders.size < MAX_FOLDERS) {
                val id = nextFolderId(HomeLayout(top, folders))
                folders += HomeFolder(id, bf.name, mapped)
                top += folderRef(id)
            } else {
                top += mapped
            }
        }
        return normalize(HomeLayout(top, folders))
    }

    // ---- storage: {"v":1,"top":[...],"folders":[{"id":..,"name":..,"members":[..]}]} ----

    fun toMap(layout: HomeLayout): Map<String, Any?> = linkedMapOf(
        "v" to FORMAT,
        "top" to layout.top,
        "folders" to layout.folders.map { linkedMapOf("id" to it.id, "name" to it.name, "members" to it.members) },
    )

    /** Anything unreadable becomes [EMPTY] (or is skipped); never throws. */
    fun fromMap(raw: Any?): HomeLayout {
        val o = raw as? Map<*, *> ?: return EMPTY
        val top = (o["top"] as? List<*>)?.mapNotNull { it as? String }?.take(MAX_KEYS) ?: emptyList()
        val folders = (o["folders"] as? List<*>)?.mapNotNull { f ->
            val m = f as? Map<*, *> ?: return@mapNotNull null
            val id = (m["id"] as? String)?.takeIf { it.isNotEmpty() && it.length <= 40 } ?: return@mapNotNull null
            val name = cleanName(m["name"] as? String) ?: return@mapNotNull null
            val members = (m["members"] as? List<*>)?.mapNotNull { it as? String }?.take(MAX_KEYS) ?: emptyList()
            HomeFolder(id, name, members)
        }?.take(MAX_FOLDERS) ?: emptyList()
        return normalize(HomeLayout(top, folders))
    }

    fun encode(layout: HomeLayout): String = com.velora.multiclone.core.backup.MiniJson.write(toMap(normalize(layout)))

    fun decode(s: String?): HomeLayout {
        if (s.isNullOrBlank()) return EMPTY
        return runCatching { fromMap(com.velora.multiclone.core.backup.MiniJson.parse(s)) }.getOrDefault(EMPTY)
    }
}
