package com.velora.multiclone.core.backup

import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The account's backup key as stored in the user's Drive appDataFolder (file "hamzad-key.json").
 *
 * Zero-config default ([PROTECTION_NONE]): a random 256-bit key created on first backup and kept
 * next to the backups, so signing in with the same Google account on any phone is all it takes
 * to restore. It means the backups are only as private as the Google account itself (anyone who
 * can read this app's Drive folder can read both). The point of encrypting anyway: a backup file
 * copied out of Drive or exported to a local file is unreadable without the account.
 *
 * Optional ([PROTECTION_PASSPHRASE], off by default): the same key wrapped with
 * PBKDF2(passphrase) + AES-GCM; then the Google account alone is not enough.
 * Changing protection never changes the key, so older backups stay readable.
 */
data class KeyEnvelope(
    val keyIdHex: String,
    val protection: String,
    /** Base64 key (PROTECTION_NONE only). */
    val plainKey: String? = null,
    val iterations: Int = 0,
    val salt: String? = null,
    val nonce: String? = null,
    val wrapped: String? = null,
    val createdAt: Long = 0,
) {
    val needsPassphrase: Boolean get() = protection == PROTECTION_PASSPHRASE

    fun toJson(): String = MiniJson.write(
        linkedMapOf(
            "format" to FORMAT_NAME,
            "v" to 1,
            "keyId" to keyIdHex,
            "protection" to protection,
            "key" to plainKey,
            "kdf" to if (needsPassphrase) "PBKDF2WithHmacSHA256" else null,
            "iterations" to if (needsPassphrase) iterations else null,
            "salt" to salt,
            "nonce" to nonce,
            "wrapped" to wrapped,
            "createdAt" to createdAt,
        ).filterValues { it != null }
    )

    /** The raw key. [passphrase] is required when [needsPassphrase]; a wrong one throws WrongKey. */
    fun open(passphrase: CharArray? = null): ByteArray {
        val key = when (protection) {
            PROTECTION_NONE -> b64d(plainKey ?: throw BackupCrypto.CorruptBackup("key missing"))
            PROTECTION_PASSPHRASE -> {
                if (passphrase == null || passphrase.isEmpty()) throw BackupCrypto.WrongKey("passphrase needed")
                val k = BackupCrypto.deriveKey(passphrase, b64d(salt!!), iterations)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, b64d(nonce!!)))
                c.updateAAD(aad(keyIdHex))
                try {
                    c.doFinal(b64d(wrapped!!))
                } catch (e: AEADBadTagException) {
                    throw BackupCrypto.WrongKey("wrong passphrase")
                }
            }
            else -> throw BackupCrypto.CorruptBackup("unknown key protection $protection")
        }
        if (key.size != BackupCrypto.KEY_BYTES || BackupCrypto.keyIdHex(key) != keyIdHex) {
            throw BackupCrypto.CorruptBackup("key file does not match its id")
        }
        return key
    }

    companion object {
        const val FORMAT_NAME = "hamzad-key"
        const val FILE_NAME = "hamzad-key.json"
        const val PROTECTION_NONE = "none"
        const val PROTECTION_PASSPHRASE = "passphrase"

        private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        private fun b64d(s: String) = Base64.getDecoder().decode(s)
        private fun aad(id: String) = ("hamzad-key-wrap-v1:" + id).toByteArray()

        fun plain(key: ByteArray, now: Long = System.currentTimeMillis()) =
            KeyEnvelope(BackupCrypto.keyIdHex(key), PROTECTION_NONE, plainKey = b64(key), createdAt = now)

        fun withPassphrase(
            key: ByteArray,
            passphrase: CharArray,
            iterations: Int = BackupCrypto.PBKDF2_ITERATIONS,
            now: Long = System.currentTimeMillis(),
        ): KeyEnvelope {
            val id = BackupCrypto.keyIdHex(key)
            val salt = BackupCrypto.randomBytes(BackupCrypto.SALT_BYTES)
            val nonce = BackupCrypto.randomBytes(12)
            val k = BackupCrypto.deriveKey(passphrase, salt, iterations)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(aad(id))
            return KeyEnvelope(
                id, PROTECTION_PASSPHRASE, iterations = iterations, salt = b64(salt), nonce = b64(nonce),
                wrapped = b64(c.doFinal(key)), createdAt = now,
            )
        }

        fun parse(json: String): KeyEnvelope {
            val o = MiniJson.parseObject(json)
            if (o.str("format") != FORMAT_NAME) throw BackupCrypto.CorruptBackup("not a Hamzad key file")
            return KeyEnvelope(
                keyIdHex = o.str("keyId") ?: throw BackupCrypto.CorruptBackup("keyId missing"),
                protection = o.str("protection") ?: PROTECTION_NONE,
                plainKey = o.str("key"),
                iterations = o.int("iterations") ?: 0,
                salt = o.str("salt"),
                nonce = o.str("nonce"),
                wrapped = o.str("wrapped"),
                createdAt = o.long("createdAt") ?: 0,
            )
        }
    }
}
