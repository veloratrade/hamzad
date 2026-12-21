package com.velora.multiclone.core

/** Parses the "how many copies" field. Accepts Latin, Persian and Arabic-Indic digits. */
object CountInput {
    const val MIN = 1
    /** Most copies one tap of «افزودن» may create. Each copy is a full app instance in RAM. */
    const val MAX_PER_ADD = 10

    sealed class Result {
        data class Ok(val count: Int) : Result()
        data class Error(val reason: Reason) : Result()
    }

    enum class Reason { EMPTY, NOT_A_NUMBER, TOO_SMALL, TOO_LARGE }

    fun parse(raw: String?, max: Int = MAX_PER_ADD): Result {
        val text = PersianDigits.toLatin(raw.orEmpty()).trim()
            .replace("\u200c", "").replace(" ", "")
        if (text.isEmpty()) return Result.Error(Reason.EMPTY)
        if (!text.all { it in '0'..'9' }) return Result.Error(Reason.NOT_A_NUMBER)
        if (text.length > 4) return Result.Error(Reason.TOO_LARGE)
        val n = text.toInt()
        return when {
            n < MIN -> Result.Error(Reason.TOO_SMALL)
            n > max -> Result.Error(Reason.TOO_LARGE)
            else -> Result.Ok(n)
        }
    }

    /** Persian message for an input error, shown under the number field. */
    fun message(reason: Reason, max: Int = MAX_PER_ADD): String = when (reason) {
        Reason.EMPTY -> "تعداد را وارد کنید."
        Reason.NOT_A_NUMBER -> "فقط عدد وارد کنید."
        Reason.TOO_SMALL -> "دست‌کم ${PersianDigits.toPersian(MIN)} نسخه."
        Reason.TOO_LARGE -> "در هر بار حداکثر ${PersianDigits.toPersian(max)} نسخه."
    }

    /** Clamp helper for the − / + buttons. */
    fun step(current: Int, delta: Int, max: Int = MAX_PER_ADD): Int =
        (current + delta).coerceIn(MIN, max)
}
