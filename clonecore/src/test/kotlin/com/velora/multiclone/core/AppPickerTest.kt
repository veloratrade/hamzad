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
        App("org.telegram.messenger", "تلگرام", copies = 2),
        App("com.whatsapp", "WhatsApp", favorite = true, copies = 1),
        App("com.android.settings", "تنظیمات", system = true, favorite = true),
        App("ir.divar", "دیوار"),
        App("com.android.camera2", "دوربین", system = true),
        App("com.king.candy", "Candy Crush", game = true),
        App("ir.divar", "دیوار"),   // duplicate package -> listed once
    )

    private fun rows(items: List<Item>) = items.map {
        when (it) {
            is Item.Header -> "#${it.section}:${it.count}"
            is Item.Row -> it.app.pkg
        }
    }

    @Test fun buildTable() {
        val t: List<Pair<String, List<String>>> = listOf(
            "" to listOf(
                "#FAVORITES:2", "com.android.settings", "com.whatsapp",
                "#APPS:3", "org.telegram.messenger", "ir.divar", "com.king.candy",
                "#SYSTEM:2", "com.android.camera2", "com.android.chrome",
            ),
            "تل" to listOf("#APPS:1", "org.telegram.messenger"),
            "WHATS" to listOf("#FAVORITES:1", "com.whatsapp"),
            "android" to listOf("#FAVORITES:1", "com.android.settings", "#SYSTEM:2", "com.android.camera2", "com.android.chrome"),
            "تنظيمات" to listOf("#FAVORITES:1", "com.android.settings"),   // Arabic ي typed
            "zzz" to emptyList<String>(),
        )
        for ((q, want) in t) assertEquals("query=[$q]", want, rows(AppPicker.build(apps, q)))
    }

    @Test fun sectionTable() {
        val t = listOf(
            App("a.b", "x") to Section.APPS,
            App("a.b", "x", system = true) to Section.SYSTEM,
            App("a.b", "x", favorite = true) to Section.FAVORITES,
            App("a.b", "x", system = true, favorite = true) to Section.FAVORITES,
            App("a.b", "x", game = true, copies = 3) to Section.APPS,
        )
        for ((app, want) in t) assertEquals(app.toString(), want, AppPicker.sectionOf(app))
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
