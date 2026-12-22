package com.velora.multiclone.core

/**
 * How a copy presents itself (clone switching, phase 1): its display name, its number badge and
 * its accent color. Pure logic only; the app stores the chosen colors in a small separate file
 * keyed by [key] (never inside a copy's data) and draws them on cards, shortcuts and recents.
 */
object CloneIdentity {
    /**
     * Accent colors (ARGB). All are light enough for the dark badge text ([ON_ACCENT]) and readable
     * on the black-and-gold screens. Index 0 is Hamzad's gold. Never reorder: stored colors are
     * ARGB values, but the default assignment walks this list.
     */
    val PALETTE: List<Int> = listOf(
        0xFFD9B566.toInt(), // gold
        0xFF4FD1C5.toInt(), // teal
        0xFFF28B9B.toInt(), // rose
        0xFF7DB8F7.toInt(), // sky
        0xFFB39DFA.toInt(), // violet
        0xFFA8D86E.toInt(), // lime
        0xFFF5A65B.toInt(), // orange
        0xFFC9CED6.toInt(), // silver
    )

    /** Text color on an accent badge (same dark as «روی طلایی»). */
    val ON_ACCENT: Int = 0xFF1A1712.toInt()

    /** Store key of a copy: package + engine user id (slot), as the clone-name files. */
    fun key(packageName: String, slot: Int): String = "$packageName@$slot"

    /** Default display name, e.g. «واتساپ ۲» for slot 1. */
    fun defaultName(appLabel: String, slot: Int): String = CloneNaming.defaultLabel(appLabel, slot)

    /** Text of the number badge: slot 0 is «۱». */
    fun badgeText(slot: Int): String = PersianDigits.toPersian(slot + 1)

    fun isPaletteColor(argb: Int): Boolean = argb in PALETTE

    /** Where the walk for a new copy starts: copy ۱ gold, copy ۲ teal, ... */
    fun preferredIndex(slot: Int): Int = Math.floorMod(slot, PALETTE.size)

    /**
     * Colors for [copies] (package to slot). Copies already in [existing] (key to ARGB) keep their
     * color whatever else changes (stable). Each new copy, in order of package then slot, gets
     * the palette color used least among the copies of the same app, ties broken by walking the
     * palette from [preferredIndex]: two copies of one app never share a color while the palette
     * has room, and the result depends only on the inputs. Returns [existing] plus the new ones.
     */
    fun assign(existing: Map<String, Int>, copies: Collection<Pair<String, Int>>): Map<String, Int> {
        val out = LinkedHashMap(existing)
        val fresh = copies.distinct()
            .filter { (pkg, slot) -> key(pkg, slot) !in out }
            .sortedWith(compareBy<Pair<String, Int>>({ it.first }, { it.second }))
        for ((pkg, slot) in fresh) {
            val samePkg = out.filterKeys { it.substringBeforeLast('@') == pkg }.values
            val use = PALETTE.map { c -> samePkg.count { it == c } }
            val min = use.minOrNull() ?: 0
            val start = preferredIndex(slot)
            var pick = PALETTE[start]
            for (i in PALETTE.indices) {
                val idx = (start + i) % PALETTE.size
                if (use[idx] == min) { pick = PALETTE[idx]; break }
            }
            out[key(pkg, slot)] = pick
        }
        return out
    }
}

/** Dynamic launcher shortcuts: which copies get them (the most used, at most [MAX]). */
object ShortcutRanking {
    const val MAX = 4

    /** How often and how recently a copy was opened. */
    data class Usage(val key: String, val count: Int, val lastUsed: Long)

    /**
     * Keys of the copies for the dynamic shortcuts, best first: opened at least once, most opens
     * first, then most recent, then key (stable). At most min([max], [MAX]).
     */
    fun top(usages: Collection<Usage>, max: Int = MAX): List<String> =
        usages.filter { it.count > 0 }
            .sortedWith(compareByDescending<Usage> { it.count }.thenByDescending { it.lastUsed }.thenBy { it.key })
            .map { it.key }
            .distinct()
            .take(max.coerceIn(0, MAX))
}
