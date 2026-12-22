package com.velora.multiclone.core.backup

import java.security.SecureRandom

/**
 * «کد بازیابی»: 24 random characters (Crockford base32, 120 bits), shown once to the user and
 * written as 6 groups of 4 ("7KQ2-M9XD-…"). Typing is forgiving: case, spaces, dashes and the
 * look-alikes O/I/L (read as 0/1/1) do not matter. Made on the phone from SecureRandom: no code
 * or key is ever built into the app.
 */
object RecoveryCode {
    const val LENGTH = 24
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ" // Crockford: no I, L, O, U
    private val random = SecureRandom()

    fun generate(): String {
        val sb = StringBuilder()
        repeat(LENGTH) { sb.append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        return format(sb.toString())
    }

    fun format(norm: String): String = norm.chunked(4).joinToString("-")

    /** The canonical 24 characters, or null when [input] cannot be a recovery code. */
    fun normalize(input: CharArray): String? {
        val sb = StringBuilder()
        for (c0 in input) {
            val c = c0.uppercaseChar()
            when {
                c == ' ' || c == '-' || c == '\u200c' || c == '\t' || c == '\n' -> continue
                c == 'O' -> sb.append('0')
                c == 'I' || c == 'L' -> sb.append('1')
                c in '۰'..'۹' -> sb.append('0' + (c - '۰'))
                ALPHABET.indexOf(c) >= 0 -> sb.append(c)
                else -> return null
            }
        }
        return if (sb.length == LENGTH) sb.toString() else null
    }

    fun looksLikeCode(input: CharArray) = normalize(input) != null
}
