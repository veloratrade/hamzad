package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersianDigitsTest {
    @Test fun latinToPersian() = assertEquals("۱۲۳", PersianDigits.toPersian(123))
    @Test fun keepsNonDigits() = assertEquals("بازی ۳", PersianDigits.toPersian("بازی 3"))
    @Test fun persianToLatin() = assertEquals("2026", PersianDigits.toLatin("۲۰۲۶"))
    @Test fun arabicIndicToLatin() = assertEquals("45", PersianDigits.toLatin("٤٥"))
    @Test fun roundTrip() = assertEquals("0123456789", PersianDigits.toLatin(PersianDigits.toPersian("0123456789")))
}

class CountInputTest {
    private fun ok(n: Int) = CountInput.Result.Ok(n)
    private fun err(r: CountInput.Reason) = CountInput.Result.Error(r)

    @Test fun latin() = assertEquals(ok(3), CountInput.parse("3"))
    @Test fun persian() = assertEquals(ok(3), CountInput.parse("۳"))
    @Test fun arabicIndic() = assertEquals(ok(3), CountInput.parse("٣"))
    @Test fun trimsSpaces() = assertEquals(ok(5), CountInput.parse("  ۵ "))
    @Test fun empty() = assertEquals(err(CountInput.Reason.EMPTY), CountInput.parse(""))
    @Test fun nullIsEmpty() = assertEquals(err(CountInput.Reason.EMPTY), CountInput.parse(null))
    @Test fun letters() = assertEquals(err(CountInput.Reason.NOT_A_NUMBER), CountInput.parse("سه"))
    @Test fun negative() = assertEquals(err(CountInput.Reason.NOT_A_NUMBER), CountInput.parse("-2"))
    @Test fun decimal() = assertEquals(err(CountInput.Reason.NOT_A_NUMBER), CountInput.parse("2.5"))
    @Test fun zero() = assertEquals(err(CountInput.Reason.TOO_SMALL), CountInput.parse("0"))
    @Test fun tooLarge() = assertEquals(err(CountInput.Reason.TOO_LARGE), CountInput.parse("11"))
    @Test fun hugeDoesNotOverflow() = assertEquals(err(CountInput.Reason.TOO_LARGE), CountInput.parse("99999999999999"))
    @Test fun maxAllowed() = assertEquals(ok(10), CountInput.parse("۱۰"))
    @Test fun customMax() = assertEquals(err(CountInput.Reason.TOO_LARGE), CountInput.parse("4", max = 3))
    @Test fun messagesArePersian() {
        assertEquals("در هر بار حداکثر ۱۰ نسخه.", CountInput.message(CountInput.Reason.TOO_LARGE))
        assertEquals("تعداد را وارد کنید.", CountInput.message(CountInput.Reason.EMPTY))
    }
    @Test fun stepClamps() {
        assertEquals(1, CountInput.step(1, -1))
        assertEquals(10, CountInput.step(10, +1))
        assertEquals(4, CountInput.step(3, +1))
    }
}

class ClonePlannerTest {
    @Test fun firstCopiesStartAtZero() =
        assertEquals(listOf(0, 1, 2), ClonePlanner.plan(emptySet(), 3).slots)

    @Test fun skipsOccupied() =
        assertEquals(listOf(2, 3), ClonePlanner.plan(setOf(0, 1), 2).slots)

    @Test fun reusesGaps() =
        assertEquals(listOf(1, 3, 5), ClonePlanner.plan(setOf(0, 2, 4), 3).slots)

    @Test fun zeroRequestedIsEmpty() = assertTrue(ClonePlanner.plan(setOf(0), 0).isEmpty)

    @Test fun respectsCeiling() {
        val plan = ClonePlanner.plan(setOf(0, 1, 2), 5, maxPerApp = 4)
        assertEquals(listOf(3), plan.slots)
        assertEquals(4, plan.skipped)
    }

    @Test fun fullAppGetsNothing() {
        val plan = ClonePlanner.plan((0 until 30).toSet(), 2)
        assertTrue(plan.isEmpty)
        assertEquals(2, plan.skipped)
    }

    @Test fun ignoresNegativeSlots() =
        assertEquals(listOf(0), ClonePlanner.plan(setOf(-1), 1).slots)

    @Test(expected = IllegalArgumentException::class)
    fun negativeRequestRejected() { ClonePlanner.plan(emptySet(), -1) }

    @Test fun neverReturnsOccupied() {
        val occupied = setOf(0, 3, 7, 8)
        val plan = ClonePlanner.plan(occupied, 10)
        assertTrue(plan.slots.none { it in occupied })
        assertEquals(10, plan.slots.toSet().size)
    }
}

class CloneNamingTest {
    @Test fun labelUsesPersianNumberFromOne() = assertEquals("کلش ۱", CloneNaming.label("کلش", 0))
    @Test fun labelSlotFour() = assertEquals("PUBG ۵", CloneNaming.label("PUBG", 4))
    @Test fun blankLabelFallsBack() = assertEquals("برنامه ۲", CloneNaming.label("  ", 1))
    @Test fun cloneProperties() {
        val c = Clone("com.supercell.clashofclans", 2, "Clash of Clans")
        assertEquals(3, c.number)
        assertEquals("Clash of Clans ۳", c.displayName)
        assertEquals("clone:com.supercell.clashofclans:2", c.shortcutId)
    }
    @Test fun shortcutLabelFits() {
        val s = CloneNaming.shortcutLabel("A Very Long Game Name Indeed", 11)
        assertTrue(s.length <= 14)
        assertTrue(s.endsWith(" ۱۲"))
    }
    @Test fun shortcutLabelShortUnchanged() = assertEquals("کلش ۲", CloneNaming.shortcutLabel("کلش", 1))
}

class ShortcutIdsTest {
    @Test fun roundTrip() =
        assertEquals("com.game.x" to 7, ShortcutIds.parse(ShortcutIds.of("com.game.x", 7)))
    @Test fun foreignIdIsNull() = assertNull(ShortcutIds.parse("other:com.game.x:1"))
    @Test fun missingSlot() = assertNull(ShortcutIds.parse("clone:com.game.x:"))
    @Test fun badSlot() = assertNull(ShortcutIds.parse("clone:com.game.x:abc"))
    @Test fun negativeSlot() = assertNull(ShortcutIds.parse("clone:com.game.x:-1"))
    @Test fun badPackage() = assertNull(ShortcutIds.parse("clone:../../etc:1"))
    @Test fun nullId() = assertNull(ShortcutIds.parse(null))
}

class PackageNamesTest {
    @Test fun valid() = assertTrue(PackageNames.isValid("com.tencent.ig"))
    @Test fun underscore() = assertTrue(PackageNames.isValid("com.my_game.app2"))
    @Test fun singleSegment() = assertFalse(PackageNames.isValid("android"))
    @Test fun digitStart() = assertFalse(PackageNames.isValid("com.1game"))
    @Test fun empty() = assertFalse(PackageNames.isValid(""))
}

class CloneListTest {
    private val list = listOf(
        Clone("com.b.game", 1, "Bravo"),
        Clone("com.a.game", 2, "alpha"),
        Clone("com.b.game", 0, "Bravo"),
        Clone("com.a.game", 0, "alpha"),
    )

    @Test fun sortsByLabelThenSlot() =
        assertEquals(
            listOf("com.a.game" to 0, "com.a.game" to 2, "com.b.game" to 0, "com.b.game" to 1),
            CloneList.sorted(list).map { it.packageName to it.slot }
        )

    @Test fun slotsOfPackage() = assertEquals(setOf(0, 2), CloneList.slotsOf(list, "com.a.game"))
    @Test fun slotsOfUnknown() = assertTrue(CloneList.slotsOf(list, "com.z").isEmpty())
}

class AppSearchTest {
    @Test fun emptyQueryMatchesAll() = assertTrue(AppSearch.matches("کلش", "com.x.y", "  "))
    @Test fun arabicYehMatchesPersian() = assertTrue(AppSearch.matches("بازی", "com.x.y", "بازي"))
    @Test fun arabicKafMatchesPersian() = assertTrue(AppSearch.matches("کلش", "com.x.y", "كلش"))
    @Test fun caseInsensitive() = assertTrue(AppSearch.matches("PUBG Mobile", "com.tencent.ig", "pubg"))
    @Test fun matchesPackage() = assertTrue(AppSearch.matches("Game", "com.tencent.ig", "tencent"))
    @Test fun zwnjIgnored() = assertTrue(AppSearch.matches("می‌خوانم", "com.x.y", "میخوانم"))
    @Test fun noMatch() = assertFalse(AppSearch.matches("Chess", "com.chess", "poker"))
    @Test fun persianDigitsInQuery() = assertTrue(AppSearch.matches("FIFA 26", "com.ea.fifa", "۲۶"))
    @Test fun hostNotCloneable() = assertFalse(AppSearch.isCloneable("com.velora.multiclone", "com.velora.multiclone"))
    @Test fun hostSubPackageNotCloneable() = assertFalse(AppSearch.isCloneable("com.velora.multiclone.p0", "com.velora.multiclone"))
    @Test fun gameCloneable() = assertTrue(AppSearch.isCloneable("com.supercell.clashroyale", "com.velora.multiclone"))
}

class AddReportTest {
    @Test fun allCreated() {
        val r = AddReport("کلش", listOf(0, 1, 2), emptyMap(), 0)
        assertTrue(r.allOk)
        assertEquals("۳ نسخه از کلش ساخته شد (شماره‌ی ۱، ۲، ۳).", r.message())
    }
    @Test fun partialFailure() {
        val r = AddReport("کلش", listOf(0), mapOf(1 to "no space"), 0)
        assertFalse(r.allOk)
        assertTrue(r.message().contains("۱ نسخه ساخته نشد: no space"))
    }
    @Test fun skippedMentionsCeiling() {
        val r = AddReport("کلش", emptyList(), emptyMap(), 2)
        assertTrue(r.message().contains("حداکثر ۳۰ نسخه"))
    }
    @Test fun nothing() = assertEquals("نسخه‌ای ساخته نشد.", AddReport("x", emptyList(), emptyMap(), 0).message())

    @Test
    fun hiddenCopiesOnDiskAreFoundAndKeptInBackups() {
        val tg0 = Clone("org.telegram.messenger", 0, "Telegram")
        val tg1 = Clone("org.telegram.messenger", 1, "Telegram")
        val wa0 = Clone("com.whatsapp", 0, "WhatsApp")
        val live = listOf(tg0)
        val disk = listOf(tg0, tg1, wa0)
        org.junit.Assert.assertEquals(listOf(tg1, wa0), CloneList.hiddenOnDisk(live, disk))
        org.junit.Assert.assertEquals(emptyList<Clone>(), CloneList.hiddenOnDisk(disk, disk))
        org.junit.Assert.assertEquals(disk.toSet(), CloneList.union(live, disk).toSet())
        org.junit.Assert.assertEquals(3, CloneList.union(live, disk).size)
        // the live entry (with its current name) wins over the disk one
        val renamed = tg0.copy(customName = "کار")
        org.junit.Assert.assertEquals("کار", CloneList.union(listOf(renamed), disk).first { it.slot == 0 && it.packageName == tg0.packageName }.customName)
    }
}
