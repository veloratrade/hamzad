package com.velora.multiclone.core

/** One copy of an app inside the engine: package + virtual user slot. */
data class Clone(
    val packageName: String,
    val slot: Int,
    val appLabel: String,
) {
    /** Number shown to the user: slot 0 is «۱». */
    val number: Int get() = slot + 1

    val displayName: String get() = CloneNaming.label(appLabel, slot)

    val shortcutId: String get() = ShortcutIds.of(packageName, slot)
}

object CloneNaming {
    fun label(appLabel: String, slot: Int): String =
        "${appLabel.trim().ifEmpty { "برنامه" }} ${PersianDigits.toPersian(slot + 1)}"

    /** Short label for a home-screen shortcut (launchers cut long labels). */
    fun shortcutLabel(appLabel: String, slot: Int, maxChars: Int = 14): String {
        val num = " " + PersianDigits.toPersian(slot + 1)
        val base = appLabel.trim().ifEmpty { "برنامه" }
        val room = (maxChars - num.length).coerceAtLeast(1)
        val cut = if (base.length > room) base.take(room - 1).trimEnd() + "…" else base
        return cut + num
    }
}

object ShortcutIds {
    private const val PREFIX = "clone:"

    fun of(packageName: String, slot: Int): String = "$PREFIX$packageName:$slot"

    /** Returns (package, slot) or null when [id] is not one of ours. */
    fun parse(id: String?): Pair<String, Int>? {
        if (id == null || !id.startsWith(PREFIX)) return null
        val rest = id.removePrefix(PREFIX)
        val colon = rest.lastIndexOf(':')
        if (colon <= 0 || colon == rest.length - 1) return null
        val pkg = rest.substring(0, colon)
        val slot = rest.substring(colon + 1).toIntOrNull() ?: return null
        if (slot < 0 || !PackageNames.isValid(pkg)) return null
        return pkg to slot
    }
}

object PackageNames {
    private val SEGMENT = Regex("[A-Za-z][A-Za-z0-9_]*")

    fun isValid(name: String): Boolean {
        val parts = name.split('.')
        return parts.size >= 2 && parts.all { SEGMENT.matches(it) }
    }
}

object CloneList {
    /** Groups by app (label, then package) and orders copies by number. */
    fun sorted(clones: List<Clone>): List<Clone> =
        clones.sortedWith(
            compareBy<Clone>({ it.appLabel.lowercase() }, { it.packageName }, { it.slot })
        )

    fun slotsOf(clones: List<Clone>, packageName: String): Set<Int> =
        clones.filter { it.packageName == packageName }.mapTo(HashSet()) { it.slot }
}
