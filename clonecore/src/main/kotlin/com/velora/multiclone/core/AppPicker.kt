package com.velora.multiclone.core

/**
 * 0.2.13 app picker («انتخاب برنامه»), the pure part: which apps are listed, in which sections and
 * order, and what the screen shows when there is nothing to list. The screen
 * (PickAppActivity) only draws [build]'s items.
 *
 *  • «مورد علاقه» first (apps the user starred, user or system), then «برنامه‌ها» (user apps),
 *    then «برنامه‌های سیستمی» (preinstalled apps with a launcher icon) — a section only when it
 *    has apps; each sorted by name with [AppPicker.compareLabels] (Persian alphabet order).
 *  • The search box filters every section by name or package ([AppSearch.matches]).
 */
object AppPicker {
    data class App(
        val pkg: String,
        val label: String,
        val system: Boolean = false,
        val game: Boolean = false,
        /** How many copies of this app exist already (0 = not cloned). */
        val copies: Int = 0,
        val favorite: Boolean = false,
    )

    enum class Section { FAVORITES, APPS, SYSTEM }

    sealed class Item {
        data class Header(val section: Section, val count: Int) : Item()
        data class Row(val app: App, val section: Section) : Item()
    }

    enum class State { LOADING, NO_APPS, NO_RESULTS, LIST }

    /** Persian alphabet (with آ/ا variants and ئ, ة, ۀ placed next to their base letter). */
    private const val ALPHABET = "آاأإءئبپتةثجچحخدذرزژسشصضطظعغفقکگلمنوؤهۀهی"

    private val rank: Map<Char, Int> = HashMap<Char, Int>().also { m ->
        ALPHABET.forEachIndexed { i, c -> if (c !in m) m[c] = i }
    }

    /**
     * Sort key class of one character: digits, then Persian/Arabic letters (alphabet order),
     * then Latin letters (a–z), then everything else (by code point).
     */
    private fun charKey(c: Char): Pair<Int, Int> = when {
        c in '0'..'9' -> 0 to (c - '0')
        c in rank -> 1 to rank.getValue(c)
        c in 'a'..'z' -> 2 to (c - 'a')
        else -> 3 to c.code
    }

    /** Name order of the picker: Persian alphabet order, case and ي/ك/ZWNJ/digit forms ignored. */
    fun compareLabels(a: String, b: String): Int {
        val x = AppSearch.normalize(a)
        val y = AppSearch.normalize(b)
        val n = minOf(x.length, y.length)
        for (i in 0 until n) {
            if (x[i] == y[i]) continue
            val kx = charKey(x[i]); val ky = charKey(y[i])
            if (kx.first != ky.first) return kx.first.compareTo(ky.first)
            if (kx.second != ky.second) return kx.second.compareTo(ky.second)
        }
        return x.length.compareTo(y.length)
    }

    private val order: Comparator<App> = Comparator<App> { a, b -> compareLabels(a.label, b.label) }
        .thenBy { it.pkg }

    fun sectionOf(app: App): Section = when {
        app.favorite -> Section.FAVORITES
        app.system -> Section.SYSTEM
        else -> Section.APPS
    }

    /** The picker's rows for [query]: headers + apps, sections in [Section] order, each sorted. */
    fun build(apps: List<App>, query: String): List<Item> {
        val shown = apps.distinctBy { it.pkg }.filter { AppSearch.matches(it.label, it.pkg, query) }
        val out = ArrayList<Item>()
        for (section in Section.values()) {
            val rows = shown.filter { sectionOf(it) == section }.sortedWith(order)
            if (rows.isEmpty()) continue
            out += Item.Header(section, rows.size)
            rows.forEach { out += Item.Row(it, section) }
        }
        return out
    }

    /** What the screen shows: spinner, «no apps», «nothing matches», or the list. */
    fun state(loading: Boolean, apps: List<App>, items: List<Item>): State = when {
        loading -> State.LOADING
        apps.isEmpty() -> State.NO_APPS
        items.none { it is Item.Row } -> State.NO_RESULTS
        else -> State.LIST
    }

    /** Copies per package, for the «already cloned» badge. */
    fun copiesByPackage(packages: List<String>): Map<String, Int> = packages.groupingBy { it }.eachCount()
}

/**
 * 0.2.13 «مورد علاقه» (favorites): a starred app — every copy of it counts as a favorite. Stored as
 * package names in the host's settings. Order on the copy lists: pinned copies first in pin order
 * (unchanged, [PinOrder]), then favorite copies in their given order, then the rest; a copy that
 * is both pinned and favorite stays in its pin place (never listed twice).
 */
object Favorites {
    fun toggle(favs: Set<String>, pkg: String): Set<String> = if (pkg in favs) favs - pkg else favs + pkg

    fun <T> order(items: List<T>, pins: Map<String, Long>, favs: Set<String>, key: (T) -> String, pkg: (T) -> String): List<T> {
        val pinnedFirst = PinOrder.order(items, pins, key)
        val pinned = pinnedFirst.filter { key(it) in pins }
        val rest = pinnedFirst.filter { key(it) !in pins }
        return pinned + rest.filter { pkg(it) in favs } + rest.filter { pkg(it) !in favs }
    }

    /** «فقط مورد علاقه»: only the favorite copies (pinned ones included), order kept. */
    fun <T> onlyFavorites(items: List<T>, favs: Set<String>, pkg: (T) -> String): List<T> = items.filter { pkg(it) in favs }

    /** Settings line: package names joined by '\n'; blank / invalid entries dropped. */
    fun encode(favs: Set<String>): String = favs.filter { PackageNames.isValid(it) }.sorted().joinToString("\n")

    fun decode(s: String?): Set<String> =
        s.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() && PackageNames.isValid(it) }.toSet()
}
