package com.velora.multiclone.core.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * Argon2id (RFC 9106) for everything a person types: the recovery code and, for older files,
 * nothing else (PBKDF2 stays only to read backups made before 0.2.9 final). Pure Java
 * (BouncyCastle), the same on every phone and JVM. Parameters are stored next to each salt, so
 * they can be raised later without breaking older files.
 */
object Argon2Kdf {
    const val MEMORY_KIB = 64 * 1024 // 64 MiB
    const val ITERATIONS = 3
    const val PARALLELISM = 1
    const val MIN_MEMORY_KIB = 8
    const val MAX_MEMORY_KIB = 1024 * 1024
    const val MAX_ITERATIONS = 64
    const val MAX_PARALLELISM = 16

    data class Params(val memoryKiB: Int = MEMORY_KIB, val iterations: Int = ITERATIONS, val parallelism: Int = PARALLELISM) {
        fun valid() = memoryKiB in MIN_MEMORY_KIB..MAX_MEMORY_KIB && iterations in 1..MAX_ITERATIONS &&
            parallelism in 1..MAX_PARALLELISM && memoryKiB >= 8 * parallelism
    }

    fun derive(secret: ByteArray, salt: ByteArray, p: Params = Params(), outLen: Int = BackupCrypto.KEY_BYTES): ByteArray {
        require(p.valid()) { "bad Argon2 parameters" }
        require(salt.size >= 8) { "salt too short" }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(p.memoryKiB)
            .withIterations(p.iterations)
            .withParallelism(p.parallelism)
            .build()
        val g = Argon2BytesGenerator()
        g.init(params)
        val out = ByteArray(outLen)
        g.generateBytes(secret, out)
        return out
    }

    /** The recovery code as typed (normalized first, see [RecoveryCode.normalize]). */
    fun deriveFromCode(code: CharArray, salt: ByteArray, p: Params = Params()): ByteArray {
        val norm = RecoveryCode.normalize(code) ?: throw BackupCrypto.WrongKey("not a recovery code")
        val bytes = norm.toByteArray(Charsets.US_ASCII)
        try {
            return derive(bytes, salt, p)
        } finally {
            bytes.fill(0)
        }
    }
}
