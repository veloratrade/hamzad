package com.velora.multiclone.core

/**
 * App picker («انتخاب برنامه»), the pure part: which apps are listed, in which sections and
 * order, which filter chip shows them, how the list / grid lays out, and what the screen shows
 * when there is nothing to list. The screen (PickAppActivity) only draws [build]'s items.
 *
 * 0.2.14 (owner, mockup A «فهرست طلایی شیشه‌ای»):
 *  • Two sections: «★ مورد علاقه» (apps the user starred) then «همه‌ی برنامه‌ها» — a section only
 *    when it has apps. Inside «همه‌ی برنامه‌ها» the phone's own apps come before the
 *    preinstalled (system) ones; each group sorted by name with [compareLabels].
 *  • Filter chips همه / پیام‌رسان / شبکه اجتماعی / سیستمی ([Chip], [categoryOf]): an app whose
 *    kind is unknown is listed under «همه» only.
 *  • The search box filters by name (and, invisibly, by package) ([AppSearch.matches]).
 *  • [LayoutMode]: rows (list) or tiles (grid, [gridColumns] columns); same sections either way.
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
        /** Kind for the filter chips ([categoryOf]). */
        val kind: Kind = Kind.UNKNOWN,
    )

    enum class Section { FAVORITES, ALL }

    /** What an app is, for the chips. UNKNOWN = only under «همه». */
    enum class Kind { MESSENGER, SOCIAL, UNKNOWN }

    /** Filter chips, in screen order. */
    enum class Chip { ALL, MESSENGER, SOCIAL, SYSTEM }

    enum class LayoutMode { LIST, GRID }

    sealed class Item {
        data class Header(val section: Section, val count: Int) : Item()
        data class Row(val app: App, val section: Section) : Item()
    }

    enum class State { LOADING, NO_APPS, NO_RESULTS, LIST }

    /** Line under an app's name. */
    enum class Status { READY, HAS_COPY }

    /** Android's ApplicationInfo.CATEGORY_SOCIAL (API 26+). */
    const val ANDROID_CATEGORY_SOCIAL = 4

    /**
     * Messengers. Android has no "messaging" app category, so known chat apps are named here
     * (package prefix match: a package or its sub-packages).
     */
    val MESSENGERS: List<String> = listOf(
        "org.telegram.messenger", "org.telegram.plus", "org.thunderdog.challegram",
        "com.whatsapp", "com.whatsapp.w4b", "ir.nasim", "ir.eitaa.messenger", "ir.resaneh1.iptv",
        "mobi.mmdt.ott", "mobi.mmdt.ottplus", "org.thoughtcrime.securesms",
        "com.viber.voip", "com.facebook.orca", "com.google.android.apps.messaging", "com.skype.raider",
        "jp.naver.line.android", "com.tencent.mm", "com.imo.android.imoim", "com.discord",
        "com.samsung.android.messaging", "com.android.messaging", "com.microsoft.teams", "com.Slack",
        "im.vector.app", "com.wire", "ch.threema.app", "com.kakao.talk",
    )

    /** Social networks that do not always declare Android's social category. */
    val SOCIAL: List<String> = listOf(
        "com.instagram.android", "com.instagram.barcelona", "com.instagram.lite", "com.facebook.katana",
        "com.facebook.lite", "com.twitter.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.snapchat.android", "com.linkedin.android", "com.pinterest", "com.reddit.frontpage",
        "com.tumblr", "org.joinmastodon.android", "xyz.blueskyweb.app",
    )

    private fun inList(pkg: String, list: List<String>) = list.any { pkg == it || pkg.startsWith("$it.") }

    /**
     * Kind of an app: a known messenger first (many messengers declare "social"), then Android's
     * own category (social) or a known social network; otherwise UNKNOWN.
     * [androidCategory] = ApplicationInfo.category (-1 = undefined / not available).
     */
    fun categoryOf(pkg: String, androidCategory: Int): Kind = when {
        inList(pkg, MESSENGERS) -> Kind.MESSENGER
        androidCategory == ANDROID_CATEGORY_SOCIAL || inList(pkg, SOCIAL) -> Kind.SOCIAL
        else -> Kind.UNKNOWN
    }

    fun matchesChip(app: App, chip: Chip): Boolean = when (chip) {
        Chip.ALL -> true
        Chip.MESSENGER -> app.kind == Kind.MESSENGER
        Chip.SOCIAL -> app.kind == Kind.SOCIAL
        Chip.SYSTEM -> app.system
    }

    fun status(app: App): Status = if (app.copies > 0) Status.HAS_COPY else Status.READY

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

    private val byName: Comparator<App> = Comparator<App> { a, b -> compareLabels(a.label, b.label) }
        .thenBy { it.pkg }

    /** Phone apps first, then system apps; by name inside each. */
    private val order: Comparator<App> = compareBy<App> { it.system }.then(byName)

    fun sectionOf(app: App): Section = if (app.favorite) Section.FAVORITES else Section.ALL

    /** The picker's rows for [query] and [chip]: headers + apps, sections in [Section] order. */
    fun build(apps: List<App>, query: String, chip: Chip = Chip.ALL): List<Item> {
        val shown = apps.distinctBy { it.pkg }.filter { matchesChip(it, chip) && AppSearch.matches(it.label, it.pkg, query) }
        val out = ArrayList<Item>()
        for (section in Section.values()) {
            val rows = shown.filter { sectionOf(it) == section }
                .sortedWith(if (section == Section.FAVORITES) byName else order)
            if (rows.isEmpty()) continue
            out += Item.Header(section, rows.size)
            rows.forEach { out += Item.Row(it, section) }
        }
        return out
    }

    /** What the screen shows: skeleton, «no apps», «nothing matches», or the list. */
    fun state(loading: Boolean, apps: List<App>, items: List<Item>): State = when {
        loading -> State.LOADING
        apps.isEmpty() -> State.NO_APPS
        items.none { it is Item.Row } -> State.NO_RESULTS
        else -> State.LIST
    }

    // ---------------------------------------------------------------- 0.2.20 loading

    /**
     * The engine as the picker sees it: WAITING until its first answer (the copy-count read),
     * READY once it answered, GAVE_UP when it did not answer after its retries.
     */
    enum class EngineWait { WAITING, READY, GAVE_UP }

    /**
     * 0.2.20 (owner's Samsung, right after an update over the previous version: the list was
     * briefly empty while the engine was restarting): while the phone's apps are being read, or
     * none were found yet and the engine has not answered, the screen shows «در حال بارگذاری
     * برنامه‌ها…» and skeleton rows, never «برنامه‌ای پیدا نشد». Apps already read are shown even
     * while the engine is still starting.
     */
    fun state(loading: Boolean, engine: EngineWait, apps: List<App>, items: List<Item>): State =
        if (!loading && apps.isEmpty() && engine == EngineWait.WAITING) State.LOADING else state(loading, apps, items)

    /** Reads of the phone's apps tried again after one that found none (or failed). */
    const val MAX_LOAD_RETRIES = 3

    /**
     * Delay before reading the apps again after read number [attempt] (1 = the first) found
     * [found] apps: 1 s, 2 s, 4 s while nothing was found; null = keep the result.
     */
    fun retryDelayMs(attempt: Int, found: Int): Long? =
        if (found > 0 || attempt < 1 || attempt > MAX_LOAD_RETRIES) null else 1000L shl (attempt - 1)

    /** When the engine answers: read the apps again if none were found and no read is running. */
    fun reloadOnEngineReady(appsFound: Int, loading: Boolean): Boolean = appsFound == 0 && !loading

    /** Copy-count reads tried again when the engine did not answer, before [EngineWait.GAVE_UP]. */
    const val MAX_ENGINE_RETRIES = 2

    /** Engine state after copy-count read number [attempt] (1 = the first) [ok] or failed. */
    fun engineAfter(attempt: Int, ok: Boolean): EngineWait = when {
        ok -> EngineWait.READY
        attempt <= MAX_ENGINE_RETRIES -> EngineWait.WAITING
        else -> EngineWait.GAVE_UP
    }

    /** Copies per package, for the «already cloned» badge. */
    fun copiesByPackage(packages: List<String>): Map<String, Int> = packages.groupingBy { it }.eachCount()

    /** Grid columns for a screen [widthDp] wide at [fontScale]: 3 or 4 (3 with large text). */
    fun gridColumns(widthDp: Int, fontScale: Float = 1f): Int {
        val byWidth = if (widthDp >= 400) 4 else 3
        return if (fontScale >= 1.3f) 3 else byWidth
    }

    /** Span of [item] in a grid of [columns] (list mode: always 1 column). */
    fun spanOf(item: Item, mode: LayoutMode, columns: Int): Int =
        if (mode == LayoutMode.LIST) 1 else if (item is Item.Header) columns else 1

    fun columnsFor(mode: LayoutMode, widthDp: Int, fontScale: Float): Int =
        if (mode == LayoutMode.LIST) 1 else gridColumns(widthDp, fontScale)

    /** Saved layout choice ("list" / "grid"); anything else = list. */
    fun encodeLayout(mode: LayoutMode): String = mode.name.lowercase()

    fun decodeLayout(s: String?): LayoutMode = if (s?.trim()?.lowercase() == "grid") LayoutMode.GRID else LayoutMode.LIST

    fun toggle(mode: LayoutMode): LayoutMode = if (mode == LayoutMode.LIST) LayoutMode.GRID else LayoutMode.LIST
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
