package com.velora.multiclone.core

/** «فضای مصرفی» of a copy as the detail screen shows it, in Persian digits. */
object StorageSize {
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    /** "۲۴۰ مگابایت", "۱٫۵ گیگابایت" (one decimal, Persian decimal separator), "کمتر از ۱ مگابایت". */
    fun format(bytes: Long): String {
        val b = bytes.coerceAtLeast(0)
        if (b < MB) return "کمتر از ۱ مگابایت"
        if (b < GB) return "${PersianDigits.toPersian(((b + MB / 2) / MB).toString())} مگابایت"
        val tenths = (b * 10 + GB / 2) / GB
        val text = if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}٫${tenths % 10}"
        return "${PersianDigits.toPersian(text)} گیگابایت"
    }
}
