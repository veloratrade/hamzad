package com.velora.multiclone.core

/**
 * 0.2.20 sign-in / backup screen redesign (owner mockup hz-signin-2.png): what the screen's top
 * part shows. Pure logic; table test in SignInScreenTest.
 *
 * Guest («ادامه به‌عنوان مهمان», owner): the app is used fully without Google sign-in / cloud
 * backup; nothing leaves the phone. The choice is remembered (the first-run sign-in offer is not
 * shown again) and the user can still sign in later from this screen (the Google button stays,
 * with «حالت مهمان: پشتیبان‌گیری ابری غیرفعال است»). Signing in ends guest mode.
 */
object SignInScreen {
    data class View(
        /** Large logo + «همزاد» + tagline (signed out); a compact one when signed in. */
        val heroLarge: Boolean,
        /** The white «ورود با گوگل» button. */
        val google: Boolean,
        /** The gold-outlined «ادامه به‌عنوان مهمان» button. */
        val guestButton: Boolean,
        /** «حالت مهمان: پشتیبان‌گیری ابری غیرفعال است». */
        val guestNote: Boolean,
        /** The small privacy line under the buttons. */
        val privacy: Boolean,
    )

    /**
     * [googleConfigured]: this build has the Google part; [signedIn]: an account is saved;
     * [needsSignIn]: the saved account must sign in again; [guest]: the user chose guest mode.
     */
    fun view(googleConfigured: Boolean, signedIn: Boolean, needsSignIn: Boolean, guest: Boolean): View {
        if (!googleConfigured) return View(heroLarge = !signedIn, google = false, guestButton = false, guestNote = false, privacy = false)
        if (signedIn) return View(heroLarge = false, google = needsSignIn, guestButton = false, guestNote = false, privacy = needsSignIn)
        return View(heroLarge = true, google = true, guestButton = !guest, guestNote = guest, privacy = true)
    }

    /** The first-run sign-in offer on the home screen: only once, never for a guest or a signed-in user. */
    fun offerFirstRun(googleConfigured: Boolean, signedIn: Boolean, promptShown: Boolean, guest: Boolean): Boolean =
        googleConfigured && !signedIn && !promptShown && !guest

    /** Guest mode after a sign-in ([signedIn] = an account was just saved): it ends. */
    fun guestAfter(guest: Boolean, signedIn: Boolean): Boolean = guest && !signedIn
}
