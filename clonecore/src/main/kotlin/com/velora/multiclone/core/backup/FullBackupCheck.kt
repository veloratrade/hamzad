package com.velora.multiclone.core.backup

/**
 * «این نسخه‌ها برای بکاپ کامل یک بار ورود دوباره لازم دارند»: copies that still keep a key in the
 * phone's hardware keystore (made before full restore was on, or a key software cannot stand in
 * for: hardware attestation, fingerprint / screen-lock bound). Such a key cannot leave the phone,
 * so after a restore that app asks for its sign-in once. Pure rules (unit tested).
 */
object FullBackupCheck {
    /** A real-keystore key of a copy: its slot, package and the copy's own alias. */
    data class RealKey(val slot: Int, val packageName: String, val alias: String)

    /** Parses KeystoreNamespace.owner()'s {slot, package, alias}; null when it is not one. */
    fun realKey(owner: Array<String>?): RealKey? {
        if (owner == null || owner.size != 3) return null
        val slot = owner[0].toIntOrNull() ?: return null
        if (slot < 0 || owner[1].isEmpty() || owner[2].isEmpty()) return null
        return RealKey(slot, owner[1], owner[2])
    }

    /**
     * The copies among [copies] (package, slot) with at least one hardware key that the copy has
     * not deleted ([hidden]: deleted while in full-restore mode, kept but no longer used),
     * in the order of [copies].
     */
    fun copiesWithHardwareKeys(
        keys: Collection<RealKey>,
        copies: List<Pair<String, Int>>,
        hidden: (RealKey) -> Boolean = { false },
    ): List<Pair<String, Int>> {
        val live = keys.filterNot(hidden).mapTo(HashSet()) { it.packageName to it.slot }
        return copies.filter { it in live }.distinct()
    }
}
