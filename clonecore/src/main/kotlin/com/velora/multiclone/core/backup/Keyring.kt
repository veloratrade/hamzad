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
 * What sits in the user's Drive appDataFolder next to the backups (file [FILE_NAME]): the
 * public key ids and how to get the keyring back.
 *
 *  - [blockStore]: the keyring is in Google Block Store on the phone, end-to-end encrypted with
 *    the phone's screen lock when it is backed up to Google (restored with the phone's own
 *    restore / the same account and screen lock).
 *  - [recovery]: the keyring wrapped with AES-256-GCM under Argon2id(recovery code); the code
 *    exists only with the user (shown once). AAD = format, ids and current id.
 *  - [escrow] (0.2.10, owner's decision 2026-12-22: "restore must work with the Google account
 *    alone"): the keyring sealed with AES-256-GCM under a random 256-bit key stored in the same
 *    file. Anyone who can read this app's Drive appDataFolder of the account (the account owner
 *    signed in to Hamzad) opens the backups; nobody else (the folder is private to the app's
 *    OAuth client, and a backup file copied out of it stays sealed). It survives «Clear storage»,
 *    reinstall and a new phone with phone backup off, which Block Store alone does not.
 */
data class SecureEnvelope(
    val keyIds: List<String>,
    val currentId: String,
    val blockStore: Boolean,
    val recovery: Wrap?,
    val createdAt: Long,
    val escrow: Escrow? = null,
) {
    data class Wrap(val params: Argon2Kdf.Params, val salt: ByteArray, val nonce: ByteArray, val ciphertext: ByteArray)

    /** The keyring sealed under [key] (kept in the same Drive file). */
    data class Escrow(val key: ByteArray, val nonce: ByteArray, val ciphertext: ByteArray)

    /** Only a recovery code opens it on a phone without the keys (no Block Store, no Drive escrow). */
    val needsRecoveryCode: Boolean get() = !blockStore && escrow == null && recovery != null

    /** The Google account alone (Drive) opens this account's backups. */
    val hasEscrow: Boolean get() = escrow != null

    fun toJson(): String = MiniJson.write(
        linkedMapOf<String, Any?>(
            "format" to FORMAT_NAME,
            "v" to 2,
            "ids" to keyIds,
            "current" to currentId,
            "blockStore" to blockStore,
            "createdAt" to createdAt,
            "escrow" to escrow?.let {
                linkedMapOf(
                    "alg" to "aes-256-gcm",
                    "k" to Keyring.b64(it.key),
                    "nonce" to Keyring.b64(it.nonce),
                    "ct" to Keyring.b64(it.ciphertext),
                )
            },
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

    /** The keyring from the Drive escrow; CorruptBackup when there is none or it was tampered with. */
    fun openWithEscrow(): Keyring {
        val e = escrow ?: throw BackupCrypto.WrongKey("no Drive escrow for this account")
        if (e.key.size != BackupCrypto.KEY_BYTES) throw BackupCrypto.CorruptBackup("bad escrow key")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(e.key, "AES"), GCMParameterSpec(128, e.nonce))
        c.updateAAD(escrowAad(keyIds, currentId))
        val plain = try {
            c.doFinal(e.ciphertext)
        } catch (x: AEADBadTagException) {
            throw BackupCrypto.CorruptBackup("escrow does not open")
        }
        return checked(Keyring.parse(plain))
    }

    /** Same envelope with a Drive escrow of [ring] added (or replaced); [ring] must match. */
    fun withEscrow(ring: Keyring): SecureEnvelope {
        checked(ring)
        return copy(escrow = seal(ring))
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
        private fun escrowAad(ids: List<String>, current: String) = ("hamzad-keyring-escrow-v1:" + current + ":" + ids.joinToString(",")).toByteArray()

        private fun seal(ring: Keyring): Escrow {
            val key = BackupCrypto.newKey()
            val nonce = BackupCrypto.randomBytes(12)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(escrowAad(ring.ids, ring.currentId))
            return Escrow(key, nonce, c.doFinal(ring.serialize()))
        }

        fun create(
            ring: Keyring,
            blockStore: Boolean,
            recoveryCode: CharArray?,
            now: Long = System.currentTimeMillis(),
            params: Argon2Kdf.Params = Argon2Kdf.Params(),
            escrow: Boolean = false,
        ): SecureEnvelope {
            require(blockStore || recoveryCode != null || escrow) { "the keyring needs a place: Block Store, Drive escrow or a recovery code" }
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
            return SecureEnvelope(ids, ring.currentId, blockStore, wrap, now, if (escrow) seal(ring) else null)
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
            @Suppress("UNCHECKED_CAST")
            val e = o["escrow"] as? Map<String, Any?>
            val escrow = e?.let {
                if (it.str("alg") != "aes-256-gcm") throw BackupCrypto.CorruptBackup("unknown escrow")
                Escrow(
                    Keyring.b64d(it.str("k") ?: throw BackupCrypto.CorruptBackup("escrow key missing")),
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
                escrow,
            )
        }
    }
}
