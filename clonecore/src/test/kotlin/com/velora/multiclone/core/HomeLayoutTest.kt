package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.23 «مدیریت کلون‌ها»: order and folders of the home grid ([HomeLayouts]). */
class HomeLayoutTest {
    private val a = "com.whatsapp@0"
    private val b = "com.whatsapp@1"
    private val c = "org.telegram.messenger@0"
    private val d = "com.instagram.android@2"
    private val e = "com.game.x@5"
    private val live = listOf(a, b, c, d, e)

    private fun ids(l: HomeLayout, live: List<String> = this.live) = HomeLayouts.resolve(l, live).map { it.id }
    private fun f(id: String) = HomeLayouts.folderRef(id)

    // ---- ordering ----

    @Test fun neverArrangedKeepsTheDefaultOrder() {
        assertEquals(live, ids(HomeLayouts.EMPTY))
        assertTrue(HomeLayouts.EMPTY.isEmpty)
    }

    @Test fun dragReordersAndUnknownCopiesComeAfter() {
        val l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(c, a, b, d, e))
        assertEquals(listOf(c, a, b, d, e), ids(l))
        // a new copy (not arranged yet) comes after the arranged ones
        val more = live + "com.new.app@0"
        assertEquals(listOf(c, a, b, d, e, "com.new.app@0"), ids(l, more))
    }

    @Test fun dragToTheEndAndBackToTheStart() {
        var l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(b, c, d, e, a))
        assertEquals(listOf(b, c, d, e, a), ids(l))
        l = HomeLayouts.reorder(l, live, listOf(a, b, c, d, e))
        assertEquals(live, ids(l))
    }

    @Test fun reorderKeepsCopiesNotListedNowInPlace() {
        val l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(e, d, c, b, a))
        // b is not listed right now (engine busy): drag among the rest
        val shownNow = listOf(a, c, d, e)
        assertEquals(listOf(e, d, c, a), ids(l, shownNow))
        val l2 = HomeLayouts.reorder(l, shownNow, listOf(a, e, d, c))
        assertEquals(listOf(a, e, d, c), ids(l2, shownNow))
        // b comes back where it was (4th place of 5), not at the end
        assertEquals(listOf(a, e, d, b, c), ids(l2))
    }

    @Test fun reorderThatIsNotAPermutationChangesNothing() {
        val l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(c, a, b, d, e))
        assertSame(l, HomeLayouts.reorder(l, live, listOf(a, b)))
        assertSame(l, HomeLayouts.reorder(l, live, listOf(a, a, b, c, d)))
        assertSame(l, HomeLayouts.reorder(l, live, listOf(a, b, c, d, "x@1")))
    }

    @Test fun pinOnAnArrangedGridMovesToTheFrontAfterEarlierPins() {
        val l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(c, a, b, d, e))
        val pinned = setOf(c)
        val l2 = HomeLayouts.bringToFront(l, live, d) { it in pinned }
        assertEquals(listOf(c, d, a, b, e), ids(l2))
        // a copy made after the grid was arranged (not in the layout yet) also comes to the front
        val n = "com.new.app@0"
        val l3 = HomeLayouts.bringToFront(l2, emptyList(), n) { it in pinned || it == d }
        assertEquals(listOf(c, d, n, a, b, e), ids(l3, live + n))
        // a copy in a folder stays in its folder
        val (l4, _) = HomeLayouts.drop(l3, live + n, a, b)
        assertSame(l4, HomeLayouts.bringToFront(l4, live + n, a) { false })
        // never arranged: unchanged (default order already puts pins first)
        assertSame(HomeLayouts.EMPTY, HomeLayouts.bringToFront(HomeLayouts.EMPTY, live, d) { false })
    }

    // ---- folders ----

    @Test fun dropOnACopyMakesAFolderInItsPlace() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, dragKey = d, targetId = b)
        assertNotNull(id)
        assertEquals(listOf(a, f(id!!), c, e), ids(l))
        val folder = l.folder(id)!!
        assertEquals(listOf(b, d), folder.members)
        assertEquals("پوشهٔ ۱", folder.name)
        val item = HomeLayouts.resolve(l, live)[1] as HomeItem.Folder
        assertEquals(listOf(b, d), item.members)
    }

    @Test fun dropOnAFolderAddsToIt() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val (l2, id2) = HomeLayouts.drop(l, live, e, f(id!!))
        assertEquals(id, id2)
        assertEquals(listOf(b, d, e), l2.folder(id)!!.members)
        assertEquals(listOf(a, f(id), c), ids(l2))
    }

    @Test fun impossibleDropsChangeNothing() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        assertNull(HomeLayouts.drop(l, live, a, a).second)
        assertNull(HomeLayouts.drop(l, live, f(id!!), a).second) // a folder is not dropped into anything
        assertNull(HomeLayouts.drop(l, live, a, "folder:nope").second)
        assertNull(HomeLayouts.drop(l, live, a, "nothing").second)
    }

    @Test fun newFolderFromTheMenuStaysInTheCopysPlace() {
        val (l, id) = HomeLayouts.newFolder(HomeLayouts.EMPTY, live, c, "  کار \n  ")
        assertEquals(listOf(a, b, f(id!!), d, e), ids(l))
        assertEquals("کار", l.folder(id)!!.name)
        assertEquals(listOf(c), l.folder(id)!!.members)
        // a second one gets the next default name and id
        val (l2, id2) = HomeLayouts.newFolder(l, live, a)
        assertEquals("f2", id2)
        assertEquals("پوشهٔ ۱", l2.folder(id2!!)!!.name)
        val (l3, id3) = HomeLayouts.newFolder(l2, live, b)
        assertEquals("پوشهٔ ۲", l3.folder(id3!!)!!.name)
    }

    @Test fun moveToFolderFromTheGridAndFromAnotherFolder() {
        val (l, f1) = HomeLayouts.newFolder(HomeLayouts.EMPTY, live, a, "یک")
        val (l2, f2) = HomeLayouts.newFolder(l, live, b, "دو")
        val l3 = HomeLayouts.moveToFolder(l2, live, c, f1!!)
        assertEquals(listOf(a, c), l3.folder(f1)!!.members)
        assertEquals(listOf(f(f1), f(f2!!), d, e), ids(l3))
        val l4 = HomeLayouts.moveToFolder(l3, live, c, f2)
        assertEquals(listOf(a), l4.folder(f1)!!.members)
        assertEquals(listOf(b, c), l4.folder(f2)!!.members)
        assertEquals(f2, HomeLayouts.folderOf(l4, c))
        assertSame(l4, HomeLayouts.moveToFolder(l4, live, c, "nope"))
    }

    @Test fun moveOutGoesRightAfterTheFolder() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val l2 = HomeLayouts.moveOut(l, live, b)
        assertEquals(listOf(a, f(id!!), b, c, e), ids(l2))
        assertEquals(listOf(d), l2.folder(id)!!.members)
        assertNull(HomeLayouts.folderOf(l2, b))
        assertSame(l2, HomeLayouts.moveOut(l2, live, a)) // not in a folder
    }

    @Test fun renameFolder() {
        val (l, id) = HomeLayouts.newFolder(HomeLayouts.EMPTY, live, a)
        assertEquals("بازی‌ها", HomeLayouts.rename(l, id!!, "  بازی‌ها ").folder(id)!!.name)
        assertSame(l, HomeLayouts.rename(l, id, "   "))
        assertSame(l, HomeLayouts.rename(l, "nope", "x"))
        val long = "ا".repeat(100)
        assertEquals(HomeLayouts.NAME_MAX, HomeLayouts.rename(l, id, long).folder(id)!!.name.length)
    }

    @Test fun deleteFolderReturnsItsCopiesToTheGridAndDeletesNothing() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val l2 = HomeLayouts.moveToFolder(l, live, e, id!!)
        val l3 = HomeLayouts.deleteFolder(l2, live, id)
        assertTrue(l3.folders.isEmpty())
        assertEquals(listOf(a, b, d, e, c), ids(l3))
        assertEquals(live.toSet(), ids(l3).toSet()) // every copy still there
    }

    @Test fun deleteFolderAlsoKeepsCopiesNotListedNow() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val shownNow = listOf(a, c, e) // b and d not listed right now
        val l2 = HomeLayouts.deleteFolder(l, shownNow, id!!)
        assertEquals(listOf(a, b, d, c, e), ids(l2))
    }

    @Test fun emptyFolderIsShownAndCanBeDeleted() {
        val (l, id) = HomeLayouts.newFolder(HomeLayouts.EMPTY, live, a)
        val l2 = HomeLayouts.moveOut(l, live, a)
        val item = HomeLayouts.resolve(l2, live).first { it is HomeItem.Folder } as HomeItem.Folder
        assertTrue(item.members.isEmpty())
        val l3 = HomeLayouts.deleteFolder(l2, live, id!!)
        assertEquals(live, ids(l3))
    }

    @Test fun trashedCopyLeavesItsFolderAndRestoredOneReturnsToTheGrid() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val trashed = HomeLayouts.remove(l, d)
        assertEquals(listOf(b), trashed.folder(id!!)!!.members)
        val withoutD = live - d
        assertEquals(listOf(a, f(id), c, e), ids(trashed, withoutD))
        // restored later (same or another slot): on the main grid, not in the folder
        assertEquals(listOf(a, f(id), c, e, d), ids(trashed, live))
        assertNull(HomeLayouts.folderOf(trashed, d))
        assertSame(trashed, HomeLayouts.remove(trashed, "not@0"))
    }

    @Test fun folderHidesNotListedMembersButKeepsThem() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val item = HomeLayouts.resolve(l, listOf(a, b, c, e)).first { it is HomeItem.Folder } as HomeItem.Folder
        assertEquals(listOf(b), item.members)
        assertEquals(listOf(b, d), l.folder(id!!)!!.members)
    }

    @Test fun reorderInsideAFolder() {
        val (l, id) = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b)
        val l2 = HomeLayouts.moveToFolder(l, live, e, id!!)
        val l3 = HomeLayouts.reorderFolder(l2, live, id, listOf(e, b, d))
        assertEquals(listOf(e, b, d), l3.folder(id)!!.members)
        assertSame(l3, HomeLayouts.reorderFolder(l3, live, id, listOf(e)))
    }

    @Test fun normalizeRepairsBrokenLayouts() {
        val broken = HomeLayout(
            top = listOf(a, a, "folder:f1", "folder:gone", "not a key", b, "folder:f1"),
            folders = listOf(HomeFolder("f1", "x", listOf(b, c, c)), HomeFolder("f1", "dup", listOf(d)), HomeFolder("f2", "  ", listOf(e))),
        )
        val n = HomeLayouts.normalize(broken)
        assertEquals(listOf(a, "folder:f1", "folder:f2"), n.top)
        assertEquals(listOf(b, c), n.folder("f1")!!.members)
        assertEquals(listOf(e), n.folder("f2")!!.members)
        assertEquals("f2", n.folder("f2")!!.name) // blank name falls back to the id
        assertEquals(listOf(a, f("f1"), f("f2"), d), ids(n))
    }

    @Test fun copyKeys() {
        assertTrue(HomeLayouts.isCopyKey("com.whatsapp@0"))
        assertTrue(HomeLayouts.isCopyKey(CloneIdentity.key("org.a.b", 12)))
        for (bad in listOf("", "@1", "com.x@", "com.x@-1", "com.x@a", "folder:f1", "a b@1")) {
            assertTrue(bad, !HomeLayouts.isCopyKey(bad))
        }
    }

    // ---- persistence (what the app stores in its own settings) ----

    @Test fun encodeDecodeRoundTripSurvivesRestart() {
        var l = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(e, d, c, b, a))
        l = HomeLayouts.drop(l, live, a, b).first
        l = HomeLayouts.rename(l, "f1", "کار \"اصلی\"")
        val stored = HomeLayouts.encode(l)
        val back = HomeLayouts.decode(stored)
        assertEquals(l, back)
        assertEquals(ids(l), ids(back))
    }

    @Test fun decodeNeverThrows() {
        for (s in listOf(null, "", "  ", "{", "[]", "{\"top\":5}", "{\"top\":[1,2,\"com.a@0\"],\"folders\":[{\"id\":7},{\"id\":\"f1\",\"name\":\"\"}]}", "null")) {
            val l = HomeLayouts.decode(s)
            assertTrue(s ?: "null", l.folders.isEmpty())
        }
        assertEquals(listOf("com.a@0"), HomeLayouts.decode("{\"top\":[1,2,\"com.a@0\"]}").top)
    }

    // ---- restore from a backup ----

    @Test fun restoreIntoAnEmptyPhoneBringsTheWholeArrangement() {
        var backup = HomeLayouts.reorder(HomeLayouts.EMPTY, live, listOf(e, d, c, b, a))
        backup = HomeLayouts.drop(backup, live, a, b, "کار").first
        val map = live.associateWith { it } // same slots
        val r = HomeLayouts.restore(HomeLayouts.EMPTY, backup, map)
        assertEquals(ids(backup), ids(r))
        assertEquals("کار", r.folders.single().name)
        assertEquals(listOf(b, a), r.folders.single().members)
    }

    @Test fun restoreNeverMovesThePhonesOwnArrangementAndMapsSlots() {
        val phoneLive = listOf("x.y@0", "x.z@0")
        val phone = HomeLayouts.newFolder(HomeLayouts.EMPTY, phoneLive, "x.z@0", "کار").first
        val backupLive = listOf(a, b, c)
        var backup = HomeLayouts.newFolder(HomeLayouts.EMPTY, backupLive, a, "کار").first
        backup = HomeLayouts.newFolder(backup, backupLive, c, "بازی").first
        // a@0 went to slot 3 on this phone (slot 0 was taken)
        val map = mapOf(a to "com.whatsapp@3", b to b, c to c)
        val r = HomeLayouts.restore(phone, backup, map)
        val nowLive = phoneLive + map.values
        val shown = ids(r, nowLive)
        assertEquals(listOf("x.y@0", f("f1")), shown.take(2)) // phone's own order first, unchanged
        assertEquals(listOf("x.z@0", "com.whatsapp@3"), r.folders.first { it.name == "کار" }.members)
        assertEquals(listOf(c), r.folders.first { it.name == "بازی" }.members)
        assertTrue(b in r.top)
    }

    @Test fun restoreOfAnOldBackupWithoutArrangementPutsCopiesOnTheGrid() {
        val phone = HomeLayouts.newFolder(HomeLayouts.EMPTY, live, a, "کار").first
        // a@0 was in a folder here, then a restore wrote into its key again (slot reused)
        val r = HomeLayouts.restore(phone, null, mapOf("com.whatsapp@0" to a))
        assertNull(HomeLayouts.folderOf(r, a))
        assertTrue(ids(r).contains(a))
        assertEquals(HomeLayouts.EMPTY, HomeLayouts.restore(HomeLayouts.EMPTY, null, emptyMap()))
    }

    @Test fun restrictToKeepsOnlyTheBackupsCopies() {
        var l = HomeLayouts.drop(HomeLayouts.EMPTY, live, d, b).first
        l = HomeLayouts.newFolder(l, live, e, "تک").first
        val r = HomeLayouts.restrictTo(l, setOf(a, b))
        assertEquals(listOf(a, f("f1")), r.top)
        assertEquals(listOf(b), r.folder("f1")!!.members)
        assertNull(r.folder("f2")) // its only copy is not in the backup
    }
}
