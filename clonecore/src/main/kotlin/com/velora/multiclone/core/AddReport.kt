package com.velora.multiclone.core

/** Result of one «افزودن» run, turned into a short Persian sentence. */
data class AddReport(
    val appLabel: String,
    val created: List<Int>,
    val failed: Map<Int, String>,
    val skipped: Int,
) {
    val allOk get() = failed.isEmpty() && skipped == 0 && created.isNotEmpty()

    fun message(): String {
        val parts = mutableListOf<String>()
        if (created.isNotEmpty()) {
            val nums = created.sorted().joinToString("، ") { PersianDigits.toPersian(it + 1) }
            parts += "${PersianDigits.toPersian(created.size)} نسخه از $appLabel ساخته شد (شماره‌ی $nums)."
        }
        if (failed.isNotEmpty()) {
            val first = failed.values.first().take(120)
            parts += "${PersianDigits.toPersian(failed.size)} نسخه ساخته نشد: $first"
        }
        if (skipped > 0) {
            parts += "${PersianDigits.toPersian(skipped)} نسخه اضافه نشد چون هر برنامه حداکثر " +
                "${PersianDigits.toPersian(ClonePlanner.MAX_CLONES_PER_APP)} نسخه دارد."
        }
        if (parts.isEmpty()) parts += "نسخه‌ای ساخته نشد."
        return parts.joinToString("\n")
    }
}
