package com.velora.multiclone.core

/**
 * 0.2.5 home screen (design/mockups/hamzad-home-v2.png): the pure rules behind what it shows.
 * Everything here is real data; nothing is a placeholder number.
 */
object HomeRules {
    /**
     * 0.2.13 (owner: «قابلیت اسکرول کردن برنامه‌ها»): the home grid shows every copy and the home
     * screen scrolls through them (0.2.5-0.2.12 showed only the first 4, the rest only behind
     * «مشاهده همه», so copies past the fourth could not be reached by scrolling). Order is kept.
     */
    fun <T> homeCopies(all: List<T>): List<T> = all

    /** «مشاهده همه» still opens the full screen; the grid itself is never cut any more. */
    fun hasMore(all: List<Clone>): Boolean = false

    /** A stat cell's value: Persian digits, or «…» while it is still being counted. */
    fun count(n: Int?): String = n?.let { PersianDigits.toPersian(it) } ?: "…"

    /** «فضای مصرفی» of all copies together; null (not measured yet / unreadable) = «…». */
    fun storage(bytes: Long?): String = bytes?.let { StorageSize.format(it) } ?: "…"

    /** Unread badge on «اعلان‌ها»: Persian digits, at most «۹+», nothing at zero. */
    fun badge(unread: Int): String? = when {
        unread <= 0 -> null
        unread > 9 -> "۹+"
        else -> PersianDigits.toPersian(unread)
    }
}

/** «آخرین اجرا» in Persian, relative to [now] (both in epoch millis). */
object RelativeTime {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR

    fun ago(now: Long, then: Long?): String {
        if (then == null || then <= 0L) return "هنوز اجرا نشده"
        val d = (now - then).coerceAtLeast(0)
        return when {
            d < MIN -> "همین الان"
            d < HOUR -> "${PersianDigits.toPersian((d / MIN).toInt())} دقیقه پیش"
            d < DAY -> "${PersianDigits.toPersian((d / HOUR).toInt())} ساعت پیش"
            d < 2 * DAY -> "دیروز"
            else -> "${PersianDigits.toPersian((d / DAY).toInt())} روز پیش"
        }
    }
}

/**
 * In-app events for «اعلان‌ها» (copy created / deleted / renamed, errors). Stored by the app as
 * lines (see [encode]); newest first; at most [MAX]. Unread = newer than the last time the
 * user opened the list.
 */
data class AppEvent(val time: Long, val kind: Kind, val text: String) {
    enum class Kind { CREATED, DELETED, RENAMED, CLEANED, ERROR }
}

object AppEvents {
    const val MAX = 100

    fun add(list: List<AppEvent>, e: AppEvent): List<AppEvent> =
        (listOf(e) + list).sortedByDescending { it.time }.take(MAX)

    fun unread(list: List<AppEvent>, lastSeen: Long): Int = list.count { it.time > lastSeen }

    /** One event per line: time \t KIND \t text (tabs and newlines in the text become spaces). */
    fun encode(list: List<AppEvent>): String = list.joinToString("\n") {
        "${it.time}\t${it.kind.name}\t${it.text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')}"
    }

    /** Lines that cannot be read are skipped (never throws). */
    fun decode(s: String?): List<AppEvent> {
        if (s.isNullOrEmpty()) return emptyList()
        return s.split('\n').mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            if (p.size != 3) return@mapNotNull null
            val t = p[0].toLongOrNull() ?: return@mapNotNull null
            val k = runCatching { AppEvent.Kind.valueOf(p[1]) }.getOrNull() ?: return@mapNotNull null
            AppEvent(t, k, p[2])
        }.sortedByDescending { it.time }.take(MAX)
    }
}
