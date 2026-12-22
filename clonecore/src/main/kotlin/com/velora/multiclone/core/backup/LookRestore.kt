package com.velora.multiclone.core.backup

import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.PinOrder

/**
 * 0.2.11 (owner): a copy's look from PR #9 — its accent color and whether it is pinned («سنجاق») —
 * is in its backup entry ([BackupManifest.Entry.color], [BackupManifest.Entry.pinSeq]; the name
 * already was) and comes back with «بازیابی کامل». Pure: the app applies the result to CloneStyles.
 *
 * Rules:
 * - each restored copy (at its target slot) takes the backup's state: pinned or not, its color or none
 *   (none = it gets a fresh one later, as a new copy does);
 * - restored pinned copies go after every pin already on the phone that is not being restored,
 *   in their backup pin order, so the phone's own pins never move;
 * - copies not restored are never touched.
 */
object LookRestore {
    data class Target(val packageName: String, val slot: Int, val color: Int?, val pinSeq: Long?) {
        val key: String get() = CloneIdentity.key(packageName, slot)
    }

    data class Result(
        /** The whole new pin map (key to sequence). */
        val pins: Map<String, Long>,
        /** Colors to store, by key. */
        val colors: Map<String, Int>,
        /** Keys whose color must be cleared (the backup had none). */
        val clearColor: Set<String>,
    )

    fun plan(currentPins: Map<String, Long>, targets: List<Target>): Result {
        val restoredKeys = targets.map { it.key }.toSet()
        val pins = LinkedHashMap(currentPins.filterKeys { it !in restoredKeys })
        var next = PinOrder.nextSeq(pins)
        for (t in targets.filter { it.pinSeq != null }.sortedWith(compareBy({ it.pinSeq }, { it.key }))) {
            pins[t.key] = next++
        }
        val colors = LinkedHashMap<String, Int>()
        val clear = LinkedHashSet<String>()
        for (t in targets) {
            if (t.color != null) colors[t.key] = t.color else clear += t.key
        }
        return Result(pins, colors, clear)
    }
}
