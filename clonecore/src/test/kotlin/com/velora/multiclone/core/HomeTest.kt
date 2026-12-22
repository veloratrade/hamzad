package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTest {
    private fun clones(n: Int) = (0 until n).map { Clone("com.example.app$it", it, "App $it") }

    @Test fun homeGridShowsEveryCopyInOrder() {
        // number of copies -> all shown, same order, never cut (0.2.13 scroll fix)
        for (n in listOf(0, 1, 3, 4, 5, 9, 30, 120)) {
            val all = clones(n)
            assertEquals("n=$n", all, HomeRules.homeCopies(all))
            assertFalse("n=$n", HomeRules.hasMore(all))
        }
    }

    @Test fun statValuesArePersianOrPending() {
        assertEquals("۴۲", HomeRules.count(42))
        assertEquals("۰", HomeRules.count(0))
        assertEquals("…", HomeRules.count(null))
        assertEquals("…", HomeRules.storage(null))
        assertEquals("۲٫۷ گیگابایت", HomeRules.storage((2.7 * 1024 * 1024 * 1024).toLong()))
    }

    @Test fun badge() {
        assertNull(HomeRules.badge(0))
        assertEquals("۳", HomeRules.badge(3))
        assertEquals("۹+", HomeRules.badge(12))
    }

    @Test fun relativeTime() {
        val now = 10L * 24 * 3600 * 1000
        assertEquals("هنوز اجرا نشده", RelativeTime.ago(now, null))
        assertEquals("همین الان", RelativeTime.ago(now, now - 5_000))
        assertEquals("۵ دقیقه پیش", RelativeTime.ago(now, now - 5 * 60_000))
        assertEquals("۳ ساعت پیش", RelativeTime.ago(now, now - 3 * 3600_000))
        assertEquals("دیروز", RelativeTime.ago(now, now - 30 * 3600_000L))
        assertEquals("۴ روز پیش", RelativeTime.ago(now, now - 4 * 24 * 3600_000L))
    }

    @Test fun eventsRoundTripNewestFirstAndCapped() {
        var l = emptyList<AppEvent>()
        for (i in 1..105) l = AppEvents.add(l, AppEvent(i.toLong(), AppEvent.Kind.CREATED, "نسخه\t$i\nساخته شد"))
        assertEquals(AppEvents.MAX, l.size)
        assertEquals(105L, l.first().time)
        val back = AppEvents.decode(AppEvents.encode(l))
        assertEquals(l.size, back.size)
        assertEquals("نسخه 105 ساخته شد", back.first().text)
        assertEquals(5, AppEvents.unread(back, 100))
        assertEquals(0, AppEvents.decode("garbage\nx\ty\tz").size)
        assertEquals(0, AppEvents.decode(null).size)
    }
}
