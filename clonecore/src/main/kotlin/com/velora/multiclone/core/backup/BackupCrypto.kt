package com.velora.multiclone.core.backup

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted backup file (".hmzb"), format v1:
 *
 * ```
 * header  "HMZB" | version=1 (1) | keyMode (1) | key info | noncePrefix (7) | chunkSize (int32 BE)
 *   keyMode 1 (account key):  keyId (8)                      key = 32 random bytes (see KeyEnvelope)
 *   keyMode 2 (passphrase):   iterations (int32) | salt (16)  key = PBKDF2-HMAC-SHA256(passphrase)
 *                             (read only: files made before 0.2.9 final)
 *   keyMode 3 (recovery code): memKiB | iterations | parallelism (int32 each) | salt (16)
 *                             key = Argon2id(recovery code), see Argon2Kdf / RecoveryCode
 *   keyMode 4 (user password, 0.2.22): memKiB | iterations | parallelism (int32 each) | salt (16) |
 *                             check (16) | hintLen (1) | hint (UTF-8, <= 120)
 *                             key = Argon2id(normalized password), see PasswordKey; check = a
 *                             public check value of the key (wrong password vs damaged file)
 * chunks  repeated: last (1: 0/1) | ctLen (int32) | AES-256-GCM(chunk) incl. 16-byte tag
 *   nonce = noncePrefix | chunkIndex (int32 BE) | last ; AAD = the whole header
 * ```
 *
 * Chunked AEAD ("STREAM" construction) so a backup of several GB is encrypted and decrypted in
 * constant memory (Android's GCM CipherInputStream buffers the whole message), while any
 * changed, reordered, dropped or truncated chunk fails authentication: the reader requires the
 * chunk flagged last and nothing after it.
 *
 * Keys: mode 1 uses the account's random 256-bit key (Keyring, never stored readable in Drive);
 * mode 3 (local files without an account) Argon2id of a random recovery code. PBKDF2 (mode 2)
 * is kept only to open older files.
 */
object BackupCrypto {
    val MAGIC = byteArrayOf('H'.code.toByte(), 'M'.code.toByte(), 'Z'.code.toByte(), 'B'.code.toByte())
    const val VERSION: Byte = 1
    const val MODE_ACCOUNT_KEY: Byte = 1
    const val MODE_PASSPHRASE: Byte = 2
    const val MODE_RECOVERY: Byte = 3
    const val MODE_PASSWORD: Byte = 4
    const val KEY_BYTES = 32
    const val KEY_ID_BYTES = 8
    const val SALT_BYTES = 16
    const val PBKDF2_ITERATIONS = 310_000
    const val DEFAULT_CHUNK = 1 shl 20
    private const val NONCE_PREFIX = 7
    private const val TAG_BITS = 128
    private const val MAX_CHUNK = 16 shl 20
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 10_000_000

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun newKey(): ByteArray = randomBytes(KEY_BYTES)

    /** Short public id of a key, stored in headers so the right key is picked without trying. */
    fun keyId(key: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("hamzad-key-id-v1".toByteArray())
        md.update(key)
        return md.digest().copyOf(KEY_ID_BYTES)
    }

    fun keyIdHex(key: ByteArray): String = keyId(key).joinToString("") { "%02x".format(it) }

    fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        require(passphrase.isNotEmpty()) { "empty passphrase" }
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** How a file is (to be) encrypted. */
    sealed class KeySpec {
        class Account(val key: ByteArray) : KeySpec()
        /** Old files only (PBKDF2). New files use [Recovery]. */
        class Passphrase(val passphrase: CharArray, val iterations: Int = PBKDF2_ITERATIONS) : KeySpec()
        class Recovery(val code: CharArray, val params: Argon2Kdf.Params = Argon2Kdf.Params()) : KeySpec()
        /** Opening only: any key of the account's keyring, picked by the header's key id. */
        class Ring(val keyring: Keyring) : KeySpec()
        /** 0.2.22: the user's own backup password (derived with the header's salt when opening). */
        class Password(val password: CharArray, val params: Argon2Kdf.Params = Argon2Kdf.Params(), val hint: String? = null) : KeySpec()
        /** 0.2.22: a key already derived from the user's password (automatic backups; no prompt). */
        class PasswordKey(val derived: com.velora.multiclone.core.backup.PasswordKey.Derived, val hint: String? = null) : KeySpec()
    }

    /** What a file header says about its key, read before any key is needed. */
    sealed class HeaderInfo {
        data class Account(val keyIdHex: String) : HeaderInfo()
        data class Passphrase(val iterations: Int) : HeaderInfo()
        data class Recovery(val params: Argon2Kdf.Params) : HeaderInfo()
        /** 0.2.22 user password; [hint] is the optional hint the user wrote (stored in the clear). */
        data class Password(val params: Argon2Kdf.Params, val hint: String?) : HeaderInfo()
    }

    class WrongKey(message: String) : GeneralSecurityException(message)
    class CorruptBackup(message: String) : IOException(message)

    /** Starts an encrypted stream to [out]; closing the returned stream closes [out]. */
    fun encrypt(out: OutputStream, spec: KeySpec, chunkSize: Int = DEFAULT_CHUNK): OutputStream {
        require(chunkSize in 1..MAX_CHUNK)
        val header = ByteArrayOutputStream()
        header.write(MAGIC)
        header.write(VERSION.toInt())
        val key: ByteArray = when (spec) {
            is KeySpec.Account -> {
                require(spec.key.size == KEY_BYTES) { "key must be 32 bytes" }
                header.write(MODE_ACCOUNT_KEY.toInt())
                header.write(keyId(spec.key))
                spec.key
            }
            is KeySpec.Passphrase -> {
                val salt = randomBytes(SALT_BYTES)
                header.write(MODE_PASSPHRASE.toInt())
                header.write(ByteBuffer.allocate(4).putInt(spec.iterations).array())
                header.write(salt)
                deriveKey(spec.passphrase, salt, spec.iterations)
            }
            is KeySpec.Recovery -> {
                val salt = randomBytes(SALT_BYTES)
                header.write(MODE_RECOVERY.toInt())
                header.write(ByteBuffer.allocate(12).putInt(spec.params.memoryKiB).putInt(spec.params.iterations).putInt(spec.params.parallelism).array())
                header.write(salt)
                Argon2Kdf.deriveFromCode(spec.code, salt, spec.params)
            }
            is KeySpec.Ring -> {
                val k = spec.keyring.current
                header.write(MODE_ACCOUNT_KEY.toInt())
                header.write(keyId(k))
                k
            }
            is KeySpec.Password -> {
                val d = PasswordKey.derive(spec.password, params = spec.params)
                writePasswordHeader(header, d, spec.hint)
                d.key
            }
            is KeySpec.PasswordKey -> {
                writePasswordHeader(header, spec.derived, spec.hint)
                spec.derived.key
            }
        }
        header.write(randomBytes(NONCE_PREFIX))
        header.write(ByteBuffer.allocate(4).putInt(chunkSize).array())
        val h = header.toByteArray()
        out.write(h)
        return EncryptingStream(out, SecretKeySpec(key, "AES"), h, chunkSize)
    }

    private fun writePasswordHeader(header: ByteArrayOutputStream, d: PasswordKey.Derived, hint: String?) {
        require(d.key.size == KEY_BYTES && d.salt.size == SALT_BYTES && d.params.valid())
        header.write(MODE_PASSWORD.toInt())
        header.write(ByteBuffer.allocate(12).putInt(d.params.memoryKiB).putInt(d.params.iterations).putInt(d.params.parallelism).array())
        header.write(d.salt)
        header.write(d.check)
        val h = PasswordKey.cleanHint(hint)?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        header.write(h.size)
        header.write(h)
    }

    /** Reads only the header of [input] (the stream is consumed up to the first chunk). */
    fun peekHeader(input: InputStream): HeaderInfo = readHeader(DataInputStream(input)).info

    /**
     * Opens an encrypted stream. [keyFor] is asked for the key matching the header; return null
     * when it is not available (-> [WrongKey]). A wrong key or passphrase fails on the first chunk.
     */
    fun decrypt(input: InputStream, keyFor: (HeaderInfo) -> KeySpec?): InputStream {
        val din = DataInputStream(input)
        val header = readHeader(din)
        val spec = keyFor(header.info) ?: throw WrongKey("no key for this backup")
        val key = when (val info = header.info) {
            is HeaderInfo.Account -> {
                val k = when (spec) {
                    is KeySpec.Account -> spec.key
                    is KeySpec.Ring -> spec.keyring.byId(info.keyIdHex) ?: throw WrongKey("backup was made with another key")
                    else -> throw WrongKey("backup needs the account key")
                }
                if (keyIdHex(k) != info.keyIdHex) throw WrongKey("backup was made with another key")
                k
            }
            is HeaderInfo.Recovery -> {
                val c = (spec as? KeySpec.Recovery)?.code ?: throw WrongKey("backup needs its recovery code")
                Argon2Kdf.deriveFromCode(c, header.salt!!, info.params)
            }
            is HeaderInfo.Passphrase -> {
                val p = (spec as? KeySpec.Passphrase)?.passphrase ?: throw WrongKey("backup needs a passphrase")
                deriveKey(p, header.salt!!, info.iterations)
            }
            is HeaderInfo.Password -> {
                val k = when (spec) {
                    is KeySpec.Password -> PasswordKey.derive(spec.password, header.salt!!, info.params).key
                    is KeySpec.PasswordKey ->
                        if (spec.derived.sameSalt(header.salt!!, info.params)) spec.derived.key
                        else throw WrongKey("backup was made with another password")
                    else -> throw WrongKey("backup needs its password")
                }
                if (!MessageDigest.isEqual(PasswordKey.checkOf(k), header.check)) throw WrongKey("wrong password")
                k
            }
        }
        return DecryptingStream(din, SecretKeySpec(key, "AES"), header.bytes, header.chunkSize)
    }

    private class Header(val info: HeaderInfo, val salt: ByteArray?, val chunkSize: Int, val bytes: ByteArray, val check: ByteArray? = null)

    private fun readHeader(din: DataInputStream): Header {
        val raw = ByteArrayOutputStream()
        fun read(n: Int): ByteArray {
            val b = ByteArray(n)
            try {
                din.readFully(b)
            } catch (e: EOFException) {
                throw CorruptBackup("file is too short")
            }
            raw.write(b)
            return b
        }
        if (!read(4).contentEquals(MAGIC)) throw CorruptBackup("not a Hamzad backup file")
        val version = read(1)[0]
        if (version != VERSION) throw CorruptBackup("unsupported backup file version $version")
        var salt: ByteArray? = null
        var check: ByteArray? = null
        val info = when (read(1)[0]) {
            MODE_ACCOUNT_KEY -> HeaderInfo.Account(read(KEY_ID_BYTES).joinToString("") { "%02x".format(it) })
            MODE_PASSPHRASE -> {
                val it = ByteBuffer.wrap(read(4)).int
                if (it !in MIN_ITERATIONS..MAX_ITERATIONS) throw CorruptBackup("bad iteration count")
                salt = read(SALT_BYTES)
                HeaderInfo.Passphrase(it)
            }
            MODE_RECOVERY -> {
                val b = ByteBuffer.wrap(read(12))
                val p = Argon2Kdf.Params(b.int, b.int, b.int)
                if (!p.valid()) throw CorruptBackup("bad Argon2 parameters")
                salt = read(SALT_BYTES)
                HeaderInfo.Recovery(p)
            }
            MODE_PASSWORD -> {
                val b = ByteBuffer.wrap(read(12))
                val p = Argon2Kdf.Params(b.int, b.int, b.int)
                if (!p.valid()) throw CorruptBackup("bad Argon2 parameters")
                salt = read(SALT_BYTES)
                check = read(PasswordKey.CHECK_BYTES)
                val n = read(1)[0].toInt() and 0xff
                if (n > PasswordKey.MAX_HINT_BYTES) throw CorruptBackup("bad hint length")
                val hint = if (n == 0) null else String(read(n), Charsets.UTF_8)
                HeaderInfo.Password(p, hint)
            }
            else -> throw CorruptBackup("unknown key mode")
        }
        read(NONCE_PREFIX)
        val chunk = ByteBuffer.wrap(read(4)).int
        if (chunk !in 1..MAX_CHUNK) throw CorruptBackup("bad chunk size")
        return Header(info, salt, chunk, raw.toByteArray(), check)
    }

    private fun nonce(header: ByteArray, index: Int, last: Boolean): ByteArray {
        // The nonce prefix sits just before the 4-byte chunk size at the end of the header.
        val prefixStart = header.size - 4 - NONCE_PREFIX
        return ByteBuffer.allocate(12)
            .put(header, prefixStart, NONCE_PREFIX)
            .putInt(index)
            .put(if (last) 1 else 0)
            .array()
    }

    private class EncryptingStream(
        out: OutputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        chunkSize: Int,
    ) : FilterOutputStream(out) {
        private val buf = ByteArray(chunkSize)
        private var n = 0
        private var index = 0
        private var closed = false

        override fun write(b: Int) {
            if (n == buf.size) flushChunk(false)
            buf[n++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var l = len
            while (l > 0) {
                if (n == buf.size) flushChunk(false)
                val c = minOf(l, buf.size - n)
                System.arraycopy(b, o, buf, n, c)
                n += c; o += c; l -= c
            }
        }

        private fun flushChunk(last: Boolean) {
            if (index == Int.MAX_VALUE) throw IOException("backup too large")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(header, index, last)))
            cipher.updateAAD(header)
            val ct = cipher.doFinal(buf, 0, n)
            out.write(if (last) 1 else 0)
            out.write(ByteBuffer.allocate(4).putInt(ct.size).array())
            out.write(ct)
            index++
            n = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            try {
                flushChunk(true)
                out.flush()
            } finally {
                out.close()
            }
        }
    }

    private class DecryptingStream(
        private val din: DataInputStream,
        private val key: SecretKeySpec,
        private val header: ByteArray,
        private val chunkSize: Int,
    ) : InputStream() {
        private var buf = ByteArray(0)
        private var pos = 0
        private var index = 0
        private var done = false

        private fun next(): Boolean {
            if (done) return false
            val flag = din.read()
            if (flag < 0) throw CorruptBackup("backup file is truncated")
            if (flag != 0 && flag != 1) throw CorruptBackup("bad chunk flag")
            val len = try {
                din.readInt()
            } catch (e: EOFException) {
                throw CorruptBackup("backup file is truncated")
            }
            if (len < TAG_BITS / 8 || len > chunkSize + TAG_BITS / 8) throw CorruptBackup("bad chunk length")
            val ct = ByteArray(len)
            try {
                din.readFully(ct)
            } catch (e: EOFException) {
                throw CorruptBackup("backup file is truncated")
            }
            val last = flag == 1
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(header, index, last)))
            cipher.updateAAD(header)
            buf = try {
                cipher.doFinal(ct)
            } catch (e: AEADBadTagException) {
                if (index == 0) throw IOException(WrongKey("wrong key or passphrase"))
                throw CorruptBackup("backup file is damaged (chunk $index)")
            }
            pos = 0
            index++
            if (last) {
                done = true
                if (din.read() != -1) throw CorruptBackup("unexpected data after the last chunk")
            } else if (buf.size != chunkSize) {
                throw CorruptBackup("short chunk before the end")
            }
            return true
        }

        override fun read(): Int {
            while (pos >= buf.size) if (!next()) return -1
            return buf[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= buf.size) if (!next()) return -1
            val c = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, c)
            pos += c
            return c
        }

        override fun close() = din.close()
    }

    /** True when [t] (or a cause) means the key/passphrase did not match. */
    fun isWrongKey(t: Throwable?): Boolean {
        var c = t
        var d = 0
        while (c != null && d++ < 8) {
            if (c is WrongKey) return true
            c = c.cause
        }
        return false
    }
}
