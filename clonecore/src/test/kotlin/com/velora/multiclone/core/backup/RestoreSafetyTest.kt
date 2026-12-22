package com.velora.multiclone.core.backup

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RestoreSafetyTest {
    private fun tmp(): File = Files.createTempDirectory("hmzsafe").toFile()

    private class Phone(base: File, withExt: Boolean = true) {
        val roots = RestoreSafety.Roots(File(base, "virtual"), if (withExt) File(base, "ext") else null, File(base, "virtual/keystore"))
        fun target(pkg: String, slot: Int): RestoreSafety.Target {
            val m = LinkedHashMap<String, File>()
            m[BackupArchive.PART_DATA] = File(roots.internal, "data/user/$slot/$pkg")
            m[BackupArchive.PART_DE] = File(roots.internal, "data/user_de/$slot/$pkg")
            roots.external?.let { m[BackupArchive.PART_EXT] = File(it, "storage/emulated/$slot/Android/data/$pkg") }
            return RestoreSafety.Target(m, File(roots.keystore, "$slot/$pkg"))
        }
    }

    private fun write(f: File, text: String) { f.parentFile.mkdirs(); f.writeText(text) }

    /** Copy data with a marker in every part and in its keys folder. */
    private fun fill(t: RestoreSafety.Target, tag: String) {
        for ((p, d) in t.parts) write(File(d, "files/$p.txt"), tag)
        write(File(t.keysDir, "softkeys.bin"), "keys-$tag")
    }

    private fun read(t: RestoreSafety.Target): Map<String, String?> {
        val m = LinkedHashMap<String, String?>()
        for ((p, d) in t.parts) m[p] = File(d, "files/$p.txt").takeIf { it.isFile }?.readText()
        m["keys"] = File(t.keysDir, "softkeys.bin").takeIf { it.isFile }?.readText()
        return m
    }

    private val t0 = RestoreSafety.parseStamp("20261222-101500")!!

    @Test
    fun stampsParseAndFormat() {
        assertEquals("20261222-101500", RestoreSafety.formatStamp(t0))
        assertNotNull(RestoreSafety.parseStamp("20261222-101500-2"))
        assertNull(RestoreSafety.parseStamp("2026-12-22"))
        assertNull(RestoreSafety.parseStamp("20261399-101500"))
        assertEquals("com.hark.android" to 3, RestoreSafety.parseKey("com.hark.android@3"))
        assertNull(RestoreSafety.parseKey("com.hark.android"))
        assertNull(RestoreSafety.parseKey("@3"))
    }

    @Test
    fun replaceThenUndoBringsOriginalBackAndKeepsTheBackupData() {
        val ph = Phone(tmp())
        val pkg = "com.hark.android"
        val t = ph.target(pkg, 2)
        fill(t, "original")
        // REPLACE restore: current data aside, then the backup's data written in place
        RestoreSafety.moveAside(ph.roots, pkg, 2, t, "20261222-101500", customName = "کار")
        for (d in t.parts.values) assertFalse(d.exists())
        assertFalse(t.keysDir.exists())
        assertTrue(RestoreSafety.keysAsideDir(ph.roots, "20261222-101500", pkg, 2).isDirectory)
        fill(t, "backup")

        val list = RestoreSafety.list(ph.roots)
        assertEquals(1, list.size)
        val e = list[0].entries.single()
        assertEquals(pkg, e.packageName); assertEquals(2, e.slot); assertEquals("کار", e.customName)
        assertEquals(listOf("data", "de", "ext"), e.parts.map { it.name })
        assertNotNull(e.keysDir)
        assertEquals(t0, list[0].at)
        assertTrue(e.bytes > 0)
        // the external part sits under the external root
        assertTrue(e.parts.first { it.name == "ext" }.dir.path.startsWith(ph.roots.external!!.path))

        val r = RestoreSafety.undo(ph.roots, e, t, t0 + 60_000, currentName = "")
        assertEquals(mapOf("data" to "original", "de" to "original", "ext" to "original", "keys" to "keys-original"), read(t))
        assertEquals("20261222-101600", r.newStamp)
        assertTrue(r.keysBack)

        // the backup's data was not lost: it is the only entry left, marked as replaced by the undo
        val after = RestoreSafety.list(ph.roots)
        assertEquals(listOf("20261222-101600"), after.map { it.stamp })
        val b = after[0].entries.single()
        assertEquals("20261222-101500", b.undoOf)
        assertEquals("", b.customName)
        assertEquals("backup", File(b.parts.first { it.name == "data" }.dir, "files/data.txt").readText())
        assertEquals("keys-backup", File(b.keysDir, "softkeys.bin").readText())

        // and that can be put back again (undo of the undo)
        RestoreSafety.undo(ph.roots, b, t, t0 + 120_000)
        assertEquals("backup", read(t)["data"])
        assertEquals("keys-backup", read(t)["keys"])
        assertEquals("original", File(RestoreSafety.list(ph.roots).single().entries.single().parts[0].dir, "files/data.txt").readText())
    }

    @Test
    fun undoIntoACopyThatHasNoDataYet() {
        val ph = Phone(tmp())
        val t = ph.target("org.telegram.messenger", 0)
        fill(t, "original")
        RestoreSafety.moveAside(ph.roots, "org.telegram.messenger", 0, t, "20261222-101500")
        // the copy was removed later: nothing in place now
        val e = RestoreSafety.list(ph.roots).single().entries.single()
        val r = RestoreSafety.undo(ph.roots, e, t, t0 + 1000)
        assertNull(r.newStamp)
        assertEquals("original", read(t)["ext"])
        assertTrue(RestoreSafety.list(ph.roots).isEmpty())
    }

    @Test
    fun entriesWithoutKeysOrWithOnlyKeysAreListed() {
        val ph = Phone(tmp(), withExt = false)
        val a = ph.target("a.b", 0)
        write(File(a.parts.getValue("data"), "x"), "1") // no keys, no de
        RestoreSafety.moveAside(ph.roots, "a.b", 0, a, "20261222-101500")
        val k = ph.target("c.d", 1)
        write(File(k.keysDir, "softkeys.bin"), "k") // keys only
        RestoreSafety.moveAside(ph.roots, "c.d", 1, k, "20261222-101500")
        val s = RestoreSafety.list(ph.roots).single()
        assertEquals(listOf("a.b", "c.d"), s.entries.map { it.packageName })
        assertNull(s.entries[0].keysDir)
        assertEquals(listOf("data"), s.entries[0].parts.map { it.name })
        assertTrue(s.entries[1].parts.isEmpty())
        assertNotNull(s.entries[1].keysDir)
    }

    @Test
    fun keysOfRemovedCopiesAndStrayFoldersAreIgnored() {
        val ph = Phone(tmp())
        File(ph.roots.keystore, "removed/0/a.b.removed-20261222-101500").mkdirs()
        File(ph.roots.keystore, "removed/0/a.b.restore-notastamp").mkdirs()
        File(ph.roots.internal, "restore-safety/junk/a.b@0/data").mkdirs()
        File(ph.roots.internal, "restore-safety/20261222-101500/nokey/data").mkdirs()
        File(ph.roots.internal, "restore-safety/20261222-101500/a.b@0/other").mkdirs()
        assertTrue(RestoreSafety.list(ph.roots).isEmpty())
    }

    @Test
    fun newStampAvoidsUsedOnes() {
        val ph = Phone(tmp())
        File(ph.roots.internal, "restore-safety/20261222-101500").mkdirs()
        assertEquals("20261222-101500-1", RestoreSafety.newStamp(ph.roots, t0))
        File(ph.roots.keystore, "removed/4/x.y.restore-20261222-101500-1").mkdirs()
        assertEquals("20261222-101500-2", RestoreSafety.newStamp(ph.roots, t0))
        File(ph.roots.external, "restore-safety/20261222-101500-2").mkdirs()
        assertEquals("20261222-101500-3", RestoreSafety.newStamp(ph.roots, t0))
    }

    @Test
    fun failedUndoRollsBackEverything() {
        val ph = Phone(tmp())
        val pkg = "com.hark.android"
        val t = ph.target(pkg, 1)
        fill(t, "original")
        RestoreSafety.moveAside(ph.roots, pkg, 1, t, "20261222-101500")
        fill(t, "backup")
        val e = RestoreSafety.list(ph.roots).single().entries.single()
        // the keys' way back is blocked: a FILE where the keystore slot folder must be created
        // happens after the current data was moved aside and the parts were put back
        val slotDir = t.keysDir.parentFile
        // keep current keys elsewhere so the slot folder can be replaced by a file
        val keysNow = File(tmp(), "k"); t.keysDir.renameTo(keysNow)
        assertTrue(slotDir.delete()); slotDir.writeText("blocker") // (an empty temp folder)
        try {
            RestoreSafety.undo(ph.roots, e, t, t0 + 5000)
            fail("expected UndoFailed")
        } catch (f: RestoreSafety.UndoFailed) {
            assertTrue(f.rolledBack)
        }
        // nothing moved: current data still in place, the entry still aside and complete
        assertEquals("backup", read(t)["data"])
        assertEquals("backup", read(t)["ext"])
        val again = RestoreSafety.list(ph.roots).single().entries.single()
        assertEquals(listOf("data", "de", "ext"), again.parts.map { it.name })
        assertEquals("keys-original", File(again.keysDir, "softkeys.bin").readText())
    }

    @Test
    fun undoRefusesWhenAPartHasNoPlaceOnThisPhone() {
        val base = tmp()
        val ph = Phone(base)
        val t = ph.target("a.b", 0)
        fill(t, "original")
        RestoreSafety.moveAside(ph.roots, "a.b", 0, t, "20261222-101500")
        fill(t, "backup")
        val e = RestoreSafety.list(ph.roots).single().entries.single()
        val noExt = RestoreSafety.Target(t.parts - BackupArchive.PART_EXT, t.keysDir)
        try {
            RestoreSafety.undo(ph.roots, e, noExt, t0 + 1)
            fail("expected UndoFailed")
        } catch (f: RestoreSafety.UndoFailed) {
            assertTrue(f.rolledBack)
        }
        assertEquals("backup", read(t)["data"])
        assertEquals(1, RestoreSafety.list(ph.roots).size)
    }

    @Test
    fun failedMoveAsideRollsBack() {
        val ph = Phone(tmp())
        val t = ph.target("a.b", 0)
        fill(t, "current")
        // destination of the keys already taken -> the parts moved before it come back
        RestoreSafety.keysAsideDir(ph.roots, "20261222-101500", "a.b", 0).mkdirs()
        try {
            RestoreSafety.moveAside(ph.roots, "a.b", 0, t, "20261222-101500")
            fail("expected failure")
        } catch (e: java.io.IOException) {
            // expected
        }
        assertEquals(mapOf("data" to "current", "de" to "current", "ext" to "current", "keys" to "keys-current"), read(t))
    }
}
