package com.velora.multiclone.core

/**
 * One copy of an app inside the engine: package + virtual user slot.
 * [customName] is the name the user gave it («تغییر نام»), null = the default «<app> <n>».
 */
data class Clone(
    val packageName: String,
    val slot: Int,
    val appLabel: String,
    val customName: String? = null,
) {
    /** Number shown to the user: slot 0 is «۱». */
    val number: Int get() = slot + 1

    val displayName: String get() = CloneNaming.label(appLabel, slot, customName)

    val shortcutLabel: String get() = CloneNaming.shortcutLabel(appLabel, slot, custom = customName)

    val shortcutId: String get() = ShortcutIds.of(packageName, slot)
}

object CloneNaming {
    /** Longest name a user can give a copy. */
    const val MAX_NAME = 40

    /**
     * A name typed in «تغییر نام» as stored: control/format characters dropped (except the
     * zero-width non-joiner Persian needs), whitespace collapsed, trimmed, cut to [MAX_NAME].
     * Null = empty = back to the default name.
     */
    fun normalize(input: String?): String? {
        if (input == null) return null
        val sb = StringBuilder()
        for (ch in input) {
            when {
                ch == '\u200C' -> sb.append(ch)
                ch.isWhitespace() -> sb.append(' ')
                Character.getType(ch) == Character.CONTROL.toInt() ||
                    Character.getType(ch) == Character.FORMAT.toInt() -> Unit
                else -> sb.append(ch)
            }
        }
        val clean = sb.toString().replace(Regex(" +"), " ").trim().trim('\u200C').trim()
        if (clean.isEmpty()) return null
        if (clean.length <= MAX_NAME) return clean
        var cut = clean.take(MAX_NAME)
        // Never leave half of a surrogate pair at the end.
        if (cut.isNotEmpty() && Character.isHighSurrogate(cut.last())) cut = cut.dropLast(1)
        return cut.trimEnd()
    }

    fun defaultLabel(appLabel: String, slot: Int): String =
        "${appLabel.trim().ifEmpty { "برنامه" }} ${PersianDigits.toPersian(slot + 1)}"

    fun label(appLabel: String, slot: Int, custom: String? = null): String =
        normalize(custom) ?: defaultLabel(appLabel, slot)

    /** Short label for a home-screen shortcut (launchers cut long labels). */
    fun shortcutLabel(appLabel: String, slot: Int, maxChars: Int = 14, custom: String? = null): String {
        normalize(custom)?.let { name ->
            return if (name.length > maxChars) name.take(maxChars - 1).trimEnd() + "…" else name
        }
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

    /**
     * Copies saved on disk that the live engine list does not have (owner 2026-12-22: "copies
     * suddenly vanished"). A copy runs from the phone's own app (installBySystem); when that app
     * is uninstalled, archived (Android 15 / Play auto-archive of unused apps) or mid-update, the
     * engine does not load the copy and the list drops it, although its data stays on disk.
     */
    fun hiddenOnDisk(live: List<Clone>, disk: List<Clone>): List<Clone> {
        val seen = live.mapTo(HashSet()) { it.packageName to it.slot }
        return disk.filter { (it.packageName to it.slot) !in seen }
    }

    /** State of a copy's original app on the phone. */
    enum class PhoneApp { INSTALLED, ARCHIVED, MISSING }

    /**
     * 0.2.10 (owner): the list shown to the user. Live copies, then every copy saved on disk whose
     * phone app is uninstalled or archived, marked [Listed.needsApp] («نیاز به برنامه») so it
     * never drops out of the list; its data stays on disk and it comes back when the app is
     * reinstalled / unarchived. A hidden copy whose app IS on the phone (engine did not load it)
     * is not added here (it is reported in the notifications instead).
     */
    data class Listed(val clone: Clone, val needsApp: Boolean, val notLoaded: Boolean = false)

    fun withMissingApps(live: List<Clone>, disk: List<Clone>, phoneApp: (String) -> PhoneApp): List<Listed> {
        val state = HashMap<String, PhoneApp>()
        // 0.2.22: every on-disk clone stays visible. If its phone app is present but the
        // engine did not load it, mark it notLoaded (warning/recovery) instead of making
        // it vanish after e.g. deleting another clone and reloading the list.
        val hidden = hiddenOnDisk(live, disk).map {
            val phone = state.getOrPut(it.packageName) { phoneApp(it.packageName) }
            Listed(it, needsApp = phone != PhoneApp.INSTALLED, notLoaded = phone == PhoneApp.INSTALLED)
        }
        return live.map { Listed(it, false) } + hidden.sortedWith(
            compareBy<Listed>({ it.clone.appLabel.lowercase() }, { it.clone.packageName }, { it.clone.slot })
        )
    }

    /** Every copy once (live entries win), for a backup that must not miss a hidden copy. */
    fun union(live: List<Clone>, disk: List<Clone>): List<Clone> = sorted(live + hiddenOnDisk(live, disk))
}
