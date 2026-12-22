package com.velora.multiclone.core.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 0.2.10: Drive escrow of the keyring (restore with the Google account alone). */
class EscrowTest {
    private val fast = Argon2Kdf.Params(64, 3, 1)
    private val K = KeySources.Source.CACHE
    private val B = KeySources.Source.BLOCK_STORE
    private val E = KeySources.Source.ESCROW
    private val C = KeySources.Source.RECOVERY_CODE

    @Test
    fun escrowOpensAfterParseWithoutBlockStoreOrCode() {
        val legacy = BackupCrypto.newKey()
        val ring = Keyring.new().let { Keyring(listOf(legacy) + it.keys, it.currentId) }
        // e.g. phone without screen lock, no code: the escrow alone is a valid place
        val env = SecureEnvelope.parse(SecureEnvelope.create(ring, blockStore = false, recoveryCode = null, escrow = true).toJson())
        assertTrue(env.hasEscrow)
        assertFalse(env.needsRecoveryCode)
        val opened = env.openWithEscrow()
        assertEquals(ring.currentId, opened.currentId)
        assertArrayEquals(legacy, opened.byId(BackupCrypto.keyIdHex(legacy)))
    }

    @Test
    fun noPlaceAtAllIsRefused() {
        try {
            SecureEnvelope.create(Keyring.new(), blockStore = false, recoveryCode = null, escrow = false); fail()
        } catch (e: IllegalArgumentException) { }
    }

    @Test
    fun upgradeKeepsCodeAndBlockStore() {
        val ring = Keyring.new()
        val code = RecoveryCode.generate()
        val old = SecureEnvelope.parse(SecureEnvelope.create(ring, blockStore = true, recoveryCode = code.toCharArray(), now = 7, params = fast).toJson())
        assertNull(old.escrow)
        assertTrue(KeySources.needsEscrow(old))
        val up = SecureEnvelope.parse(old.withEscrow(ring).toJson())
        assertFalse(KeySources.needsEscrow(up))
        assertTrue(up.blockStore)
        assertEquals(7L, up.createdAt)
        assertEquals(ring.currentId, up.openWithCode(code.toCharArray()).currentId)
        assertEquals(ring.currentId, up.openWithEscrow().currentId)
        // a keyring of another account cannot be escrowed into this key file
        try { old.withEscrow(Keyring.new()); fail() } catch (e: BackupCrypto.CorruptBackup) { }
    }

    @Test
    fun tamperedEscrowIsRefused() {
        val ring = Keyring.new()
        val env = SecureEnvelope.create(ring, blockStore = false, recoveryCode = null, escrow = true)
        val other = Keyring.new()
        val cases = listOf(
            "ids swapped" to env.copy(currentId = other.currentId, keyIds = other.ids),
            "ciphertext flipped" to env.copy(escrow = env.escrow!!.copy(ciphertext = env.escrow!!.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })),
            "other key" to env.copy(escrow = env.escrow!!.copy(key = BackupCrypto.newKey())),
            "short key" to env.copy(escrow = env.escrow!!.copy(key = ByteArray(5))),
        )
        for ((name, t) in cases) {
            try { t.openWithEscrow(); fail(name) } catch (e: BackupCrypto.CorruptBackup) { }
        }
        try { env.copy(escrow = null).openWithEscrow(); fail() } catch (e: BackupCrypto.WrongKey) { }
    }

    @Test
    fun olderAppKeyFileStillParses() {
        // 0.2.9-final key file (no escrow key at all)
        val ring = Keyring.new()
        val json = SecureEnvelope.create(ring, blockStore = true, recoveryCode = null).toJson()
        assertFalse(json.contains("escrow"))
        assertNull(SecureEnvelope.parse(json).escrow)
        try {
            SecureEnvelope.parse(json.replace("}\$".toRegex(), ",\"escrow\":{\"alg\":\"rot13\"}}")); fail()
        } catch (e: BackupCrypto.CorruptBackup) { }
    }

    @Test
    fun sourceOrderTable() {
        val ring = Keyring.new()
        val code = RecoveryCode.generate().toCharArray()
        val bs = SecureEnvelope.create(ring, blockStore = true, recoveryCode = null)
        val bsE = SecureEnvelope.create(ring, blockStore = true, recoveryCode = null, escrow = true)
        val codeOnly = SecureEnvelope.create(ring, blockStore = false, recoveryCode = code, params = fast)
        val all = SecureEnvelope.create(ring, blockStore = true, recoveryCode = code, params = fast, escrow = true)
        val table = listOf(
            Triple(bs, true, listOf(K, B)),
            Triple(bsE, true, listOf(K, B, E)),
            Triple(bsE, false, listOf(K, B, E)),
            Triple(codeOnly, true, listOf(K, B, C)),
            Triple(codeOnly, false, listOf(K, B)),
            Triple(all, true, listOf(K, B, E, C)),
            Triple(all, false, listOf(K, B, E)),
        )
        for ((i, row) in table.withIndex()) {
            assertEquals("row $i", row.third, KeySources.order(row.first, row.second))
        }
    }
}
