package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «تغییر نام»: what a typed name becomes, and where it shows. */
class RenameTest {
    @Test fun normalizeTable() {
        val rows = listOf(
            null to null,
            "" to null,                                   // empty = default name
            "   " to null,
            "\n\t " to null,
            "\u200C" to null,                             // only a ZWNJ
            "کار" to "کار",
            "  حساب   کاری  " to "حساب کاری",            // trimmed, spaces collapsed
            "Work\nAccount" to "Work Account",            // no new lines in a label
            "می\u200Cخواهم" to "می\u200Cخواهم",           // ZWNJ inside Persian words is kept
            "a\u0000b\u202Ec" to "abc",                   // control / bidi override dropped
            "x".repeat(60) to "x".repeat(CloneNaming.MAX_NAME),
        )
        for ((input, want) in rows) assertEquals("input=[$input]", want, CloneNaming.normalize(input))
    }

    @Test fun cutNeverSplitsSurrogatePair() {
        val name = "x".repeat(CloneNaming.MAX_NAME - 1) + "😀"
        val n = CloneNaming.normalize(name)!!
        assertEquals("x".repeat(CloneNaming.MAX_NAME - 1), n)
    }

    @Test fun displayNameTable() {
        val rows = listOf(
            Clone("com.hark.android", 0, "Hark") to "Hark ۱",
            Clone("com.hark.android", 1, "Hark", null) to "Hark ۲",
            Clone("com.hark.android", 1, "Hark", "Hark کاری") to "Hark کاری",
            Clone("com.hark.android", 1, "Hark", "   ") to "Hark ۲",
        )
        for ((c, want) in rows) assertEquals(c.toString(), want, c.displayName)
    }

    @Test fun shortcutLabelUsesNameWithoutNumber() {
        assertEquals("کار", Clone("a.b", 3, "App", "کار").shortcutLabel)
        assertEquals("App ۴", Clone("a.b", 3, "App").shortcutLabel)
        val long = Clone("a.b", 0, "App", "A very long custom name").shortcutLabel
        assertTrue(long, long.length <= 14 && long.endsWith("…"))
    }

    @Test fun defaultLabelIgnoresCustom() {
        assertEquals("App ۱", CloneNaming.defaultLabel("App", 0))
        assertEquals("App ۱", CloneNaming.label("App", 0, null))
        assertNull(Clone("a.b", 0, "App").customName)
    }

    @Test fun shortcutIdDoesNotDependOnName() {
        assertEquals(Clone("a.b", 2, "App").shortcutId, Clone("a.b", 2, "App", "X").shortcutId)
    }
}

class SizesTest {
    @Test fun sizeTable() {
        val mb = 1024L * 1024L
        val rows = listOf(
            -1L to "نامشخص",
            0L to "کمتر از ۱ مگابایت",
            (mb - 1) to "کمتر از ۱ مگابایت",
            mb to "۱ مگابایت",
            240 * mb to "۲۴۰ مگابایت",
            (240 * mb + mb / 2) to "۲۴۱ مگابایت",
            1024 * mb to "۱ گیگابایت",
            (1024 * mb * 12) / 10 to "۱٫۲ گیگابایت",
        )
        for ((b, want) in rows) assertEquals("$b", want, Sizes.persian(b))
    }
}
