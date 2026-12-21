package com.velora.multiclone.core

/** «فضای مصرفی» of a copy, in Persian. */
object Sizes {
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    fun persian(bytes: Long): String = when {
        bytes < 0 -> "نامشخص"
        bytes < MB -> "کمتر از ۱ مگابایت"
        bytes < GB -> PersianDigits.toPersian(((bytes + MB / 2) / MB).toString()) + " مگابایت"
        else -> {
            val tenths = (bytes * 10 + GB / 2) / GB
            val text = if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}٫${tenths % 10}"
            PersianDigits.toPersian(text) + " گیگابایت"
        }
    }
}
