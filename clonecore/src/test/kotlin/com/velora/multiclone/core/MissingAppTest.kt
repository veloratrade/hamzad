package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.2.10: copies whose phone app is missing/archived stay listed («نیاز به برنامه»). */
class MissingAppTest {
    private fun c(pkg: String, slot: Int) = Clone(pkg, slot, pkg.substringAfterLast('.'))

    @Test
    fun listTable() {
        val a0 = c("com.a.game", 0); val a1 = c("com.a.game", 1); val b0 = c("com.b.chat", 0); val z0 = c("com.z.zed", 0)
        val states = mapOf(
            "com.a.game" to CloneList.PhoneApp.INSTALLED,
            "com.b.chat" to CloneList.PhoneApp.ARCHIVED,
            "com.z.zed" to CloneList.PhoneApp.MISSING,
        )
        data class Row(val name: String, val live: List<Clone>, val disk: List<Clone>, val want: List<Pair<Clone, Boolean>>)
        val rows = listOf(
            Row("all live", listOf(a0, b0), listOf(a0, b0), listOf(a0 to false, b0 to false)),
            Row("archived app kept", listOf(a0), listOf(a0, b0), listOf(a0 to false, b0 to true)),
            Row("uninstalled app kept", listOf(a0), listOf(a0, z0), listOf(a0 to false, z0 to true)),
            Row("app present, engine skipped: kept as notLoaded", listOf(a0), listOf(a0, a1), listOf(a0 to false, a1 to false)),
            Row("nothing live (app gone), still listed", emptyList(), listOf(z0, b0), listOf(b0 to true, z0 to true)),
            Row("empty", emptyList(), emptyList(), emptyList()),
        )
        for (r in rows) {
            val listed = CloneList.withMissingApps(r.live, r.disk) { states.getValue(it) }
            assertEquals(r.name, r.want, listed.map { it.clone to it.needsApp })
            if (r.name.contains("notLoaded")) {
                assertEquals(r.name, listOf(false, true), listed.map { it.notLoaded })
            }
        }
    }

    @Test
    fun phoneAskedOncePerPackage() {
        var asked = 0
        CloneList.withMissingApps(emptyList(), listOf(c("p.x", 0), c("p.x", 1), c("p.x", 2))) { asked++; CloneList.PhoneApp.MISSING }
        assertEquals(1, asked)
    }

    @Test
    fun storeLinksTable() {
        val pkg = "com.a.game"
        val market = StoreLinks.Link("market://details?id=$pkg", null)
        val web = StoreLinks.Link("https://play.google.com/store/apps/details?id=$pkg", null)
        val rows = listOf(
            null to listOf(market, web),
            "" to listOf(market, web),
            StoreLinks.PLAY to listOf(StoreLinks.Link("market://details?id=$pkg", StoreLinks.PLAY), market, web),
            StoreLinks.BAZAAR to listOf(StoreLinks.Link("bazaar://details?id=$pkg", StoreLinks.BAZAAR), market, web),
            StoreLinks.MYKET to listOf(StoreLinks.Link("myket://details?id=$pkg", StoreLinks.MYKET), market, web),
            "com.other.store" to listOf(StoreLinks.Link("market://details?id=$pkg", "com.other.store"), market, web),
        )
        for ((installer, want) in rows) assertEquals(installer.toString(), want, StoreLinks.links(pkg, installer))
    }
}
