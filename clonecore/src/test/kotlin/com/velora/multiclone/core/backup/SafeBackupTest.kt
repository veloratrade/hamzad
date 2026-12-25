package com.velora.multiclone.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 0.2.22 «پشتیبان رمزدار»: password crypto, manifest, names / pruning, restore plan, offer. */
class SafeBackupTest {
    private val fast = Argon2Kdf.Params(memoryKiB = 256, iterations = 1, parallelism = 1)
    private val pw = "رمز خوب ۱۲۳۴".toCharArray()

    private fun enc(data: ByteArray, spec: BackupCrypto.KeySpec, chunk: Int = 64): ByteArray {
        val bo = ByteArrayOutputStream()
        BackupCrypto.encrypt(bo, spec, chunk).use { it.write(data) }
        return bo.toByteArray()
    }

    private fun dec(file: ByteArray, spec: BackupCrypto.KeySpec?): ByteArray =
        BackupCrypto.decrypt(ByteArrayInputStream(file)) { spec }.use { it.readBytes() }

    private val data = ByteArray(1000) { (it * 31 % 251).toByte() }

    // ---- crypto ----

    @Test
    fun passwordRoundTrip() {
        val f = enc(data, BackupCrypto.KeySpec.Password(pw, fast, "اسم گربه"))
        assertArrayEquals(data, dec(f, BackupCrypto.KeySpec.Password(pw.copyOf(), fast)))
        val info = BackupCrypto.peekHeader(ByteArrayInputStream(f)) as BackupCrypto.HeaderInfo.Password
        assertEquals("اسم گربه", info.hint)
        assertEquals(fast, info.params)
    }

    @Test
    fun persianAndAsciiDigitsAreTheSamePassword() {
        val f = enc(data, BackupCrypto.KeySpec.Password(pw, fast))
        assertArrayEquals(data, dec(f, BackupCrypto.KeySpec.Password("رمز خوب 1234".toCharArray(), fast)))
        // Arabic yeh typed for Persian yeh
        val g = enc(data, BackupCrypto.KeySpec.Password("کلید یک ۹۹۹۹".toCharArray(), fast))
        assertArrayEquals(data, dec(g, BackupCrypto.KeySpec.Password("كليد يك 9999".toCharArray(), fast)))
    }

    @Test
    fun wrongPasswordFailsCleanlyBeforeData() {
        val f = enc(data, BackupCrypto.KeySpec.Password(pw, fast))
        try {
            dec(f, BackupCrypto.KeySpec.Password("another password".toCharArray(), fast))
            fail("opened with a wrong password")
        } catch (e: Exception) {
            assertTrue(BackupCrypto.isWrongKey(e))
            assertEquals("wrong password", e.message)
        }
        // no key at all / another kind of key
        for (spec in listOf(null, BackupCrypto.KeySpec.Account(ByteArray(32)), BackupCrypto.KeySpec.Recovery("x".toCharArray()))) {
            try { dec(f, spec); fail() } catch (e: Exception) { assertTrue(BackupCrypto.isWrongKey(e)) }
        }
    }

    @Test
    fun tamperedChunkIsDamagedNotWrongPassword() {
        val f = enc(data, BackupCrypto.KeySpec.Password(pw, fast), chunk = 64)
        val t = f.copyOf(); t[t.size - 40] = (t[t.size - 40].toInt() xor 1).toByte()
        try { dec(t, BackupCrypto.KeySpec.Password(pw, fast)); fail() } catch (e: Exception) {
            assertFalse(BackupCrypto.isWrongKey(e))
            assertTrue(e is BackupCrypto.CorruptBackup)
        }
        // truncated
        try { dec(f.copyOf(f.size - 10), BackupCrypto.KeySpec.Password(pw, fast)); fail() } catch (e: Exception) {
            assertTrue(e is BackupCrypto.CorruptBackup)
        }
    }

    @Test
    fun tamperedHintOrSaltFails() {
        val f = enc(data, BackupCrypto.KeySpec.Password(pw, fast, "hint"))
        val hintAt = String(f, Charsets.ISO_8859_1).indexOf("hint")
        assertTrue(hintAt > 0)
        val t = f.copyOf(); t[hintAt] = 'H'.code.toByte()
        // the hint is part of the authenticated header: the first chunk no longer opens
        try { dec(t, BackupCrypto.KeySpec.Password(pw, fast)); fail() } catch (e: Exception) { assertTrue(BackupCrypto.isWrongKey(e) || e is BackupCrypto.CorruptBackup) }
        val s = f.copyOf(); s[6 + 12] = (s[6 + 12].toInt() xor 1).toByte() // first salt byte
        try { dec(s, BackupCrypto.KeySpec.Password(pw, fast)); fail() } catch (e: Exception) { assertTrue(BackupCrypto.isWrongKey(e)) }
    }

    @Test
    fun cachedDerivedKeyEncryptsAndOpensWithoutThePassword() {
        val d = PasswordKey.derive(pw, params = fast)
        val f1 = enc(data, BackupCrypto.KeySpec.PasswordKey(d, null))
        val f2 = enc(data, BackupCrypto.KeySpec.PasswordKey(d, null))
        assertFalse(f1.contentEquals(f2)) // random nonce prefix per file
        assertArrayEquals(data, dec(f1, BackupCrypto.KeySpec.PasswordKey(d)))
        assertArrayEquals(data, dec(f2, BackupCrypto.KeySpec.Password(pw, fast)))
        val restored = PasswordKey.Derived.decode(d.encode())!!
        assertArrayEquals(data, dec(f1, BackupCrypto.KeySpec.PasswordKey(restored)))
        // a key of another password (new salt) does not open it
        val other = PasswordKey.derive(pw, params = fast)
        try { dec(f1, BackupCrypto.KeySpec.PasswordKey(other)); fail() } catch (e: Exception) { assertTrue(BackupCrypto.isWrongKey(e)) }
        assertNull(PasswordKey.Derived.decode(ByteArray(5)))
    }

    @Test
    fun passwordIsNotInTheFile() {
        val f = enc("secret-token-abc".toByteArray(), BackupCrypto.KeySpec.Password("hunter2hunter2".toCharArray(), fast))
        val s = String(f, Charsets.ISO_8859_1)
        assertFalse(s.contains("hunter2"))
        assertFalse(s.contains("secret-token"))
    }

    @Test
    fun defaultArgonParamsAreStrong() {
        val p = Argon2Kdf.Params()
        assertTrue(p.memoryKiB >= 64 * 1024 && p.iterations >= 3)
    }

    @Test
    fun passwordRules() {
        assertEquals(PasswordKey.Problem.TOO_SHORT, PasswordKey.validate("1234567".toCharArray()))
        assertNull(PasswordKey.validate("12345678".toCharArray(), "۱۲۳۴۵۶۷۸".toCharArray()))
        assertEquals(PasswordKey.Problem.MISMATCH, PasswordKey.validate("12345678".toCharArray(), "12345679".toCharArray()))
        assertEquals(PasswordKey.Problem.HINT_IS_PASSWORD, PasswordKey.validate("abcdefgh".toCharArray(), null, "it is abcdefgh"))
        assertNull(PasswordKey.validate("abcdefgh".toCharArray(), null, "my cat"))
        assertNull(PasswordKey.cleanHint("   "))
        val long = PasswordKey.cleanHint("ب".repeat(200))!!
        assertTrue(long.toByteArray().size <= PasswordKey.MAX_HINT_BYTES)
    }

    // ---- manifest ----

    @Test
    fun manifestKeepsAccountTypesAndOlderReadersIgnoreThem() {
        val m = BackupManifest(
            appVersionName = "0.2.22", appVersionCode = 25, createdAt = 5,
            device = BackupManifest.Device("x", "y", 35, "inst"),
            clones = listOf(BackupManifest.Entry("com.a.b", 1, "A", "کار", "1.0", 3, accounts = true, accountTypes = listOf("com.a.account"))),
        )
        val p = BackupManifest.parse(m.toJson())
        assertEquals(m, p)
        assertEquals(listOf("com.a.account"), p.clones[0].accountTypes)
        val old = BackupManifest.parse("""{"format":"hamzad-backup","formatVersion":1,"createdAt":5,"clones":[{"package":"com.a.b","slot":0}]}""")
        assertTrue(old.clones[0].accountTypes.isEmpty())
    }

    // ---- full archive round trip with a password (what the phone writes and restores) ----

    @Test
    fun archiveRoundTripWithPassword() {
        val root = Files.createTempDirectory("safe").toFile()
        val data0 = File(root, "d0").apply { mkdirs() }
        File(data0, "shared_prefs").mkdirs(); File(data0, "shared_prefs/mail_login.xml").writeText("<token>abc</token>")
        File(data0, "databases").mkdirs(); File(data0, "databases/mail.db").writeBytes(ByteArray(3000) { 7 })
        File(data0, "cache").mkdirs(); File(data0, "cache/skip.tmp").writeText("x")
        val e = BackupManifest.Entry("com.velora.mcsmoke", 0, "Probe", accounts = true, accountTypes = listOf("com.velora.mcsmoke.account"))
        val src = BackupArchive.Source(e, mapOf(BackupArchive.PART_DATA to data0), mapOf(BackupArchive.ACCOUNTS_FILE to byteArrayOf(1, 2, 3)))
        val m = BackupManifest(appVersionName = "0.2.22", appVersionCode = 25, createdAt = 9,
            device = BackupManifest.Device("g", "e", 35, "inst"), clones = listOf(e))
        val bo = ByteArrayOutputStream()
        BackupCrypto.encrypt(bo, BackupCrypto.KeySpec.Password(pw, fast, null), 1024).use { BackupArchive.write(it, m, listOf(src)) }
        val file = bo.toByteArray()
        assertFalse(String(file, Charsets.ISO_8859_1).contains("token"))
        // manifest first (shown before choosing copies)
        val read = BackupCrypto.decrypt(ByteArrayInputStream(file)) { BackupCrypto.KeySpec.Password(pw, fast) }.use { BackupArchive.readManifest(it) }
        assertEquals(listOf("com.velora.mcsmoke.account"), read.clones[0].accountTypes)
        // restore into a FREE slot (slot 0 taken by a live copy here -> slot 1)
        val plan = SafeBackup.plan(read.clones, setOf(e.key), mapOf("com.velora.mcsmoke" to setOf(0)), setOf("com.velora.mcsmoke"))
        assertEquals(1, plan.steps.single().targetSlot)
        val out = File(root, "restored").apply { mkdirs() }
        var blob: ByteArray? = null
        BackupCrypto.decrypt(ByteArrayInputStream(file)) { BackupCrypto.KeySpec.Password(pw, fast) }.use { input ->
            BackupArchive.extract(input, { _, part -> if (part == BackupArchive.PART_DATA) out else null }, onBlob = { _, n, b ->
                if (n == BackupArchive.ACCOUNTS_FILE) blob = b
            })
        }
        assertEquals("<token>abc</token>", File(out, "shared_prefs/mail_login.xml").readText())
        assertEquals(3000L, File(out, "databases/mail.db").length())
        assertFalse(File(out, "cache/skip.tmp").exists())
        assertArrayEquals(byteArrayOf(1, 2, 3), blob)
        root.deleteRecursively()
    }

    // ---- names, pruning, lists ----

    @Test
    fun fileNamesParseAndForeignFilesAreIgnored() {
        val n = SafeBackup.fileName(1_766_700_000_000, "3F2a-77b1-xyz")
        assertTrue(n.startsWith("hamzad-safe-") && n.endsWith(".hmzb"))
        val s = SafeBackup.parseFile("id", n, 10)!!
        assertEquals(1_766_700_000_000, s.createdAt)
        assertEquals("3f2a77b1", s.installTag)
        assertNull(SafeBackup.parseFile("x", "photo.jpg", 1))
        assertNull(SafeBackup.parseFile("x", "hamzad-backup-20261225-101010.hmzb", 1))
        assertNull(SafeBackup.parseFile("x", "hamzad-safe-2026-bad.hmzb", 1))
    }

    @Test
    fun drivePropsRoundTripAndOnlyPasswordBackupsAreListed() {
        val p = SafeBackup.driveProps(77, "abcdef123456", 3)
        val s = SafeBackup.parseDrive("i", "hz-p-0011.bin", 5, p)!!
        assertEquals(77L, s.createdAt); assertEquals(3, s.cloneCount); assertEquals("abcdef12", s.installTag)
        assertNull(SafeBackup.parseDrive("i", "hz-b-0011.bin", 5, p)) // the account-key backups
        assertNull(SafeBackup.parseDrive("i", "hz-p-0011.bin", 5, mapOf("hmzCreated" to "1")))
    }

    @Test
    fun pruneOnlyThisInstallsOlderBackups() {
        val mine = (1..8).map { SafeBackup.Stored("m$it", "n$it", SafeBackup.Where.PHONE, it * 1000L, 1, "aaaaaaaa") }
        val old = (1..3).map { SafeBackup.Stored("o$it", "o$it", SafeBackup.Where.PHONE, it.toLong(), 1, "bbbbbbbb") }
        val gone = SafeBackup.toPrune(mine + old, "aaaaaaaa-1111", keep = 5)
        assertEquals(listOf("m3", "m2", "m1"), gone.map { it.id })
        // a fresh install (new id) never prunes the earlier phone's backups
        assertTrue(SafeBackup.toPrune(old, "cccccccc").isEmpty())
    }

    @Test
    fun mergedNewestFirst() {
        val a = SafeBackup.Stored("a", "a", SafeBackup.Where.PHONE, 5, 1, null)
        val b = SafeBackup.Stored("b", "b", SafeBackup.Where.DRIVE, 9, 1, null)
        assertEquals(listOf("b", "a"), SafeBackup.merged(listOf(a), listOf(b)).map { it.id })
    }

    // ---- restore plan ----

    private fun entry(pkg: String, slot: Int) = BackupManifest.Entry(pkg, slot, pkg)

    @Test
    fun restoreNeverOverwritesLiveCopies() {
        val es = listOf(entry("a", 0), entry("a", 1), entry("b", 0), entry("c", 0))
        val plan = SafeBackup.plan(es, es.map { it.key }.toSet(), mapOf("a" to setOf(0)), setOf("a", "b"))
        val bySrc = plan.steps.associate { it.entry.key to it.targetSlot }
        assertEquals(mapOf("a@0" to 2, "a@1" to 1, "b@0" to 0), bySrc)
        assertTrue(plan.steps.none { it.replace })
        assertEquals(listOf("c@0"), plan.missingApps.map { it.key })
        assertTrue(plan.noSlot.isEmpty())
    }

    @Test
    fun restoreOnlyChosenAndReportsNoSlot() {
        val es = listOf(entry("a", 0), entry("a", 1))
        val plan = SafeBackup.plan(es, setOf("a@0"), mapOf("a" to setOf(0, 1)), setOf("a"), maxPerApp = 2)
        assertTrue(plan.steps.isEmpty())
        assertEquals(listOf("a@0"), plan.noSlot.map { it.key })
        val empty = SafeBackup.plan(es, setOf("a@0", "a@1"), emptyMap(), setOf("a"))
        assertEquals(listOf(0, 1), empty.steps.map { it.targetSlot })
    }

    @Test
    fun firstRunOfferAndAutoReady() {
        assertTrue(SafeBackup.offerRestore(found = 2, phoneHasCopies = false, setUpHere = false, answered = false))
        assertFalse(SafeBackup.offerRestore(0, false, false, false))
        assertFalse(SafeBackup.offerRestore(2, true, false, false))
        assertFalse(SafeBackup.offerRestore(2, false, true, false))
        assertFalse(SafeBackup.offerRestore(2, false, false, true))
        assertTrue(SafeBackup.autoReady(hasKey = true, hasFolder = true, hasDrive = false, cloneCount = 1))
        assertFalse(SafeBackup.autoReady(true, false, false, 1))
        assertFalse(SafeBackup.autoReady(false, true, true, 1))
        assertFalse(SafeBackup.autoReady(true, true, true, 0))
        assertNotNull(SafeBackup.installTag(""))
    }
}
