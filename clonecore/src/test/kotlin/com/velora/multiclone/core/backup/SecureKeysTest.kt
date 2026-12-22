package com.velora.multiclone.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 0.2.9 final: Argon2id recovery code, keyring, key file that never holds a usable key. */
class SecureKeysTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // vectors computed with the reference implementation (argon2-cffi / libargon2, Argon2id v1.3)
    @Test
    fun argon2idKnownAnswers() {
        assertEquals(
            "6164c739a04e17de34a80bee65c6a58f4b8a240cbf5652f4a79e35ae02b7c616",
            hex(Argon2Kdf.derive("password".toByteArray(), "somesaltsomesalt".toByteArray(), Argon2Kdf.Params(64, 3, 1))),
        )
        assertEquals(
            "6778bf5bd24e4d42e1cabcfa2ec7061e19ac8e75b2170560fee4d9daf2f62e1d",
            hex(Argon2Kdf.derive("ABCD-EFGH".toByteArray(), ByteArray(16) { it.toByte() }, Argon2Kdf.Params())),
        )
        assertEquals(64 * 1024, Argon2Kdf.MEMORY_KIB)
        assertTrue(Argon2Kdf.ITERATIONS >= 3)
    }

    @Test
    fun recoveryCodes() {
        val a = RecoveryCode.generate()
        val b = RecoveryCode.generate()
        assertFalse(a == b)
        assertEquals(29, a.length) // 24 + 5 dashes
        val norm = RecoveryCode.normalize(a.toCharArray())!!
        assertEquals(24, norm.length)
        assertEquals(norm, RecoveryCode.normalize(a.lowercase().replace("-", " ").toCharArray()))
        assertEquals("0000111122223333444455AB", RecoveryCode.normalize("oooo-iiii-2222-3333-4444-55ab".toCharArray()))
        assertEquals("01234567890123456789ABCD", RecoveryCode.normalize("۰۱۲۳۴۵۶۷۸۹0123456789abcd".toCharArray()))
        assertNull(RecoveryCode.normalize("too-short".toCharArray()))
        assertNull(RecoveryCode.normalize("UUUU-UUUU-UUUU-UUUU-UUUU-UUUU".toCharArray()))
    }

    private val fast = Argon2Kdf.Params(64, 3, 1)

    @Test
    fun keyFileHoldsNoUsableKey() {
        val legacy = BackupCrypto.newKey()
        val ring = Keyring.new().let { Keyring(listOf(legacy) + it.keys, it.currentId) }
        val code = RecoveryCode.generate()
        val env = SecureEnvelope.create(ring, blockStore = false, recoveryCode = code.toCharArray(), now = 5, params = fast)
        val json = env.toJson()
        for (k in ring.keys) {
            assertFalse("raw key in the key file", json.contains(Keyring.b64(k)))
            assertFalse("hex key in the key file", json.contains(hex(k)))
        }
        val parsed = SecureEnvelope.parse(json)
        assertTrue(parsed.needsRecoveryCode)
        val opened = parsed.openWithCode(code.lowercase().toCharArray())
        assertEquals(ring.currentId, opened.currentId)
        assertArrayEquals(legacy, opened.byId(BackupCrypto.keyIdHex(legacy)))
        try {
            parsed.openWithCode(RecoveryCode.generate().toCharArray()); fail("wrong code accepted")
        } catch (e: BackupCrypto.WrongKey) {
            // expected
        }
        // the ids cannot be swapped: AAD
        val tampered = parsed.copy(currentId = BackupCrypto.keyIdHex(legacy))
        try {
            tampered.openWithCode(code.toCharArray()); fail("tampered key file accepted")
        } catch (e: BackupCrypto.WrongKey) {
            // expected
        }
    }

    @Test
    fun blockStoreEnvelopeHasNoKeyMaterialAtAll() {
        val ring = Keyring.new()
        val env = SecureEnvelope.parse(SecureEnvelope.create(ring, blockStore = true, recoveryCode = null).toJson())
        assertTrue(env.blockStore)
        assertNull(env.recovery)
        assertFalse(env.needsRecoveryCode)
        assertTrue(env.matches(Keyring.parse(ring.serialize())))
        assertFalse(env.matches(Keyring.new()))
        assertFalse(SecureEnvelope.create(ring, true, null).toJson().contains(Keyring.b64(ring.current)))
    }

    @Test
    fun keyringRoundTripAndRules() {
        val r = Keyring.new()
        val k2 = BackupCrypto.newKey()
        val r2 = r.with(k2, makeCurrent = true)
        assertEquals(BackupCrypto.keyIdHex(k2), r2.currentId)
        assertEquals(2, r2.keys.size)
        assertEquals(2, r2.with(k2, makeCurrent = false).keys.size)
        val p = Keyring.parse(r2.serialize())
        assertEquals(r2.ids, p.ids)
        try { Keyring.parse("{}".toByteArray()); fail() } catch (e: BackupCrypto.CorruptBackup) { }
        try { Keyring.parse("not json".toByteArray()); fail() } catch (e: BackupCrypto.CorruptBackup) { }
    }

    private fun roundTrip(data: ByteArray, enc: BackupCrypto.KeySpec, dec: BackupCrypto.KeySpec): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(out, enc, 100).use { it.write(data) }
        return BackupCrypto.decrypt(ByteArrayInputStream(out.toByteArray())) { dec }.readBytes()
    }

    @Test
    fun filesWithTheRingAndWithARecoveryCode() {
        val data = ByteArray(1000) { (it * 7).toByte() }
        val legacy = BackupCrypto.newKey()
        val ring = Keyring(listOf(legacy), BackupCrypto.keyIdHex(legacy)).with(BackupCrypto.newKey(), makeCurrent = true)
        // new files: current key; old files (legacy key) open with the same ring
        assertArrayEquals(data, roundTrip(data, BackupCrypto.KeySpec.Ring(ring), BackupCrypto.KeySpec.Ring(ring)))
        assertArrayEquals(data, roundTrip(data, BackupCrypto.KeySpec.Account(legacy), BackupCrypto.KeySpec.Ring(ring)))
        try {
            roundTrip(data, BackupCrypto.KeySpec.Account(BackupCrypto.newKey()), BackupCrypto.KeySpec.Ring(ring)); fail()
        } catch (e: BackupCrypto.WrongKey) { }
        // local file: recovery code, Argon2id parameters in the header
        val code = RecoveryCode.generate()
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(out, BackupCrypto.KeySpec.Recovery(code.toCharArray(), fast), 100).use { it.write(data) }
        val info = BackupCrypto.peekHeader(ByteArrayInputStream(out.toByteArray()))
        assertEquals(BackupCrypto.HeaderInfo.Recovery(fast), info)
        val back = BackupCrypto.decrypt(ByteArrayInputStream(out.toByteArray())) { BackupCrypto.KeySpec.Recovery(code.toCharArray()) }.readBytes()
        assertArrayEquals(data, back)
        try {
            BackupCrypto.decrypt(ByteArrayInputStream(out.toByteArray())) { BackupCrypto.KeySpec.Recovery(RecoveryCode.generate().toCharArray()) }.readBytes()
            fail("wrong code accepted")
        } catch (e: Exception) {
            assertTrue(BackupCrypto.isWrongKey(e) || e is java.io.IOException)
        }
        // older files (PBKDF2) still open
        assertArrayEquals(data, roundTrip(data, BackupCrypto.KeySpec.Passphrase("old".toCharArray(), 10_000), BackupCrypto.KeySpec.Passphrase("old".toCharArray())))
    }

    @Test
    fun drivePropertiesSayLittle() {
        val m = BackupManifest(
            appVersionName = "0.2.9", appVersionCode = 12, createdAt = 7,
            device = BackupManifest.Device("samsung", "SM-A266B", 37, "inst-1"),
            kind = BackupManifest.KIND_AUTO,
            clones = listOf(BackupManifest.Entry("com.hark.android", 0, "Hark")),
        )
        val p = m.summary().toPrivateProperties()
        assertFalse(p.values.any { it.contains("SM-A266B") || it.contains("hark") || it.contains("0.2.9") })
        val s = BackupSummary.fromProperties(p)
        assertNotNull(s)
        assertEquals(7L, s!!.createdAt)
        assertEquals("inst-1", s.installId)
        assertEquals(1, s.cloneCount)
    }
}
