package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clone switching phase 1: default names, badge, stable colors, top-4 shortcut ranking. */
class CloneIdentityTest {
    @Test fun defaultNamesAndBadge() {
        assertEquals("واتساپ ۱", CloneIdentity.defaultName("واتساپ", 0))
        assertEquals("واتساپ ۲", CloneIdentity.defaultName("واتساپ", 1))
        assertEquals("برنامه ۳", CloneIdentity.defaultName("  ", 2))
        assertEquals("۱۲", CloneIdentity.badgeText(11))
        assertEquals("com.whatsapp@1", CloneIdentity.key("com.whatsapp", 1))
        // the display name is the custom one when given, else the default
        assertEquals("واتساپ ۲", Clone("com.whatsapp", 1, "واتساپ").displayName)
        assertEquals("کاری", Clone("com.whatsapp", 1, "واتساپ", "کاری").displayName)
    }

    @Test fun firstCopiesWalkThePalette() {
        val m = CloneIdentity.assign(emptyMap(), listOf("com.whatsapp" to 0, "com.whatsapp" to 1, "com.whatsapp" to 2))
        assertEquals(CloneIdentity.PALETTE[0], m["com.whatsapp@0"])
        assertEquals(CloneIdentity.PALETTE[1], m["com.whatsapp@1"])
        assertEquals(CloneIdentity.PALETTE[2], m["com.whatsapp@2"])
    }

    @Test fun assignmentIsStable() {
        val copies = listOf("com.whatsapp" to 0, "com.whatsapp" to 1, "org.telegram.messenger" to 1)
        val first = CloneIdentity.assign(emptyMap(), copies)
        // same inputs, any order: same result
        assertEquals(first, CloneIdentity.assign(emptyMap(), copies.reversed()))
        // re-running on the stored map changes nothing
        assertEquals(first, CloneIdentity.assign(first, copies))
        // a new copy never moves the existing ones
        val more = CloneIdentity.assign(first, copies + ("com.whatsapp" to 5))
        for ((k, v) in first) assertEquals(k, v, more[k])
        // a user-picked color is kept as is
        val custom = first + ("com.whatsapp@1" to CloneIdentity.PALETTE[6])
        assertEquals(CloneIdentity.PALETTE[6], CloneIdentity.assign(custom, copies)["com.whatsapp@1"])
    }

    @Test fun copiesOfOneAppGetDifferentColors() {
        // slot 0 already took teal (user choice); a new slot 1 (prefers teal) must not share it
        val m = CloneIdentity.assign(mapOf("com.whatsapp@0" to CloneIdentity.PALETTE[1]), listOf("com.whatsapp" to 0, "com.whatsapp" to 1))
        assertNotEquals(m["com.whatsapp@0"], m["com.whatsapp@1"])
        // as long as the palette has room, all copies of one app differ
        val many = CloneIdentity.assign(emptyMap(), (0 until CloneIdentity.PALETTE.size).map { "a.b" to it * 3 })
        assertEquals(CloneIdentity.PALETTE.size, many.values.toSet().size)
        assertTrue(many.values.all { CloneIdentity.isPaletteColor(it) })
    }

    @Test fun otherAppsDoNotInfluence() {
        val a = CloneIdentity.assign(emptyMap(), listOf("com.whatsapp" to 1))
        val b = CloneIdentity.assign(mapOf("org.telegram.messenger@3" to CloneIdentity.PALETTE[1]), listOf("com.whatsapp" to 1))
        assertEquals(a["com.whatsapp@1"], b["com.whatsapp@1"])
    }

    @Test fun topFourByUsage() {
        val u = listOf(
            ShortcutRanking.Usage("a@0", 3, 100),
            ShortcutRanking.Usage("b@0", 10, 50),
            ShortcutRanking.Usage("c@1", 3, 200),   // same count as a@0, more recent
            ShortcutRanking.Usage("d@0", 0, 999),   // never opened: no shortcut
            ShortcutRanking.Usage("e@2", 1, 10),
            ShortcutRanking.Usage("f@0", 7, 1),
        )
        assertEquals(listOf("b@0", "f@0", "c@1", "a@0"), ShortcutRanking.top(u))
        assertEquals(listOf("b@0", "f@0"), ShortcutRanking.top(u, 2))
        assertEquals(4, ShortcutRanking.top(u, 10).size) // never more than 4
        assertEquals(emptyList<String>(), ShortcutRanking.top(listOf(ShortcutRanking.Usage("x@0", 0, 1))))
        // ties on count and time: by key, independent of input order
        val t = listOf(ShortcutRanking.Usage("z@0", 2, 5), ShortcutRanking.Usage("y@0", 2, 5))
        assertEquals(ShortcutRanking.top(t), ShortcutRanking.top(t.reversed()))
        assertEquals(listOf("y@0", "z@0"), ShortcutRanking.top(t))
    }
}
