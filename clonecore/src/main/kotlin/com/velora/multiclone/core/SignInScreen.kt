package com.velora.multiclone.core

/**
 * 0.2.20 sign-in / backup screen redesign (owner mockup hz-signin-2.png): what the screen's top
 * part shows. Pure logic; table test in SignInScreenTest.
 *
 * Guest («ادامه به‌عنوان مهمان», owner): the app is used fully without Google sign-in / cloud
 * backup; nothing leaves the phone. The choice is remembered (the first-run sign-in offer is not
 * shown again) and the user can still sign in later from this screen (the Google button stays,
 * with «حالت مهمان: پشتیبان‌گیری ابری غیرفعال است»). Signing in ends guest mode.
 * 0.2.21 (owner): the guest goes to the main screen and sees no backup / restore UI anywhere;
 * the guest note is gone; only a «ورود با حساب گوگل» entry stays in the settings.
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
        // 0.2.21: a guest who opens «ورود با حساب گوگل» later sees only the sign-in (no backup note)
        return View(heroLarge = true, google = true, guestButton = !guest, guestNote = false, privacy = true)
    }

    /**
     * 0.2.21 (owner): the settings row / ⚙ menu item for the Google account. A guest sees no
     * backup or restore entry at all, only «ورود با حساب گوگل» (sign-in, nothing about backups).
     */
    enum class Entry {
        /** This build has no Google part: no row (the file backup buttons are gone too). */
        NONE,
        /** Not signed in (guest or not chosen yet): «ورود با حساب گوگل». */
        SIGN_IN,
        /** Signed in: «حساب گوگل» with «پشتیبان خودکار روشن است». */
        ACCOUNT,
    }

    fun entry(googleConfigured: Boolean, signedIn: Boolean): Entry = when {
        !googleConfigured -> Entry.NONE
        signedIn -> Entry.ACCOUNT
        else -> Entry.SIGN_IN
    }

    /** Backup-only settings of a copy («بازگردانی کامل حساب» in its detail): never for a guest. */
    fun copyBackupSettings(guest: Boolean, signedIn: Boolean): Boolean = signedIn || !guest

    /** The first-run sign-in offer on the home screen: only once, never for a guest or a signed-in user. */
    fun offerFirstRun(googleConfigured: Boolean, signedIn: Boolean, promptShown: Boolean, guest: Boolean): Boolean =
        googleConfigured && !signedIn && !promptShown && !guest

    /** Guest mode after a sign-in ([signedIn] = an account was just saved): it ends. */
    fun guestAfter(guest: Boolean, signedIn: Boolean): Boolean = guest && !signedIn
}
