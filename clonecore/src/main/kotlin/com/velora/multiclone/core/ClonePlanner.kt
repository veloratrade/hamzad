package com.velora.multiclone.core

/**
 * Decides which virtual user slots receive new copies of an app.
 *
 * Every copy of an app lives in its own virtual user (slot), so each has separate data,
 * accounts and saves. Slot ids start at 0 and the lowest free slots are reused first,
 * which keeps clone numbers small after a copy is deleted.
 */
object ClonePlanner {
    /** Hard ceiling of copies of one app, to protect RAM and storage. */
    const val MAX_CLONES_PER_APP = 30

    data class Plan(
        /** Slots to install into, ascending. */
        val slots: List<Int>,
        /** How many of the requested copies were dropped because of the per-app ceiling. */
        val skipped: Int,
    ) {
        val isEmpty get() = slots.isEmpty()
    }

    fun plan(
        occupiedSlots: Collection<Int>,
        requested: Int,
        maxPerApp: Int = MAX_CLONES_PER_APP,
    ): Plan {
        require(requested >= 0) { "requested must be >= 0" }
        val occupied = occupiedSlots.filter { it >= 0 }.toHashSet()
        val room = (maxPerApp - occupied.size).coerceAtLeast(0)
        val take = minOf(requested, room)
        val slots = ArrayList<Int>(take)
        var candidate = 0
        while (slots.size < take) {
            if (candidate !in occupied) slots += candidate
            candidate++
        }
        return Plan(slots, requested - take)
    }
}
