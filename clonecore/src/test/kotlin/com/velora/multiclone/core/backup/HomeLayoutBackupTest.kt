package com.velora.multiclone.core.backup

import com.velora.multiclone.core.HomeLayout
import com.velora.multiclone.core.HomeLayouts
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.23 «مدیریت کلون‌ها»: the home order and folders travel in the encrypted backup, optionally. */
class HomeLayoutBackupTest {
    private val fast = Argon2Kdf.Params(memoryKiB = 256, iterations = 1, parallelism = 1)
    private val e1 = BackupManifest.Entry("com.whatsapp", 0, "WhatsApp")
    private val e2 = BackupManifest.Entry("com.whatsapp", 1, "WhatsApp", "کار")
    private val e3 = BackupManifest.Entry("org.telegram.messenger", 0, "Telegram")
    private val keys = listOf(e1.key, e2.key, e3.key)

    private fun manifest(layout: HomeLayout?) = BackupManifest(
        formatVersion = 1,
        appVersionName = "0.2.23",
        appVersionCode = 26,
        createdAt = 1_767_000_000_000,
        device = BackupManifest.Device("samsung", "SM-A266B", 37, "inst-1"),
        kind = BackupManifest.KIND_AUTO,
        clones = listOf(e1, e2, e3),
        homeLayout = layout,
    )

    private fun arranged(): HomeLayout {
        var l = HomeLayouts.reorder(HomeLayouts.EMPTY, keys, listOf(e3.key, e1.key, e2.key))
        l = HomeLayouts.drop(l, keys, dragKey = e2.key, targetId = e1.key, name = "پیام‌رسان «کاری»").first
        return l
    }

    @Test fun manifestCarriesTheArrangement() {
        val m = manifest(arranged())
        val json = m.toJson()
        assertTrue(json.contains("\"homeLayout\""))
        val back = BackupManifest.parse(json)
        assertEquals(m, back)
        assertEquals(listOf(e3.key, "folder:f1"), back.homeLayout!!.top)
        assertEquals(listOf(e1.key, e2.key), back.homeLayout!!.folder("f1")!!.members)
        assertEquals("پیام‌رسان «کاری»", back.homeLayout!!.folder("f1")!!.name)
    }

    @Test fun oldBackupWithoutArrangementStillParses() {
        // written exactly like 0.2.22 (no homeLayout key at all)
        val old = manifest(null)
        val json = old.toJson()
        assertFalse(json.contains("homeLayout"))
        val back = BackupManifest.parse(json)
        assertNull(back.homeLayout)
        assertEquals(old, back)
        // an empty arrangement is not written either: the file stays like an old one
        assertFalse(manifest(HomeLayouts.EMPTY).toJson().contains("homeLayout"))
    }

    @Test fun brokenArrangementNeverFailsTheBackup() {
        val good = manifest(null).toJson()
        for (bad in listOf("5", "\"x\"", "[1,2]", "{\"top\":\"no\"}", "{\"folders\":[{\"id\":3}]}")) {
            val json = good.substring(0, good.length - 1) + ",\"homeLayout\":" + bad + "}"
            val back = BackupManifest.parse(json)
            assertEquals(3, back.clones.size)
            assertNull(bad, back.homeLayout)
        }
    }

    @Test fun arrangementOnlyNamesCopiesInThisBackup() {
        val json = manifest(null).toJson()
        val foreign = HomeLayouts.encode(HomeLayout(listOf("com.other@4", e1.key, "folder:f9"),
            listOf(com.velora.multiclone.core.HomeFolder("f9", "x", listOf("com.other@5")))))
        val back = BackupManifest.parse(json.substring(0, json.length - 1) + ",\"homeLayout\":" + foreign + "}")
        assertEquals(listOf(e1.key), back.homeLayout!!.top)
        assertTrue(back.homeLayout!!.folders.isEmpty())
    }

    @Test fun passwordBackupRoundTripWithArrangement() {
        val m = manifest(arranged())
        val pw = "رمز همزاد ۱۲۳".toCharArray()
        val src = Files.createTempDirectory("hmz").toFile()
        File(src, "data/files").mkdirs(); File(src, "data/files/a.txt").writeText("a")
        val sources = m.clones.map { BackupArchive.Source(it, mapOf(BackupArchive.PART_DATA to File(src, "data"))) }
        val counted = sources.map { s -> val st = BackupArchive.scan(s); BackupArchive.Source(s.entry.copy(files = st.files, bytes = st.bytes), s.parts) }
        val mm = m.copy(clones = counted.map { it.entry })
        val enc = ByteArrayOutputStream()
        BackupCrypto.encrypt(enc, BackupCrypto.KeySpec.Password(pw.copyOf(), fast)).use { BackupArchive.write(it, mm, counted) }
        val read = BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Password(pw.copyOf(), fast) }
            .use { BackupArchive.readManifest(it) }
        assertEquals(mm, read)
        // restored into an empty phone with the second WhatsApp copy moved to slot 4
        val map = mapOf(e1.key to e1.key, e2.key to "com.whatsapp@4", e3.key to e3.key)
        val phone = HomeLayouts.restore(HomeLayouts.EMPTY, read.homeLayout, map)
        val live = map.values.toList()
        assertEquals(listOf(e3.key, "folder:f1"), HomeLayouts.resolve(phone, live).map { it.id })
        assertEquals(listOf(e1.key, "com.whatsapp@4"), phone.folder("f1")!!.members)
    }

    @Test fun oldPasswordBackupRestoresToTheMainGrid() {
        val m = manifest(null)
        val pw = "old".toCharArray()
        val enc = ByteArrayOutputStream()
        BackupCrypto.encrypt(enc, BackupCrypto.KeySpec.Password(pw.copyOf(), fast)).use { BackupArchive.write(it, m, emptyList()) }
        val read = BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Password(pw.copyOf(), fast) }
            .use { BackupArchive.readManifest(it) }
        assertNull(read.homeLayout)
        val phoneLive = listOf("x.y@0")
        val phone = HomeLayouts.newFolder(HomeLayouts.EMPTY, phoneLive, "x.y@0", "خانه").first
        val r = HomeLayouts.restore(phone, read.homeLayout, keys.associateWith { it })
        assertEquals(phone, r) // the phone's arrangement is untouched
        val shown = HomeLayouts.resolve(r, phoneLive + keys).map { it.id }
        assertEquals(listOf("folder:f1") + keys, shown)
    }
}
