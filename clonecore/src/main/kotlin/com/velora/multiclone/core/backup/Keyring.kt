package com.velora.multiclone.core.backup

import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The account's backup keys (0.2.9 final). Each user has their own random 256-bit keys, made on
 * the phone; nothing secret is built into the app. [current] encrypts new backups; the others
 * (e.g. the key of the old plain "hamzad-key.json") only open older backups.
 */
class Keyring(keys: List<ByteArray>, val currentId: String) {
    val keys: List<ByteArray> = keys.map { it.copyOf() }

    init {
        require(this.keys.isNotEmpty()) { "empty keyring" }
        require(this.keys.all { it.size == BackupCrypto.KEY_BYTES }) { "bad key size" }
        require(byId(currentId) != null) { "current key missing" }
    }

    val ids: List<String> get() = keys.map { BackupCrypto.keyIdHex(it) }
    val current: ByteArray get() = byId(currentId)!!

    fun byId(idHex: String): ByteArray? = keys.firstOrNull { BackupCrypto.keyIdHex(it) == idHex }

    /** Adds [key] (made current when [makeCurrent]); keys already in the ring are kept. */
    fun with(key: ByteArray, makeCurrent: Boolean): Keyring {
        val list = ArrayList(keys)
        if (list.none { it.contentEquals(key) }) list += key
        return Keyring(list, if (makeCurrent) BackupCrypto.keyIdHex(key) else currentId)
    }

    fun serialize(): ByteArray = MiniJson.write(
        linkedMapOf(
            "format" to FORMAT_NAME,
            "v" to 1,
            "current" to currentId,
            "keys" to keys.map { b64(it) },
        )
    ).toByteArray(Charsets.UTF_8)

    companion object {
        const val FORMAT_NAME = "hamzad-keyring"

        fun new(): Keyring {
            val k = BackupCrypto.newKey()
            return Keyring(listOf(k), BackupCrypto.keyIdHex(k))
        }

        fun parse(bytes: ByteArray): Keyring {
            val o = try {
                MiniJson.parseObject(String(bytes, Charsets.UTF_8))
            } catch (e: Exception) {
                throw BackupCrypto.CorruptBackup("keyring unreadable")
            }
            if (o.str("format") != FORMAT_NAME) throw BackupCrypto.CorruptBackup("not a keyring")
            val keys = (o["keys"] as? List<*>)?.map { b64d(it as? String ?: throw BackupCrypto.CorruptBackup("bad key")) }
                ?: throw BackupCrypto.CorruptBackup("keys missing")
            return try {
                Keyring(keys, o.str("current") ?: throw BackupCrypto.CorruptBackup("current missing"))
            } catch (e: IllegalArgumentException) {
                throw BackupCrypto.CorruptBackup("bad keyring: ${e.message}")
            }
        }

        internal fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        internal fun b64d(s: String): ByteArray = try {
            Base64.getDecoder().decode(s)
        } catch (e: IllegalArgumentException) {
            throw BackupCrypto.CorruptBackup("bad base64")
        }
    }
}

/**
 * What sits in the user's Drive appDataFolder next to the backups (file [FILE_NAME]): only the
 * public key ids and how to get the keyring back, never a usable key.
 *
 *  - [blockStore]: the keyring is in Google Block Store on the phone, end-to-end encrypted with
 *    the phone's screen lock when it is backed up to Google (restored with the phone's own
 *    restore / the same account and screen lock).
 *  - [recovery]: the keyring wrapped with AES-256-GCM under Argon2id(recovery code); the code
 *    exists only with the user (shown once). AAD = format, ids and current id.
 */
data class SecureEnvelope(
    val keyIds: List<String>,
    val currentId: String,
    val blockStore: Boolean,
    val recovery: Wrap?,
    val createdAt: Long,
) {
    data class Wrap(val params: Argon2Kdf.Params, val salt: ByteArray, val nonce: ByteArray, val ciphertext: ByteArray)

    val needsRecoveryCode: Boolean get() = !blockStore && recovery != null

    fun toJson(): String = MiniJson.write(
        linkedMapOf<String, Any?>(
            "format" to FORMAT_NAME,
            "v" to 2,
            "ids" to keyIds,
            "current" to currentId,
            "blockStore" to blockStore,
            "createdAt" to createdAt,
            "recovery" to recovery?.let {
                linkedMapOf(
                    "kdf" to "argon2id",
                    "m" to it.params.memoryKiB,
                    "t" to it.params.iterations,
                    "p" to it.params.parallelism,
                    "salt" to Keyring.b64(it.salt),
                    "nonce" to Keyring.b64(it.nonce),
                    "ct" to Keyring.b64(it.ciphertext),
                )
            },
        ).filterValues { it != null }
    )

    /** The keyring from the recovery code; a wrong code throws WrongKey. */
    fun openWithCode(code: CharArray): Keyring {
        val w = recovery ?: throw BackupCrypto.WrongKey("no recovery code for this account")
        if (!w.params.valid()) throw BackupCrypto.CorruptBackup("bad Argon2 parameters")
        val kek = Argon2Kdf.deriveFromCode(code, w.salt, w.params)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(128, w.nonce))
        c.updateAAD(aad(keyIds, currentId))
        val plain = try {
            c.doFinal(w.ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupCrypto.WrongKey("wrong recovery code")
        } finally {
            kek.fill(0)
        }
        return checked(Keyring.parse(plain))
    }

    /** [ring] matches this envelope (same ids and current key), else CorruptBackup. */
    fun checked(ring: Keyring): Keyring {
        if (ring.currentId != currentId || ring.ids.toSet() != keyIds.toSet()) throw BackupCrypto.CorruptBackup("keyring does not match its envelope")
        return ring
    }

    fun matches(ring: Keyring) = ring.currentId == currentId && ring.ids.toSet() == keyIds.toSet()

    companion object {
        const val FORMAT_NAME = "hamzad-keys"
        /** Meaningless on purpose: no app name, no version. */
        const val FILE_NAME = "hz-k2.json"

        private fun aad(ids: List<String>, current: String) = ("hamzad-keyring-wrap-v2:" + current + ":" + ids.joinToString(",")).toByteArray()

        fun create(ring: Keyring, blockStore: Boolean, recoveryCode: CharArray?, now: Long = System.currentTimeMillis(), params: Argon2Kdf.Params = Argon2Kdf.Params()): SecureEnvelope {
            require(blockStore || recoveryCode != null) { "the keyring needs a place: Block Store or a recovery code" }
            val ids = ring.ids
            val wrap = recoveryCode?.let { code ->
                val salt = BackupCrypto.randomBytes(BackupCrypto.SALT_BYTES)
                val nonce = BackupCrypto.randomBytes(12)
                val kek = Argon2Kdf.deriveFromCode(code, salt, params)
                try {
                    val c = Cipher.getInstance("AES/GCM/NoPadding")
                    c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kek, "AES"), GCMParameterSpec(128, nonce))
                    c.updateAAD(aad(ids, ring.currentId))
                    Wrap(params, salt, nonce, c.doFinal(ring.serialize()))
                } finally {
                    kek.fill(0)
                }
            }
            return SecureEnvelope(ids, ring.currentId, blockStore, wrap, now)
        }

        fun parse(json: String): SecureEnvelope {
            val o = try {
                MiniJson.parseObject(json)
            } catch (e: Exception) {
                throw BackupCrypto.CorruptBackup("key file unreadable")
            }
            if (o.str("format") != FORMAT_NAME) throw BackupCrypto.CorruptBackup("not a Hamzad key file")
            val ids = (o["ids"] as? List<*>)?.map { it as? String ?: throw BackupCrypto.CorruptBackup("bad id") }
                ?: throw BackupCrypto.CorruptBackup("ids missing")
            @Suppress("UNCHECKED_CAST")
            val r = o["recovery"] as? Map<String, Any?>
            val wrap = r?.let {
                if (it.str("kdf") != "argon2id") throw BackupCrypto.CorruptBackup("unknown kdf")
                Wrap(
                    Argon2Kdf.Params(it.int("m") ?: 0, it.int("t") ?: 0, it.int("p") ?: 0),
                    Keyring.b64d(it.str("salt") ?: throw BackupCrypto.CorruptBackup("salt missing")),
                    Keyring.b64d(it.str("nonce") ?: throw BackupCrypto.CorruptBackup("nonce missing")),
                    Keyring.b64d(it.str("ct") ?: throw BackupCrypto.CorruptBackup("ct missing")),
                )
            }
            return SecureEnvelope(
                ids,
                o.str("current") ?: throw BackupCrypto.CorruptBackup("current missing"),
                o["blockStore"] == true,
                wrap,
                o.long("createdAt") ?: 0,
            )
        }
    }
}
