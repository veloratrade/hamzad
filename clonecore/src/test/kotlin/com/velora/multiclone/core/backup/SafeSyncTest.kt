package com.velora.multiclone.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.2.22: one backup to every place; one failing place never stops the other; pruning per place;
 * Drive mocked (the same names / appProperties the app's Drive place uses), folder = a directory.
 */
class SafeSyncTest {
    /** Drive appDataFolder mock: files with names + appProperties, like DriveClient sees them. */
    class FakeDrive(var fail: Boolean = false) : SafeSync.Place {
        val files = LinkedHashMap<String, Triple<String, Map<String, String>, ByteArray>>()
        private var n = 0
        override val where = SafeBackup.Where.DRIVE
        override fun list() = files.mapNotNull { (id, f) -> SafeBackup.parseDrive(id, f.first, f.third.size.toLong(), f.second) } +
            emptyList()
        override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored {
            if (fail) throw IOException("Drive HTTP 401: consent revoked")
            val id = "id${n++}"
            val name = SafeBackup.DRIVE_PREFIX + "%024x".format(n) + ".bin"
            files[id] = Triple(name, SafeBackup.driveProps(createdAt, installId, cloneCount), file.readBytes())
            return SafeBackup.parseDrive(id, name, file.length(), files[id]!!.second)!!
        }
        override fun download(s: SafeBackup.Stored, out: OutputStream) = out.write(files[s.id]!!.third)
        override fun delete(s: SafeBackup.Stored) { files.remove(s.id) }
    }

    class DirPlace(val dir: File, var fail: Boolean = false) : SafeSync.Place {
        override val where = SafeBackup.Where.PHONE
        override fun list() = (dir.listFiles() ?: emptyArray()).mapNotNull { SafeBackup.parseFile(it.name, it.name, it.length()) }
        override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored {
            if (fail) throw SecurityException("folder access withdrawn")
            val name = SafeBackup.fileName(createdAt, installId)
            file.copyTo(File(dir, name), overwrite = true)
            return SafeBackup.parseFile(name, name, file.length())!!
        }
        override fun download(s: SafeBackup.Stored, out: OutputStream) { File(dir, s.id).inputStream().use { it.copyTo(out) } }
        override fun delete(s: SafeBackup.Stored) { File(dir, s.id).delete() }
    }

    private val fast = Argon2Kdf.Params(256, 1, 1)

    private fun backupFile(root: File, text: String): File {
        val f = File(root, "tmp.hmzb")
        BackupCrypto.encrypt(f.outputStream(), BackupCrypto.KeySpec.Password("password-1".toCharArray(), fast)).use { it.write(text.toByteArray()) }
        return f
    }

    @Test
    fun bothPlacesGetTheSameEncryptedFileAndItRestoresFromEither() {
        val root = Files.createTempDirectory("sync").toFile()
        val folder = DirPlace(File(root, "Documents/Hamzad").apply { mkdirs() })
        val drive = FakeDrive()
        val f = backupFile(root, "token=abc")
        val o = SafeSync.distribute(f, 1_000_000, "install-aaaa", 2, listOf(folder, drive))
        assertEquals(listOf(SafeBackup.Where.PHONE, SafeBackup.Where.DRIVE), o.written)
        assertTrue(o.errors.isEmpty())
        val (all, errs) = SafeSync.listAll(listOf(folder, drive))
        assertTrue(errs.isEmpty())
        assertEquals(2, all.size)
        for (s in all) {
            val bo = ByteArrayOutputStream()
            (if (s.where == SafeBackup.Where.DRIVE) drive else folder).download(s, bo)
            assertArrayEquals(f.readBytes(), bo.toByteArray())
            val plain = BackupCrypto.decrypt(ByteArrayInputStream(bo.toByteArray())) { BackupCrypto.KeySpec.Password("password-1".toCharArray(), fast) }
                .use { String(it.readBytes()) }
            assertEquals("token=abc", plain)
        }
        // Drive never sees app names or the password: only the random name + few properties
        val (name, props, _) = drive.files.values.single()
        assertTrue(name.startsWith("hz-p-"))
        assertEquals(setOf("hmzPw", "hmzCreated", "hmzInstall", "hmzClones"), props.keys)
        root.deleteRecursively()
    }

    @Test
    fun oneFailingPlaceDoesNotStopTheOther() {
        val root = Files.createTempDirectory("sync").toFile()
        val folder = DirPlace(File(root, "d").apply { mkdirs() })
        val drive = FakeDrive(fail = true)
        val o = SafeSync.distribute(backupFile(root, "x"), 5_000, "inst", 1, listOf(drive, folder))
        assertEquals(listOf(SafeBackup.Where.PHONE), o.written)
        assertTrue(o.errors[SafeBackup.Where.DRIVE] is IOException)
        folder.fail = true; drive.fail = false
        val o2 = SafeSync.distribute(backupFile(root, "y"), 6_000, "inst", 1, listOf(folder, drive))
        assertEquals(listOf(SafeBackup.Where.DRIVE), o2.written)
        assertTrue(o2.anyWritten)
        root.deleteRecursively()
    }

    @Test
    fun keepsLastNOfThisInstallAndNeverTheEarlierPhones() {
        val root = Files.createTempDirectory("sync").toFile()
        val folder = DirPlace(File(root, "d").apply { mkdirs() })
        val drive = FakeDrive()
        val f = backupFile(root, "z")
        // the phone before the reset made 2 backups
        SafeSync.distribute(f, 1_000, "old-phone", 3, listOf(folder, drive))
        SafeSync.distribute(f, 2_000, "old-phone", 3, listOf(folder, drive))
        // the new install makes 8
        for (i in 1..8) SafeSync.distribute(f, 10_000L + i * 1000, "new-install", 1, listOf(folder, drive), keep = 3)
        for (p in listOf(folder, drive)) {
            val l = p.list()
            assertEquals(2, l.count { it.installTag == SafeBackup.installTag("old-phone") })
            assertEquals(listOf(18_000L, 17_000L, 16_000L), l.filter { it.installTag == SafeBackup.installTag("new-install") }
                .map { it.createdAt }.sortedDescending())
        }
        root.deleteRecursively()
    }

    @Test
    fun listAllReportsUnreadablePlace() {
        val broken = object : SafeSync.Place {
            override val where = SafeBackup.Where.DRIVE
            override fun list(): List<SafeBackup.Stored> = throw IOException("offline")
            override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int) = throw IOException()
            override fun download(s: SafeBackup.Stored, out: OutputStream) = Unit
            override fun delete(s: SafeBackup.Stored) = Unit
        }
        val root = Files.createTempDirectory("sync").toFile()
        val (all, errs) = SafeSync.listAll(listOf(DirPlace(root), broken))
        assertTrue(all.isEmpty())
        assertFalse(errs.isEmpty())
        root.deleteRecursively()
    }
}
