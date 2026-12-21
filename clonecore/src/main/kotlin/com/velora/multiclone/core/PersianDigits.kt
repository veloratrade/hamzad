package com.velora.multiclone.core

/** Converts between Latin, Persian (۰–۹) and Arabic-Indic (٠–٩) digits. */
object PersianDigits {
    private const val PERSIAN = "۰۱۲۳۴۵۶۷۸۹"
    private const val ARABIC = "٠١٢٣٤٥٦٧٨٩"

    /** Latin digits in [text] become Persian digits; everything else is kept. */
    fun toPersian(text: String): String = buildString(text.length) {
        for (c in text) append(if (c in '0'..'9') PERSIAN[c - '0'] else c)
    }

    fun toPersian(number: Int): String = toPersian(number.toString())

    /** Persian and Arabic-Indic digits become Latin digits; everything else is kept. */
    fun toLatin(text: String): String = buildString(text.length) {
        for (c in text) {
            val p = PERSIAN.indexOf(c)
            val a = ARABIC.indexOf(c)
            append(
                when {
                    p >= 0 -> '0' + p
                    a >= 0 -> '0' + a
                    else -> c
                }
            )
        }
    }
}
