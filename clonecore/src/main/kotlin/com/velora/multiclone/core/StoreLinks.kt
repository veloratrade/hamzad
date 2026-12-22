package com.velora.multiclone.core

/**
 * 0.2.10: where to send the user to reinstall / unarchive the phone app a copy needs
 * («نیاز به برنامه»). The store that installed it first (remembered while it was installed, or
 * the archived app's installer), then any store that opens market:// links, then Google Play on
 * the web. Pure; the app tries each link in order.
 */
object StoreLinks {
    const val PLAY = "com.android.vending"
    const val BAZAAR = "com.farsitel.bazaar"
    const val MYKET = "ir.mservices.market"

    /** One way to open the store: [uri], handled by [storePackage] (null = any app that can). */
    data class Link(val uri: String, val storePackage: String?)

    fun links(pkg: String, installer: String?): List<Link> {
        val out = ArrayList<Link>()
        when (installer) {
            BAZAAR -> out += Link("bazaar://details?id=$pkg", BAZAAR)
            MYKET -> out += Link("myket://details?id=$pkg", MYKET)
            null, "" -> Unit
            else -> out += Link("market://details?id=$pkg", installer)
        }
        out += Link("market://details?id=$pkg", null)
        out += Link("https://play.google.com/store/apps/details?id=$pkg", null)
        return out.distinct()
    }
}
