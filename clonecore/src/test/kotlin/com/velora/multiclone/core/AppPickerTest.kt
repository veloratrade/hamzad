package com.velora.multiclone.core

import com.velora.multiclone.core.AppPicker.App
import com.velora.multiclone.core.AppPicker.Item
import com.velora.multiclone.core.AppPicker.Section
import com.velora.multiclone.core.AppPicker.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.13 app picker + favorites, table-driven. */
class AppPickerTest {
    private fun sign(x: Int) = Integer.signum(x)

    @Test fun labelOrderTable() {
        val t = listOf(
            // a, b, expected sign of compare(a, b)
            Triple("آپارات", "بازار", -1),
            Triple("بازار", "پیام‌رسان", -1),      // ب before پ (Unicode would put پ after ی)
            Triple("پیام", "تلگرام", -1),
            Triple("چت", "حساب", -1),              // چ after ج, before ح
            Triple("ژورنال", "سروش", -1),          // ژ after ز
            Triple("کتاب", "گالری", -1),           // ک before گ
            Triple("گالری", "لغت", -1),
            Triple("يادداشت", "یادداشت", 0),       // Arabic ي = Persian ی
            Triple("كتاب", "کتاب", 0),             // Arabic ك = Persian ک
            Triple("نیم‌فاصله", "نیمفاصله", 0),     // ZWNJ ignored
            Triple("Chrome", "chrome", 0),           // case ignored
            Triple("2048", "Amazon", -1),            // digits first
            Triple("۲۰۴۸", "2048", 0),               // Persian digits = Latin digits
            Triple("Zoom", "آپارات", 1),             // Persian before Latin
            Triple("Maps", "Messages", -1),
            Triple("Play", "Play Store", -1),        // prefix first
            Triple("", "a", -1),
        )
        for ((a, b, want) in t) {
            assertEquals("$a ? $b", want, sign(AppPicker.compareLabels(a, b)))
            assertEquals("$b ? $a", -want, sign(AppPicker.compareLabels(b, a)))
        }
    }

    private val apps = listOf(
        App("com.android.chrome", "Chrome", system = true),
        App("org.telegram.messenger", "تلگرام", copies = 2, kind = AppPicker.Kind.MESSENGER),
        App("com.whatsapp", "WhatsApp", favorite = true, copies = 1, kind = AppPicker.Kind.MESSENGER),
        App("com.android.settings", "تنظیمات", system = true, favorite = true),
        App("ir.divar", "دیوار"),
        App("com.android.camera2", "دوربین", system = true),
        App("com.king.candy", "Candy Crush", game = true),
        App("com.instagram.android", "اینستاگرام", kind = AppPicker.Kind.SOCIAL),
        App("ir.divar", "دیوار"),   // duplicate package -> listed once
    )

    private fun rows(items: List<Item>) = items.map {
        when (it) {
            is Item.Header -> "#${it.section}:${it.count}"
            is Item.Row -> it.app.pkg
        }
    }

    @Test fun buildTable() {
        // query, chip, expected rows
        val t: List<Triple<String, AppPicker.Chip, List<String>>> = listOf(
            Triple("", AppPicker.Chip.ALL, listOf(
                "#FAVORITES:2", "com.android.settings", "com.whatsapp",
                // phone apps by name, then system apps by name
                "#ALL:6", "com.instagram.android", "org.telegram.messenger", "ir.divar", "com.king.candy",
                "com.android.camera2", "com.android.chrome",
            )),
            Triple("تل", AppPicker.Chip.ALL, listOf("#ALL:1", "org.telegram.messenger")),
            Triple("WHATS", AppPicker.Chip.ALL, listOf("#FAVORITES:1", "com.whatsapp")),
            // the package is not shown any more but still found
            Triple("android", AppPicker.Chip.ALL, listOf("#FAVORITES:1", "com.android.settings", "#ALL:3", "com.instagram.android", "com.android.camera2", "com.android.chrome")),
            Triple("تنظيمات", AppPicker.Chip.ALL, listOf("#FAVORITES:1", "com.android.settings")),   // Arabic ي typed
            Triple("zzz", AppPicker.Chip.ALL, emptyList()),
            Triple("", AppPicker.Chip.MESSENGER, listOf("#FAVORITES:1", "com.whatsapp", "#ALL:1", "org.telegram.messenger")),
            Triple("", AppPicker.Chip.SOCIAL, listOf("#ALL:1", "com.instagram.android")),
            Triple("", AppPicker.Chip.SYSTEM, listOf("#FAVORITES:1", "com.android.settings", "#ALL:2", "com.android.camera2", "com.android.chrome")),
            Triple("chr", AppPicker.Chip.SYSTEM, listOf("#ALL:1", "com.android.chrome")),
            Triple("chr", AppPicker.Chip.MESSENGER, emptyList()),
        )
        for ((q, chip, want) in t) assertEquals("query=[$q] chip=$chip", want, rows(AppPicker.build(apps, q, chip)))
    }

    @Test fun sectionTable() {
        val t = listOf(
            App("a.b", "x") to Section.ALL,
            App("a.b", "x", system = true) to Section.ALL,
            App("a.b", "x", favorite = true) to Section.FAVORITES,
            App("a.b", "x", system = true, favorite = true) to Section.FAVORITES,
            App("a.b", "x", game = true, copies = 3) to Section.ALL,
        )
        for ((app, want) in t) assertEquals(app.toString(), want, AppPicker.sectionOf(app))
    }

    @Test fun categoryTable() {
        val social = AppPicker.ANDROID_CATEGORY_SOCIAL
        val t = listOf(
            // package, ApplicationInfo.category, expected kind
            Triple("org.telegram.messenger", -1, AppPicker.Kind.MESSENGER),
            Triple("org.telegram.messenger", social, AppPicker.Kind.MESSENGER),   // messenger wins over "social"
            Triple("com.whatsapp.w4b", -1, AppPicker.Kind.MESSENGER),
            Triple("ir.nasim", -1, AppPicker.Kind.MESSENGER),                     // Bale
            Triple("ir.eitaa.messenger", 7, AppPicker.Kind.MESSENGER),
            Triple("com.whatsappx", -1, AppPicker.Kind.UNKNOWN),                  // prefix must end at a dot
            Triple("com.instagram.android", -1, AppPicker.Kind.SOCIAL),
            Triple("com.example.forum", social, AppPicker.Kind.SOCIAL),           // Android's own category
            Triple("com.example.maps", 6, AppPicker.Kind.UNKNOWN),
            Triple("ir.divar", -1, AppPicker.Kind.UNKNOWN),
        )
        for ((pkg, cat, want) in t) assertEquals("$pkg/$cat", want, AppPicker.categoryOf(pkg, cat))
    }

    @Test fun chipTable() {
        val m = App("a.m", "m", kind = AppPicker.Kind.MESSENGER)
        val s = App("a.s", "s", kind = AppPicker.Kind.SOCIAL)
        val u = App("a.u", "u")
        val sys = App("a.y", "y", system = true)
        val sysM = App("a.z", "z", system = true, kind = AppPicker.Kind.MESSENGER)
        val t = listOf(
            // app, chip, listed?
            Triple(u, AppPicker.Chip.ALL, true),
            Triple(u, AppPicker.Chip.MESSENGER, false),   // unknown kind: only under «همه»
            Triple(u, AppPicker.Chip.SOCIAL, false),
            Triple(u, AppPicker.Chip.SYSTEM, false),
            Triple(m, AppPicker.Chip.MESSENGER, true),
            Triple(m, AppPicker.Chip.SOCIAL, false),
            Triple(s, AppPicker.Chip.SOCIAL, true),
            Triple(s, AppPicker.Chip.MESSENGER, false),
            Triple(sys, AppPicker.Chip.SYSTEM, true),
            Triple(sys, AppPicker.Chip.ALL, true),
            Triple(sysM, AppPicker.Chip.SYSTEM, true),
            Triple(sysM, AppPicker.Chip.MESSENGER, true),
        )
        for ((app, chip, want) in t) assertEquals("${app.pkg}/$chip", want, AppPicker.matchesChip(app, chip))
    }

    @Test fun statusTable() {
        val t = listOf(0 to AppPicker.Status.READY, 1 to AppPicker.Status.HAS_COPY, 5 to AppPicker.Status.HAS_COPY)
        for ((n, want) in t) assertEquals("copies=$n", want, AppPicker.status(App("a.b", "x", copies = n)))
    }

    @Test fun layoutTable() {
        val L = AppPicker.LayoutMode.LIST; val G = AppPicker.LayoutMode.GRID
        // width dp, font scale, grid columns
        val cols = listOf(
            Triple(320, 1f, 3), Triple(360, 1f, 3), Triple(399, 1f, 3), Triple(411, 1f, 4),
            Triple(600, 1f, 4), Triple(411, 1.15f, 4), Triple(411, 1.3f, 3), Triple(411, 2f, 3),
        )
        for ((w, f, want) in cols) {
            assertEquals("w=$w f=$f", want, AppPicker.gridColumns(w, f))
            assertEquals(want, AppPicker.columnsFor(G, w, f))
            assertEquals(1, AppPicker.columnsFor(L, w, f))
        }
        val header = Item.Header(Section.ALL, 3)
        val row = Item.Row(App("a.b", "x"), Section.ALL)
        val spans = listOf(
            Triple(header, L, 1), Triple(row, L, 1), Triple(header, G, 4), Triple(row, G, 1),
        )
        for ((item, mode, want) in spans) assertEquals("$item/$mode", want, AppPicker.spanOf(item, mode, if (mode == G) 4 else 1))
        val saved = listOf(null to L, "" to L, "list" to L, "grid" to G, " GRID " to G, "tiles" to L)
        for ((s, want) in saved) assertEquals("[$s]", want, AppPicker.decodeLayout(s))
        for (m in AppPicker.LayoutMode.values()) assertEquals(m, AppPicker.decodeLayout(AppPicker.encodeLayout(m)))
        assertEquals(G, AppPicker.toggle(L)); assertEquals(L, AppPicker.toggle(G))
    }

    @Test fun stateTable() {
        val some = AppPicker.build(apps, "")
        val t: List<Pair<Triple<Boolean, List<App>, List<Item>>, State>> = listOf(
            Triple(true, apps, some) to State.LOADING,
            Triple(true, emptyList<App>(), emptyList<Item>()) to State.LOADING,
            Triple(false, emptyList<App>(), emptyList<Item>()) to State.NO_APPS,
            Triple(false, apps, emptyList<Item>()) to State.NO_RESULTS,
            Triple(false, apps, some) to State.LIST,
        )
        for ((input, want) in t) assertEquals(want, AppPicker.state(input.first, input.second, input.third))
    }

    @Test fun loadingWhileEngineStartsTable() {
        val some = AppPicker.build(apps, "")
        val none = emptyList<App>()
        val noItems = emptyList<Item>()
        val W = AppPicker.EngineWait.WAITING; val R = AppPicker.EngineWait.READY; val X = AppPicker.EngineWait.GAVE_UP
        data class Row(val loading: Boolean, val engine: AppPicker.EngineWait, val apps: List<App>, val items: List<Item>, val want: State)
        val t = listOf(
            Row(true, W, none, noItems, State.LOADING),
            Row(true, R, none, noItems, State.LOADING),
            Row(true, X, apps, some, State.LOADING),
            // the update case: nothing read yet, engine restarting -> loading, never «no apps»
            Row(false, W, none, noItems, State.LOADING),
            Row(false, R, none, noItems, State.NO_APPS),
            Row(false, X, none, noItems, State.NO_APPS),
            // apps read: shown even while the engine starts
            Row(false, W, apps, some, State.LIST),
            Row(false, W, apps, noItems, State.NO_RESULTS),
            Row(false, R, apps, some, State.LIST),
        )
        for (r in t) assertEquals(r.toString(), r.want, AppPicker.state(r.loading, r.engine, r.apps, r.items))
    }

    @Test fun retryTable() {
        // attempt, apps found, expected delay
        val t = listOf(
            Triple(1, 0, 1000L), Triple(2, 0, 2000L), Triple(3, 0, 4000L), Triple(4, 0, null),
            Triple(1, 5, null), Triple(3, 1, null), Triple(0, 0, null),
        )
        for ((attempt, found, want) in t) assertEquals("$attempt/$found", want, AppPicker.retryDelayMs(attempt, found))
        val reload = listOf(Triple(0, false, true), Triple(0, true, false), Triple(3, false, false), Triple(3, true, false))
        for ((found, loading, want) in reload) assertEquals("$found/$loading", want, AppPicker.reloadOnEngineReady(found, loading))
        val engine = listOf(
            Triple(1, true, AppPicker.EngineWait.READY), Triple(3, true, AppPicker.EngineWait.READY),
            Triple(1, false, AppPicker.EngineWait.WAITING), Triple(2, false, AppPicker.EngineWait.WAITING),
            Triple(3, false, AppPicker.EngineWait.GAVE_UP),
        )
        for ((attempt, ok, want) in engine) assertEquals("$attempt/$ok", want, AppPicker.engineAfter(attempt, ok))
    }

    @Test fun copiesByPackage() {
        assertEquals(mapOf("a.b" to 2, "c.d" to 1), AppPicker.copiesByPackage(listOf("a.b", "c.d", "a.b")))
        assertTrue(AppPicker.copiesByPackage(emptyList()).isEmpty())
    }

    // ---- favorites

    private data class C(val pkg: String, val slot: Int) { val key get() = "$pkg#$slot" }

    @Test fun favoriteOrderTable() {
        val a0 = C("a.a", 0); val a1 = C("a.a", 1); val b0 = C("b.b", 0); val c0 = C("c.c", 0); val d0 = C("d.d", 0)
        val items = listOf(a0, a1, b0, c0, d0)
        val t: List<Triple<Map<String, Long>, Set<String>, List<C>>> = listOf(
            // pins (key -> seq), favorite packages, expected order
            Triple(emptyMap<String, Long>(), emptySet<String>(), listOf(a0, a1, b0, c0, d0)),
            Triple(emptyMap<String, Long>(), setOf("c.c"), listOf(c0, a0, a1, b0, d0)),
            Triple(emptyMap<String, Long>(), setOf("d.d", "b.b"), listOf(b0, d0, a0, a1, c0)),
            Triple(mapOf(d0.key to 1L), setOf("c.c"), listOf(d0, c0, a0, a1, b0)),
            // pinned + favorite: stays in its pin place, listed once
            Triple(mapOf(c0.key to 2L, b0.key to 1L), setOf("c.c", "a.a"), listOf(b0, c0, a0, a1, d0)),
            Triple(mapOf(a1.key to 1L), setOf("a.a"), listOf(a1, a0, b0, c0, d0)),
        )
        for ((pins, favs, want) in t) {
            val got = Favorites.order(items, pins, favs, { it.key }, { it.pkg })
            assertEquals("pins=$pins favs=$favs", want, got)
            assertEquals(items.size, got.toSet().size)
        }
    }

    @Test fun onlyFavoritesTable() {
        val items = listOf(C("a.a", 0), C("b.b", 0), C("a.a", 1))
        val t: List<Pair<Set<String>, List<C>>> = listOf(
            emptySet<String>() to emptyList<C>(),
            setOf("a.a") to listOf(C("a.a", 0), C("a.a", 1)),
            setOf("b.b", "x.y") to listOf(C("b.b", 0)),
        )
        for ((favs, want) in t) assertEquals(want, Favorites.onlyFavorites(items, favs) { it.pkg })
    }

    @Test fun toggleAndStorageTable() {
        assertEquals(setOf("a.b"), Favorites.toggle(emptySet(), "a.b"))
        assertEquals(emptySet<String>(), Favorites.toggle(setOf("a.b"), "a.b"))
        assertEquals(setOf("a.b", "c.d"), Favorites.toggle(setOf("c.d"), "a.b"))
        val t: List<Pair<String?, Set<String>>> = listOf(
            null to emptySet<String>(),
            "" to emptySet<String>(),
            "a.b" to setOf("a.b"),
            "a.b\n\n c.d \nnot a package\n1.2" to setOf("a.b", "c.d"),
        )
        for ((s, want) in t) assertEquals("[$s]", want, Favorites.decode(s))
        val favs = setOf("org.telegram.messenger", "com.whatsapp")
        assertEquals(favs, Favorites.decode(Favorites.encode(favs)))
        assertEquals("com.whatsapp\norg.telegram.messenger", Favorites.encode(favs + "bad"))
    }
}
