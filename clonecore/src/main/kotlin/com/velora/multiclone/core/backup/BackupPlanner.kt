package com.velora.multiclone.core.backup

/** Decisions about which backups to offer, keep, and how a restore maps onto this phone. */
object BackupPlanner {
    /** Automatic backups kept per phone; older automatic ones of that phone are removed. */
    const val KEEP_AUTO_PER_DEVICE = 3

    data class Remote(val id: String, val summary: BackupSummary)

    /**
     * The backup to offer after signing in: the newest one that has at least one copy (an
     * automatic backup of a freshly installed, still empty phone must never hide the real one).
     */
    fun latestRestorable(backups: List<Remote>): Remote? =
        backups.filter { it.summary.cloneCount > 0 && it.summary.formatVersion <= BackupManifest.FORMAT_VERSION }
            .maxByOrNull { it.summary.createdAt }

    /**
     * Automatic backups of [installId] beyond the newest [keep] ones. Manual backups and other
     * phones' backups are never returned.
     */
    fun autoBackupsToPrune(backups: List<Remote>, installId: String, keep: Int = KEEP_AUTO_PER_DEVICE): List<Remote> =
        backups.filter { it.summary.kind == BackupManifest.KIND_AUTO && it.summary.installId == installId }
            .sortedByDescending { it.summary.createdAt }
            .drop(keep)

    /** An automatic backup is skipped when there is nothing to back up. */
    fun shouldRunAuto(cloneCount: Int): Boolean = cloneCount > 0

    enum class Action {
        /** Free on this phone: install the copy in the same slot and put its data there. */
        RESTORE,
        /** This phone already has a copy of the app in that slot: needs the user's choice. */
        CONFLICT,
        /** The app itself is not installed on this phone: install it from a store first. */
        MISSING_APP,
    }

    enum class ConflictChoice { SKIP, AS_NEW_COPY, REPLACE }

    data class Item(val entry: BackupManifest.Entry, val action: Action, val targetSlot: Int)

    /**
     * Plans a restore. [existing] = copies on this phone (package -> slots), [installedApps] =
     * apps installed on the phone itself (copies run from them).
     */
    fun plan(
        entries: List<BackupManifest.Entry>,
        existing: Map<String, Set<Int>>,
        installedApps: Set<String>,
    ): List<Item> = entries.map { e ->
        when {
            e.packageName !in installedApps -> Item(e, Action.MISSING_APP, e.slot)
            e.slot in (existing[e.packageName] ?: emptySet()) -> Item(e, Action.CONFLICT, e.slot)
            else -> Item(e, Action.RESTORE, e.slot)
        }
    }

    data class Step(val entry: BackupManifest.Entry, val targetSlot: Int, val replace: Boolean)

    /**
     * Turns a plan and the user's choice for conflicts into concrete steps. AS_NEW_COPY takes the
     * lowest slot free for that app, counting slots already taken by earlier steps. REPLACE keeps
     * the slot; the caller moves the old data aside first (it is never deleted).
     */
    fun steps(
        plan: List<Item>,
        existing: Map<String, Set<Int>>,
        choice: ConflictChoice,
        maxPerApp: Int = com.velora.multiclone.core.ClonePlanner.MAX_CLONES_PER_APP,
    ): List<Step> {
        val taken = HashMap<String, MutableSet<Int>>()
        for ((pkg, slots) in existing) taken[pkg] = slots.toMutableSet()
        // Slots the backup restores into directly are taken too.
        for (i in plan) if (i.action == Action.RESTORE) taken.getOrPut(i.entry.packageName) { HashSet() } += i.targetSlot
        val out = ArrayList<Step>()
        for (i in plan) {
            when (i.action) {
                Action.MISSING_APP -> Unit
                Action.RESTORE -> out += Step(i.entry, i.targetSlot, replace = false)
                Action.CONFLICT -> when (choice) {
                    ConflictChoice.SKIP -> Unit
                    ConflictChoice.REPLACE -> out += Step(i.entry, i.targetSlot, replace = true)
                    ConflictChoice.AS_NEW_COPY -> {
                        val t = taken.getOrPut(i.entry.packageName) { HashSet() }
                        val p = com.velora.multiclone.core.ClonePlanner.plan(t, 1, maxPerApp)
                        val slot = p.slots.firstOrNull() ?: continue
                        t += slot
                        out += Step(i.entry, slot, replace = false)
                    }
                }
            }
        }
        return out
    }
}
