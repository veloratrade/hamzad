package com.velora.multiclone.core.backup

/**
 * 0.2.10: where the account's keyring is looked for, in order, once the key file ([SecureEnvelope])
 * is in Drive. Pure, so the order is tested on the JVM; the app does the reading.
 *
 *  1. this phone's cached copy (Android Keystore wrapped) — no network, no UI;
 *  2. Google Block Store (this phone or the phone's own Google restore);
 *  3. the Drive escrow (owner's decision: the Google account alone is enough) — works after
 *     «Clear storage», reinstall or on a new phone with phone backup off;
 *  4. the recovery code (asks the user) — only when nothing above has it, and only with a UI.
 */
object KeySources {
    enum class Source { CACHE, BLOCK_STORE, ESCROW, RECOVERY_CODE }

    fun order(env: SecureEnvelope, canAskUser: Boolean): List<Source> = buildList {
        add(Source.CACHE)
        add(Source.BLOCK_STORE)
        if (env.escrow != null) add(Source.ESCROW)
        if (env.recovery != null && canAskUser) add(Source.RECOVERY_CODE)
    }

    /**
     * The key file is rewritten with a Drive escrow once this phone holds the keyring: every key
     * file made before 0.2.10 (Block Store and/or recovery code only) gets one at the next sign-in
     * or backup, so the Google account alone opens the account's backups from then on.
     */
    fun needsEscrow(env: SecureEnvelope): Boolean = env.escrow == null
}
