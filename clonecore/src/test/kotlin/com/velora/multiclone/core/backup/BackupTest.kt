package com.velora.multiclone.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupTest {
    private fun manifest(clones: List<BackupManifest.Entry>, createdAt: Long = 1_766_000_000_000) = BackupManifest(
        appVersionName = "0.2.7",
        appVersionCode = 10,
        createdAt = createdAt,
        device = BackupManifest.Device("samsung", "SM-A266B", 37, "inst-1"),
        kind = BackupManifest.KIND_MANUAL,
        clones = clones,
    )

    private fun tmp(): File = Files.createTempDirectory("hmz").toFile()

    // ---- manifest ----

    @Test
    fun manifestRoundTrip() {
        val m = manifest(
            listOf(
                BackupManifest.Entry("com.whatsapp", 0, "واتس‌اپ", "کار \"اصلی\"\n", "2.24", 242, 10, 2048),
                BackupManifest.Entry("org.telegram.messenger", 3, "Telegram", null, null, null, 0, 0),
            )
        )
        val parsed = BackupManifest.parse(m.toJson())
        assertEquals(m, parsed)
        assertEquals(2048L, parsed.totalBytes)
    }

    @Test
    fun manifestIgnoresUnknownFields() {
        val json = """{"format":"hamzad-backup","formatVersion":1,"createdAt":5,"future":{"x":[1,2.5,true,null]},
            "clones":[{"package":"com.a.b","slot":2,"extra":"y"}]}"""
        val m = BackupManifest.parse(json)
        assertEquals(1, m.clones.size)
        assertEquals("com.a.b", m.clones[0].appLabel)
        assertEquals("?", m.appVersionName)
    }

    @Test
    fun manifestRejectsBadInput() {
        val bad = listOf(
            "not json",
            """{"format":"other","formatVersion":1,"createdAt":1,"clones":[]}""",
            """{"format":"hamzad-backup","createdAt":1,"clones":[]}""",
            """{"format":"hamzad-backup","formatVersion":1,"createdAt":1,"clones":[{"package":"../x","slot":0}]}""",
            """{"format":"hamzad-backup","formatVersion":1,"createdAt":1,"clones":[{"package":"com.a.b","slot":-1}]}""",
            """{"format":"hamzad-backup","formatVersion":1,"createdAt":1,"clones":[{"package":"com.a.b","slot":0},{"package":"com.a.b","slot":0}]}""",
        )
        for (j in bad) {
            try {
                BackupManifest.parse(j); fail("accepted: $j")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun manifestNewerFormatIsReported() {
        try {
            BackupManifest.parse("""{"format":"hamzad-backup","formatVersion":99,"createdAt":1,"clones":[]}""")
            fail()
        } catch (e: BackupManifest.NewerFormat) {
            assertEquals(99, e.version)
        }
    }

    @Test
    fun summaryPropertiesRoundTrip() {
        val s = manifest(listOf(BackupManifest.Entry("com.a.b", 0, "A"))).summary()
        val p = s.toProperties()
        p.forEach { (k, v) -> assertTrue("$k too long", (k + v).toByteArray().size < 124) }
        assertEquals(s, BackupSummary.fromProperties(p))
        assertNull(BackupSummary.fromProperties(mapOf("other" to "1")))
    }

    @Test
    fun jsonEscapes() {
        val s = "a\"b\\c\u0001\u2028د"
        assertEquals(s, MiniJson.parse(MiniJson.write(s)))
        assertEquals(listOf(1L, -2L, 3.5, true, null, "x"), MiniJson.parse("""[1,-2,3.5,true,null,"x"]"""))
    }

    // ---- encryption ----

    private fun encrypt(data: ByteArray, spec: BackupCrypto.KeySpec, chunk: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        BackupCrypto.encrypt(bos, spec, chunk).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun decrypt(file: ByteArray, spec: BackupCrypto.KeySpec?): ByteArray =
        BackupCrypto.decrypt(ByteArrayInputStream(file)) { spec }.use { it.readBytes() }

    @Test
    fun encryptionRoundTripAccountKey() {
        val key = BackupCrypto.newKey()
        for (size in listOf(0, 1, 99, 100, 101, 1000, 12345)) {
            val data = BackupCrypto.randomBytes(size)
            val enc = encrypt(data, BackupCrypto.KeySpec.Account(key), 100)
            assertArrayEquals("size $size", data, decrypt(enc, BackupCrypto.KeySpec.Account(key)))
            val info = BackupCrypto.peekHeader(ByteArrayInputStream(enc))
            assertEquals(BackupCrypto.HeaderInfo.Account(BackupCrypto.keyIdHex(key)), info)
        }
    }

    @Test
    fun encryptionRoundTripPassphrase() {
        val data = "سلام همزاد".repeat(500).toByteArray()
        val enc = encrypt(data, BackupCrypto.KeySpec.Passphrase("رمز خوب".toCharArray(), 10_000), 256)
        assertArrayEquals(data, decrypt(enc, BackupCrypto.KeySpec.Passphrase("رمز خوب".toCharArray())))
        try {
            decrypt(enc, BackupCrypto.KeySpec.Passphrase("wrong".toCharArray()))
            fail("wrong passphrase accepted")
        } catch (e: IOException) {
            assertTrue(BackupCrypto.isWrongKey(e))
        }
    }

    @Test
    fun wrongAccountKeyIsDetectedFromHeader() {
        val enc = encrypt(ByteArray(10), BackupCrypto.KeySpec.Account(BackupCrypto.newKey()), 100)
        try {
            decrypt(enc, BackupCrypto.KeySpec.Account(BackupCrypto.newKey()))
            fail()
        } catch (e: Exception) {
            assertTrue(BackupCrypto.isWrongKey(e))
        }
    }

    @Test
    fun tamperingAndTruncationAreDetected() {
        val key = BackupCrypto.newKey()
        val data = BackupCrypto.randomBytes(1000)
        val enc = encrypt(data, BackupCrypto.KeySpec.Account(key), 100)
        // Flip one byte in every position past the header: always rejected.
        for (pos in listOf(30, 60, enc.size / 2, enc.size - 1)) {
            val t = enc.copyOf()
            t[pos] = (t[pos].toInt() xor 1).toByte()
            try {
                decrypt(t, BackupCrypto.KeySpec.Account(key)); fail("tamper at $pos accepted")
            } catch (e: IOException) {
                // expected
            }
        }
        // Cut off the last chunk(s), at a chunk boundary and in the middle.
        for (cut in listOf(enc.size - 1, enc.size - (100 + 16 + 5) + 0, enc.size - 50)) {
            try {
                decrypt(enc.copyOf(cut), BackupCrypto.KeySpec.Account(key)); fail("truncated to $cut accepted")
            } catch (e: IOException) {
                // expected
            }
        }
        // Trailing garbage.
        try {
            decrypt(enc + byteArrayOf(1), BackupCrypto.KeySpec.Account(key)); fail()
        } catch (e: IOException) {
            // expected
        }
    }

    @Test
    fun notABackupFile() {
        try {
            decrypt("PK\u0003\u0004 hello".toByteArray(), null); fail()
        } catch (e: BackupCrypto.CorruptBackup) {
            // expected
        }
    }

    @Test
    fun keyEnvelopes() {
        val key = BackupCrypto.newKey()
        val plain = KeyEnvelope.parse(KeyEnvelope.plain(key).toJson())
        assertFalse(plain.needsPassphrase)
        assertArrayEquals(key, plain.open())
        val wrapped = KeyEnvelope.parse(KeyEnvelope.withPassphrase(key, "pass".toCharArray(), 10_000).toJson())
        assertTrue(wrapped.needsPassphrase)
        assertNull(wrapped.plainKey)
        assertFalse(wrapped.toJson().contains(java.util.Base64.getEncoder().encodeToString(key)))
        assertArrayEquals(key, wrapped.open("pass".toCharArray()))
        assertEquals(plain.keyIdHex, wrapped.keyIdHex)
        try {
            wrapped.open("nope".toCharArray()); fail()
        } catch (e: BackupCrypto.WrongKey) {
            // expected
        }
    }

    // ---- archive ----

    private fun write(f: File, text: String) {
        f.parentFile.mkdirs(); f.writeText(text)
    }

    @Test
    fun archiveRoundTripThroughEncryption() {
        val src = tmp()
        val data = File(src, "data"); val de = File(src, "de"); val ext = File(src, "ext")
        write(File(data, "shared_prefs/a.xml"), "<map/>")
        write(File(data, "databases/x.db"), "DB".repeat(10_000))
        write(File(data, "cache/junk"), "skip me")
        write(File(data, "code_cache/junk"), "skip me")
        write(File(data, "no_backup/id"), "device bound")
        File(data, "files/empty").mkdirs()
        write(File(de, "files/de.txt"), "de")
        write(File(ext, "files/game.sav"), "save")
        write(File(ext, "cache/c"), "skip")
        runCatching { Files.createSymbolicLink(File(data, "lib").toPath(), File("/").toPath()) }

        val entry = BackupManifest.Entry("com.game.x", 2, "Game", "من")
        val source = BackupArchive.Source(
            entry, mapOf(BackupArchive.PART_DATA to data, BackupArchive.PART_DE to de, BackupArchive.PART_EXT to ext)
        )
        val stats = BackupArchive.scan(source)
        assertEquals(4L, stats.files)
        val m = manifest(listOf(entry.copy(files = stats.files, bytes = stats.bytes)))

        val key = BackupCrypto.newKey()
        val enc = ByteArrayOutputStream()
        BackupCrypto.encrypt(enc, BackupCrypto.KeySpec.Account(key), 4096).use { BackupArchive.write(it, m, listOf(source)) }

        // Manifest alone.
        val onlyManifest = BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Account(key) }
            .use { BackupArchive.readManifest(it) }
        assertEquals(m, onlyManifest)

        // Full extract into a new place.
        val dst = tmp()
        val (m2, written) = BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Account(key) }
            .use { input -> BackupArchive.extract(input, { _, part -> File(dst, part) }) }
        assertEquals(m, m2)
        assertEquals(4L, written[entry.key])
        assertEquals("<map/>", File(dst, "data/shared_prefs/a.xml").readText())
        assertEquals("DB".repeat(10_000), File(dst, "data/databases/x.db").readText())
        assertEquals("de", File(dst, "de/files/de.txt").readText())
        assertEquals("save", File(dst, "ext/files/game.sav").readText())
        assertTrue(File(dst, "data/files/empty").isDirectory)
        assertFalse(File(dst, "data/cache").exists())
        assertFalse(File(dst, "data/code_cache").exists())
        assertFalse(File(dst, "data/no_backup").exists())
        assertFalse(File(dst, "data/lib").exists())
        assertFalse(File(dst, "ext/cache").exists())
    }

    @Test
    fun extractKeepsOtherFilesAndSkipsUnselected() {
        val dst = tmp()
        write(File(dst, "data/keep.txt"), "local")
        val zip = ByteArrayOutputStream()
        val m = manifest(listOf(BackupManifest.Entry("com.a.b", 0, "A"), BackupManifest.Entry("com.c.d", 1, "C")))
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write(m.toJson().toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("clones/com.a.b@0/data/new.txt")); z.write("new".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("clones/com.c.d@1/data/other.txt")); z.write("x".toByteArray()); z.closeEntry()
        }
        BackupArchive.extract(ByteArrayInputStream(zip.toByteArray()), { k, part -> if (k == "com.a.b@0") File(dst, part) else null })
        assertEquals("local", File(dst, "data/keep.txt").readText())
        assertEquals("new", File(dst, "data/new.txt").readText())
        assertFalse(File(dst, "data/other.txt").exists())
    }

    @Test
    fun unsafeEntryNamesAreRejected() {
        val bad = listOf(
            "clones/com.a.b@0/data/../../evil",
            "clones/com.a.b@0/data/./x",
            "clones/com.a.b@0/other/x",
            "clones/../x/data/y",
            "clones/com.a.b@x/data/y",
            "clones/com.a.b@0/data/a\\..\\b",
            "evil.txt",
            "clones/com.a.b@0/data//x",
        )
        for (n in bad) {
            try {
                BackupArchive.parseEntryName(n); fail("accepted $n")
            } catch (e: BackupArchive.BadArchive) {
                // expected
            }
        }
        assertEquals(
            BackupArchive.EntryName("com.a.b@0", "data", "files/x.txt", false),
            BackupArchive.parseEntryName("clones/com.a.b@0/data/files/x.txt"),
        )
    }

    @Test
    fun archiveWithoutManifestFirstIsRejected() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { z ->
            z.putNextEntry(ZipEntry("clones/com.a.b@0/data/x")); z.write(1); z.closeEntry()
        }
        try {
            BackupArchive.readManifest(ByteArrayInputStream(zip.toByteArray())); fail()
        } catch (e: BackupArchive.BadArchive) {
            // expected
        }
    }

    // ---- planning ----

    private fun remote(id: String, at: Long, clones: Int, kind: String = BackupManifest.KIND_AUTO, inst: String = "i1") =
        BackupPlanner.Remote(id, BackupSummary(1, "0.2.5", at, "M", inst, kind, clones))

    @Test
    fun latestRestorableSkipsEmptyBackups() {
        val list = listOf(remote("a", 10, 3), remote("b", 30, 0), remote("c", 20, 1, BackupManifest.KIND_MANUAL))
        assertEquals("c", BackupPlanner.latestRestorable(list)?.id)
        assertNull(BackupPlanner.latestRestorable(listOf(remote("x", 1, 0))))
        assertFalse(BackupPlanner.shouldRunAuto(0))
    }

    @Test
    fun pruneOnlyOwnAutoBackups() {
        val list = listOf(
            remote("a1", 1, 1), remote("a2", 2, 1), remote("a3", 3, 1), remote("a4", 4, 1), remote("a5", 5, 1),
            remote("m1", 0, 1, BackupManifest.KIND_MANUAL),
            remote("o1", 0, 1, inst = "other"),
        )
        assertEquals(listOf("a2", "a1"), BackupPlanner.autoBackupsToPrune(list, "i1").map { it.id })
    }

    @Test
    fun restorePlanAndSteps() {
        val e = listOf(
            BackupManifest.Entry("com.a.b", 0, "A"),
            BackupManifest.Entry("com.a.b", 1, "A"),
            BackupManifest.Entry("com.c.d", 0, "C"),
            BackupManifest.Entry("com.gone.x", 0, "G"),
        )
        val existing = mapOf("com.a.b" to setOf(0, 2))
        val plan = BackupPlanner.plan(e, existing, setOf("com.a.b", "com.c.d"))
        assertEquals(
            listOf(BackupPlanner.Action.CONFLICT, BackupPlanner.Action.RESTORE, BackupPlanner.Action.RESTORE, BackupPlanner.Action.MISSING_APP),
            plan.map { it.action },
        )
        val asNew = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.AS_NEW_COPY)
        // Conflict on slot 0 goes to the lowest slot free after 0, 2 (existing) and 1 (restored).
        assertEquals(listOf(3 to false, 1 to false, 0 to false), asNew.map { it.targetSlot to it.replace })
        val skip = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.SKIP)
        assertEquals(2, skip.size)
        val replace = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.REPLACE)
        assertEquals(0 to true, replace[0].targetSlot to replace[0].replace)
    }

    // ---- full restore: software keystore blobs (format 2) ----

    @Test
    fun keysBlobRoundTripThroughKeyEnvelopeAndEncryption() {
        val src = tmp()
        val data = File(src, "data")
        write(File(data, "files/session.bin"), "ciphertext")
        val softKeys = ByteArray(3000) { (it * 7).toByte() }
        val entry = BackupManifest.Entry("com.hark.android", 1, "Hark", fullRestore = true, softKeys = 2)
        val source = BackupArchive.Source(entry, mapOf(BackupArchive.PART_DATA to data), mapOf(BackupArchive.KEYS_FILE to softKeys))
        val st = BackupArchive.scan(source)
        val m = manifest(listOf(entry.copy(files = st.files, bytes = st.bytes)))
            .copy(formatVersion = BackupManifest.versionFor(hasKeys = true))
        assertEquals(2, m.formatVersion)

        // the account key as a new phone gets it: from the key file in Drive, behind the passphrase
        val key = BackupCrypto.newKey()
        val env = KeyEnvelope.parse(KeyEnvelope.withPassphrase(key, "pw".toCharArray(), iterations = 1000).toJson())
        val enc = ByteArrayOutputStream()
        BackupCrypto.encrypt(enc, BackupCrypto.KeySpec.Account(key), 1024).use { BackupArchive.write(it, m, listOf(source)) }
        // the key list never appears in the clear in the backup file
        assertFalse(String(enc.toByteArray(), Charsets.ISO_8859_1).contains("softkeys"))

        val opened = env.open("pw".toCharArray())
        val dst = tmp()
        val blobs = HashMap<String, ByteArray>()
        val (m2, written) = BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Account(opened) }
            .use { input ->
                BackupArchive.extract(input, { _, part -> File(dst, part) }, onBlob = { k, name, bytes -> blobs["$k/$name"] = bytes })
            }
        assertEquals(m, m2)
        assertTrue(m2.clones[0].fullRestore)
        assertEquals(2, m2.clones[0].softKeys)
        assertEquals(1L, written[entry.key])
        assertArrayEquals(softKeys, blobs["com.hark.android@1/softkeys.bin"])
        assertFalse("keys are never written as a file", File(dst, "keys").exists())
        assertEquals("ciphertext", File(dst, "data/files/session.bin").readText())
    }

    @Test
    fun backupsWithoutKeysStayFormat1AndOldEntriesParse() {
        assertEquals(1, BackupManifest.versionFor(hasKeys = false))
        val m = manifest(listOf(BackupManifest.Entry("com.a.b", 0, "A"))).copy(formatVersion = 1)
        assertFalse(m.toJson().contains("fullRestore"))
        val p = BackupManifest.parse(m.toJson())
        assertFalse(p.clones[0].fullRestore)
        assertEquals(0, p.clones[0].softKeys)
        assertEquals(
            BackupArchive.EntryName("com.a.b@0", "keys", "softkeys.bin", false),
            BackupArchive.parseEntryName("clones/com.a.b@0/keys/softkeys.bin"),
        )
        for (bad in listOf("clones/com.a.b@0/keys/a/b", "clones/com.a.b@0/keys/x/")) {
            try {
                BackupArchive.parseEntryName(bad); fail("accepted $bad")
            } catch (e: BackupArchive.BadArchive) {
                // expected
            }
        }
    }

    @Test
    fun accountsBlobAndFlagSurviveTheArchive() {
        val data = tmp()
        write(File(data, "files/tgnet.dat"), "session")
        val entry = BackupManifest.Entry("org.telegram.messenger", 1, "Telegram", accounts = true, fullRestore = true, softKeys = 2)
        val accounts = byteArrayOf(0x48, 0x5a, 0x41, 0x43, 1, 2, 3)
        val keys = byteArrayOf(9, 8, 7)
        val source = BackupArchive.Source(
            entry, mapOf(BackupArchive.PART_DATA to data),
            mapOf(BackupArchive.KEYS_FILE to keys, BackupArchive.ACCOUNTS_FILE to accounts),
        )
        val m = manifest(listOf(entry))
        assertEquals(m, BackupManifest.parse(m.toJson()))
        assertTrue(BackupManifest.parse(m.toJson()).clones.single().accounts)
        val key = BackupCrypto.newKey()
        val enc = ByteArrayOutputStream()
        BackupCrypto.encrypt(enc, BackupCrypto.KeySpec.Account(key), 4096).use { BackupArchive.write(it, m, listOf(source)) }
        val blobs = HashMap<String, ByteArray>()
        val dst = tmp()
        BackupCrypto.decrypt(ByteArrayInputStream(enc.toByteArray())) { BackupCrypto.KeySpec.Account(key) }.use { input ->
            BackupArchive.extract(input, { _, part -> File(dst, part) }, onBlob = { k, name, bytes ->
                assertEquals(entry.key, k)
                blobs[name] = bytes
            })
        }
        assertArrayEquals(accounts, blobs[BackupArchive.ACCOUNTS_FILE])
        assertArrayEquals(keys, blobs[BackupArchive.KEYS_FILE])
        assertEquals("session", File(dst, "data/files/tgnet.dat").readText())
        // a manifest without the flag (older backups) reads as "no accounts"
        assertFalse(BackupManifest.parse(manifest(listOf(BackupManifest.Entry("a.b", 0, "A"))).toJson()).clones.single().accounts)
    }
}
