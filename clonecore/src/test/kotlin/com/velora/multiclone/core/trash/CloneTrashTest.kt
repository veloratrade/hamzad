package com.velora.multiclone.core.trash

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloneTrashTest {
    private val pkg = "com.hark.mail"
    private val day = 24L * 60 * 60 * 1000

    /** A phone with the engine faked: installed copies, per-slot accounts ("type|name|password" lines). */
    private class Phone(val base: File) {
        val internal = File(base, "blackbox")
        val external = File(base, "ext/blackbox")
        val installed = HashSet<String>()
        val accounts = HashMap<Int, LinkedHashMap<String, String>>() // slot -> "type|name" -> password
        var phoneHasApp = true
        var exportFails = false
        var installFails = false
        val calls = ArrayList<String>()

        fun parts(p: String, slot: Int) = linkedMapOf(
            CloneTrash.PART_DATA to File(internal, "data/user/$slot/$p"),
            CloneTrash.PART_DE to File(internal, "data/user_de/$slot/$p"),
            CloneTrash.PART_EXT to File(external, "storage/emulated/$slot/Android/data/$p"),
        )
        fun keys(p: String, slot: Int) = File(internal, "keystore/$slot/$p")

        fun install(p: String, slot: Int) {
            installed += "$p@$slot"
            for (d in parts(p, slot).values) d.mkdirs()
            File(parts(p, slot).getValue("data"), "files").mkdirs()
        }

        val ops = object : CloneTrash.Ops {
            override fun parts(pkg: String, slot: Int) = this@Phone.parts(pkg, slot)
            override fun keysDir(pkg: String, slot: Int) = keys(pkg, slot)
            override fun stop(pkg: String, slot: Int) { calls += "stop $slot" }
            override fun isInstalled(pkg: String, slot: Int) = "$pkg@$slot" in installed
            override fun exportAccounts(pkg: String, slot: Int): ByteArray? {
                if (exportFails) throw IllegalStateException("engine unreachable")
                val a = accounts[slot].orEmpty().filterKeys { it.startsWith("$pkg.acct|") }
                if (a.isEmpty()) return null
                return a.entries.joinToString("\n") { "${it.key}|${it.value}" }.toByteArray()
            }
            override fun removeAccounts(pkg: String, slot: Int, blob: ByteArray) {
                calls += "removeAccounts $slot"
                for (l in String(blob).lines()) accounts[slot]?.remove(l.substringBeforeLast('|'))
            }
            override fun importAccounts(pkg: String, slot: Int, blob: ByteArray): Int {
                calls += "importAccounts $slot"
                val m = accounts.getOrPut(slot) { LinkedHashMap() }
                val lines = String(blob).lines()
                for (l in lines) m[l.substringBeforeLast('|')] = l.substringAfterLast('|')
                return lines.size
            }
            override fun uninstall(pkg: String, slot: Int) {
                calls += "uninstall $slot"
                installed -= "$pkg@$slot"
                for (d in parts(pkg, slot).values) CloneTrash.safeDelete(d)
            }
            override fun install(pkg: String, slot: Int) {
                if (installFails) throw IllegalStateException("install failed")
                calls += "install $slot"
                this@Phone.install(pkg, slot)
            }
            override fun occupiedSlots(pkg: String) =
                installed.filter { it.startsWith("$pkg@") }.map { it.substringAfter('@').toInt() }.toSet()
            override fun phoneHas(pkg: String) = phoneHasApp
            override fun afterRestore(pkg: String, slot: Int, customName: String) { calls += "after $slot $customName" }
        }

        /** A signed-in copy: prefs + db + file in every part, software keys, an account with password. */
        fun signedIn(p: String, slot: Int, tag: String) {
            install(p, slot)
            for ((part, d) in parts(p, slot)) write(File(d, "files/$part-login.txt"), tag)
            write(File(parts(p, slot).getValue("data"), "shared_prefs/mail_login.xml"), "token-$tag")
            write(File(parts(p, slot).getValue("data"), "databases/mail.db"), "db-$tag")
            write(File(keys(p, slot), "softkeys.bin"), "keys-$tag")
            accounts.getOrPut(slot) { LinkedHashMap() }["$p.acct|smoke@hamzad"] = "pw-$tag"
            // another app's account in the same slot must never be touched
            accounts.getValue(slot)["com.other.acct|x@y"] = "other"
        }

        fun login(p: String, slot: Int): String? =
            File(parts(p, slot).getValue("data"), "shared_prefs/mail_login.xml").takeIf { it.isFile }?.readText()
        fun allLogins(p: String, slot: Int): List<String?> = parts(p, slot).map { (part, d) ->
            File(d, "files/$part-login.txt").takeIf { it.isFile }?.readText()
        }
        fun password(p: String, slot: Int) = accounts[slot]?.get("$p.acct|smoke@hamzad")
        fun keysTag(p: String, slot: Int) = File(keys(p, slot), "softkeys.bin").takeIf { it.isFile }?.readText()
    }

    private var now = 1_766_000_000_000L
    private fun tmp(): File = Files.createTempDirectory("hmztrash").toFile()
    private fun trash(ph: Phone, hook: (String) -> Unit = {}) =
        CloneTrash(CloneTrash.Roots(ph.internal, ph.external), ph.ops, { now }, hook)
    private fun killAt(step: String): (String) -> Unit = { if (it == step) throw CloneTrash.HookAbort(it) }

    companion object {
        fun write(f: File, text: String) { f.parentFile.mkdirs(); f.writeText(text) }
        val DELETE_STEPS = listOf("delete:entry", "delete:accounts-exported", "delete:moved", "delete:keys",
            "delete:accounts-removed", "delete:uninstalled")
        val RESTORE_STEPS = listOf("restore:target", "restore:installed", "restore:moved", "restore:accounts",
            "restore:keys", "restore:done")
    }

    private fun assertCleanSlot(ph: Phone, slot: Int) {
        assertFalse("copy still installed", ph.ops.isInstalled(pkg, slot))
        for (d in ph.parts(pkg, slot).values) assertFalse("left: $d", d.exists())
        assertFalse(ph.keys(pkg, slot).exists())
        assertNull("account left in slot $slot", ph.password(pkg, slot))
        assertEquals("other app's account kept", "other", ph.accounts[slot]?.get("com.other.acct|x@y"))
    }

    @Test
    fun deleteEmptiesTheSlotAndKeepsEverythingInTheTrash() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "کار")
        assertEquals(CloneTrash.State.TRASHED, e.state)
        assertCleanSlot(ph, 0)
        val l = t.list().single()
        assertEquals(pkg, l.packageName); assertEquals(0, l.slot); assertEquals("کار", l.customName)
        assertEquals(now + 30 * day, l.expiresAt)
        assertTrue(t.bytes(l) > 0)
        assertTrue(t.hiddenKeys().isEmpty())
        // the external part lives under the external root
        assertTrue(t.trashPart(e.id, "ext")!!.path.startsWith(ph.external.path))
        assertTrue(File(t.trashPart(e.id, "data"), "shared_prefs/mail_login.xml").isFile)

        // re-clone into the same slot: clean, no files, no account
        ph.ops.install(pkg, 0)
        assertNull(ph.login(pkg, 0))
        assertEquals(listOf(null, null, null), ph.allLogins(pkg, 0))
        assertNull(ph.password(pkg, 0))
        assertNull(ph.keysTag(pkg, 0))
    }

    @Test
    fun restoreIntoItsFreeSlotBringsDataAccountsAndKeysBack() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "")
        now += 5 * day
        val slot = t.restore(e.id)
        assertEquals(0, slot)
        assertEquals("token-old", ph.login(pkg, 0))
        assertEquals(listOf("old", "old", "old"), ph.allLogins(pkg, 0))
        assertEquals("pw-old", ph.password(pkg, 0))
        assertEquals("keys-old", ph.keysTag(pkg, 0))
        assertTrue(t.all().isEmpty())
        assertFalse(t.needsRecovery())
        assertTrue("after 0 " in ph.calls)
    }

    @Test
    fun restoreNeverOverwritesALiveCopyAndUsesAFreeSlot() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        ph.signedIn(pkg, 1, "second")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "")
        ph.signedIn(pkg, 0, "new")            // a new copy took slot 0
        assertEquals(2, t.targetSlot(t.get(e.id)!!))
        val slot = t.restore(e.id)
        assertEquals(2, slot)
        assertEquals("token-new", ph.login(pkg, 0))
        assertEquals("pw-new", ph.password(pkg, 0))
        assertEquals("keys-new", ph.keysTag(pkg, 0))
        assertEquals("token-second", ph.login(pkg, 1))
        assertEquals("token-old", ph.login(pkg, 2))
        assertEquals("pw-old", ph.password(pkg, 2))
        assertEquals("keys-old", ph.keysTag(pkg, 2))
        assertEquals(listOf("old", "old", "old"), ph.allLogins(pkg, 2))
    }

    @Test
    fun twoDeletesOfTheSameSlotRestoreSideBySide() {
        val ph = Phone(tmp())
        val t = trash(ph)
        ph.signedIn(pkg, 0, "a")
        val a = t.delete(pkg, 0, "Mail", ""); now += 1000
        ph.signedIn(pkg, 0, "b")
        val b = t.delete(pkg, 0, "Mail", "")
        assertEquals(listOf(b.id, a.id), t.list().map { it.id })
        assertEquals(0, t.restore(a.id))
        assertEquals(1, t.restore(b.id))
        assertEquals("token-a", ph.login(pkg, 0)); assertEquals("pw-a", ph.password(pkg, 0))
        assertEquals("token-b", ph.login(pkg, 1)); assertEquals("pw-b", ph.password(pkg, 1))
    }

    @Test
    fun aKillAtEveryDeleteStepIsFinishedByRecovery() {
        for (step in DELETE_STEPS) {
            val ph = Phone(tmp())
            ph.signedIn(pkg, 0, "old")
            try { trash(ph, killAt(step)).delete(pkg, 0, "Mail", ""); fail("no kill at $step") } catch (_: CloneTrash.HookAbort) {}
            val t = trash(ph)
            assertTrue("$step: recovery needed", t.needsRecovery())
            if (step != "delete:uninstalled") assertEquals("$step: hidden while deleting", setOf("$pkg@0"), t.hiddenKeys())
            val r = t.recover()
            assertTrue("$step: ${r.failed}", r.failed.isEmpty())
            assertCleanSlot(ph, 0)
            assertEquals(step, 1, t.list().size)
            assertTrue(t.hiddenKeys().isEmpty())
            // the old copy still comes back whole
            assertEquals(0, t.restore(t.list().single().id))
            assertEquals("$step", "token-old", ph.login(pkg, 0))
            assertEquals("$step", "pw-old", ph.password(pkg, 0))
            assertEquals("$step", "keys-old", ph.keysTag(pkg, 0))
            assertEquals("$step", listOf("old", "old", "old"), ph.allLogins(pkg, 0))
        }
    }

    @Test
    fun aKillAtEveryRestoreStepIsFinishedByRecovery() {
        for (step in RESTORE_STEPS) {
            val ph = Phone(tmp())
            ph.signedIn(pkg, 0, "old")
            val e = trash(ph).delete(pkg, 0, "Mail", "")
            ph.signedIn(pkg, 0, "new")
            try { trash(ph, killAt(step)).restore(e.id); fail("no kill at $step") } catch (_: CloneTrash.HookAbort) {}
            val t = trash(ph)
            val r = t.recover()
            assertTrue("$step: ${r.failed}", r.failed.isEmpty())
            assertTrue(step, t.all().isEmpty())
            assertEquals(step, "token-new", ph.login(pkg, 0)); assertEquals(step, "pw-new", ph.password(pkg, 0))
            assertEquals(step, "token-old", ph.login(pkg, 1)); assertEquals(step, "pw-old", ph.password(pkg, 1))
            assertEquals(step, "keys-old", ph.keysTag(pkg, 1))
            assertFalse(t.needsRecovery())
        }
    }

    @Test
    fun keptThirtyDaysThenRemovedForGood() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "")
        assertEquals(30, CloneTrash.daysLeft(e, now))
        now += 29 * day
        assertFalse(t.needsRecovery())
        t.recover()
        assertEquals(1, t.list().size)
        assertEquals(1, CloneTrash.daysLeft(t.list().single(), now))
        now += day
        assertTrue(t.needsRecovery())
        assertEquals(1, t.recover().purged)
        assertTrue(t.all().isEmpty())
        assertTrue(ph.internal.resolve("trash").listFiles().orEmpty().isEmpty())
        assertTrue(ph.external.resolve("trash").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun permanentDeleteRemovesDataKeysAndAccounts() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "")
        t.purge(e.id)
        assertTrue(t.all().isEmpty())
        assertTrue(ph.internal.resolve("trash").listFiles().orEmpty().isEmpty())
        assertTrue(ph.external.resolve("trash").listFiles().orEmpty().isEmpty())
        assertCleanSlot(ph, 0)
        // a kill after the purge was marked is finished at the next start
        ph.signedIn(pkg, 0, "two")
        val e2 = t.delete(pkg, 0, "Mail", "")
        try { trash(ph, killAt("purge:marked")).purge(e2.id); fail() } catch (_: CloneTrash.HookAbort) {}
        assertTrue(t.list().isEmpty())
        assertEquals(1, t.recover().purged)
        assertTrue(ph.internal.resolve("trash").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aDeleteThatFailsEarlyLeavesTheCopyUntouched() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        ph.exportFails = true
        val t = trash(ph)
        try { t.delete(pkg, 0, "Mail", ""); fail() } catch (_: IllegalStateException) {}
        assertTrue(ph.ops.isInstalled(pkg, 0))
        assertEquals("token-old", ph.login(pkg, 0)); assertEquals("pw-old", ph.password(pkg, 0))
        assertTrue(t.all().isEmpty())
        assertFalse(t.needsRecovery())
    }

    @Test
    fun aRestoreWithoutThePhoneAppFailsAndStaysInTheList() {
        val ph = Phone(tmp())
        ph.signedIn(pkg, 0, "old")
        val t = trash(ph)
        val e = t.delete(pkg, 0, "Mail", "")
        ph.phoneHasApp = false
        try { t.restore(e.id); fail() } catch (x: CloneTrash.TrashException) { assertEquals(CloneTrash.Reason.APP_MISSING, x.reason) }
        ph.phoneHasApp = true
        ph.installFails = true
        try { t.restore(e.id); fail() } catch (_: IllegalStateException) {}
        assertEquals(CloneTrash.State.TRASHED, t.list().single().state)
        ph.installFails = false
        assertEquals(0, t.restore(e.id))
        assertEquals("pw-old", ph.password(pkg, 0))
    }

    @Test
    fun aCopyWithoutAccountsOrExternalRootWorks() {
        val base = tmp()
        val ph = Phone(base)
        ph.install(pkg, 3)
        write(File(ph.parts(pkg, 3).getValue("data"), "files/x"), "x")
        val t = CloneTrash(CloneTrash.Roots(ph.internal, null), ph.ops, { now })
        val e = t.delete(pkg, 3, "Mail", null)
        assertEquals(0, e.accounts)
        assertEquals(3, t.restore(e.id))
        assertEquals("x", File(ph.parts(pkg, 3).getValue("data"), "files/x").readText())
    }

    @Test
    fun safeDeleteNeverFollowsSymlinks() {
        val base = tmp()
        val libs = File(base, "app/lib").apply { mkdirs() }
        File(libs, "libnative.so").writeText("so")
        val data = File(base, "data").apply { mkdirs() }
        Files.createSymbolicLink(File(data, "lib").toPath(), libs.toPath())
        File(data, "f").writeText("f")
        CloneTrash.safeDelete(data)
        assertFalse(data.exists())
        assertTrue(File(libs, "libnative.so").isFile)
    }

    @Test
    fun junkInTheTrashIsIgnoredOrCleaned() {
        val ph = Phone(tmp())
        val t = trash(ph)
        File(ph.internal, "trash/not-an-entry").mkdirs()
        File(ph.internal, "trash/.done-1766000000000-0-x").mkdirs()
        File(ph.internal, "trash/1766000000000-0-com.x").mkdirs() // no meta, nothing inside
        File(ph.external, "trash/1766000000001-0-com.y/ext").mkdirs() // orphan external half
        assertTrue(t.list().isEmpty())
        assertTrue(t.needsRecovery())
        t.recover()
        assertFalse(File(ph.internal, "trash/.done-1766000000000-0-x").exists())
        assertFalse(File(ph.internal, "trash/1766000000000-0-com.x").exists())
        assertFalse(File(ph.external, "trash/1766000000001-0-com.y").exists())
        assertNotNull(File(ph.internal, "trash/not-an-entry").takeIf { it.exists() })
        assertFalse(t.needsRecovery())
    }
}
