package com.velora.multiclone.core

import com.velora.multiclone.core.SignInScreen.View
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.2.20 sign-in screen + guest mode, table-driven. */
class SignInScreenTest {
    @Test fun viewTable() {
        data class Row(val name: String, val google: Boolean, val signedIn: Boolean, val needs: Boolean, val guest: Boolean, val want: View)
        val t = listOf(
            Row("signed out, first time", true, false, false, false, View(true, true, true, false, true)),
            Row("guest (0.2.21: no backup note)", true, false, false, true, View(true, true, false, false, true)),
            Row("signed in", true, true, false, false, View(false, false, false, false, false)),
            Row("signed in, must sign in again", true, true, true, false, View(false, true, false, false, true)),
            Row("signed in, guest flag left over", true, true, false, true, View(false, false, false, false, false)),
            Row("no Google in this build", false, false, false, false, View(true, false, false, false, false)),
            Row("no Google, guest", false, false, false, true, View(true, false, false, false, false)),
        )
        for (r in t) assertEquals(r.name, r.want, SignInScreen.view(r.google, r.signedIn, r.needs, r.guest))
    }

    @Test fun firstRunOfferTable() {
        // configured, signed in, prompt shown, guest -> offer
        val t = listOf(
            listOf(true, false, false, false) to true,
            listOf(true, false, false, true) to false,
            listOf(true, false, true, false) to false,
            listOf(true, true, false, false) to false,
            listOf(false, false, false, false) to false,
        )
        for ((a, want) in t) assertEquals("$a", want, SignInScreen.offerFirstRun(a[0], a[1], a[2], a[3]))
        val g = listOf(Triple(true, false, true), Triple(true, true, false), Triple(false, false, false), Triple(false, true, false))
        for ((guest, signed, want) in g) assertEquals("$guest/$signed", want, SignInScreen.guestAfter(guest, signed))
    }

    @Test fun entryTable() {
        // configured, signed in -> entry
        val t = listOf(
            Triple(true, true, SignInScreen.Entry.ACCOUNT),
            Triple(true, false, SignInScreen.Entry.SIGN_IN),
            Triple(false, false, SignInScreen.Entry.NONE),
            Triple(false, true, SignInScreen.Entry.NONE),
        )
        for ((g, s, want) in t) assertEquals("$g/$s", want, SignInScreen.entry(g, s))
        // guest, signed in -> backup settings of a copy shown
        val c = listOf(Triple(true, false, false), Triple(false, false, true), Triple(false, true, true), Triple(true, true, true))
        for ((guest, signed, want) in c) assertEquals("$guest/$signed", want, SignInScreen.copyBackupSettings(guest, signed))
    }
}
