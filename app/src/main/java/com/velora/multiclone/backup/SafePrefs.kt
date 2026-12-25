package com.velora.multiclone.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.velora.multiclone.core.backup.PasswordKey

/**
 * 0.2.22 «پشتیبان رمزدار» state, in the host app's own preferences. The password is never saved:
 * only the key derived from it (Argon2id + its salt), wrapped by this phone's non-exportable
 * Android Keystore key (BackupPrefs.cacheBlob), so automatic backups run without asking.
 * All of this is gone when Hamzad is uninstalled; the backups themselves are not.
 */
object SafePrefs {
    private const val PREFS = "multiclone_safe_backup"
    private const val KEY_SLOT = "safe_password_key_v1"

    private fun p(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun derived(c: Context): PasswordKey.Derived? =
        BackupPrefs.cachedBlob(c, KEY_SLOT)?.let { PasswordKey.Derived.decode(it) }

    fun hasPassword(c: Context): Boolean = p(c).getBoolean("has_password", false) && derived(c) != null

    fun setDerived(c: Context, d: PasswordKey.Derived, hint: String?) {
        BackupPrefs.cacheBlob(c, KEY_SLOT, d.encode())
        p(c).edit().putBoolean("has_password", true).putString("hint", PasswordKey.cleanHint(hint))
            .putLong("password_set_at", System.currentTimeMillis()).apply()
    }

    fun hint(c: Context): String? = p(c).getString("hint", null)

    /** The phone folder picked with the system picker (persisted tree permission), or null. */
    fun folder(c: Context): Uri? = p(c).getString("folder", null)?.let { Uri.parse(it) }
    fun folderName(c: Context): String? = p(c).getString("folder_name", null)
    fun setFolder(c: Context, uri: Uri?, name: String?) {
        p(c).edit().putString("folder", uri?.toString()).putString("folder_name", name).apply()
    }

    /** Debug builds only: a plain directory used instead of the picked folder (emulator smoke). */
    fun testDir(c: Context): String? = if (com.velora.multiclone.BuildConfig.DEBUG) p(c).getString("test_dir", null) else null
    fun setTestDir(c: Context, path: String?) = p(c).edit().putString("test_dir", path).apply()

    /** The Google account whose Drive (appDataFolder) gets the backups, or null. */
    fun driveAccount(c: Context): String? = p(c).getString("drive_account", null)
    fun setDriveAccount(c: Context, email: String?) = p(c).edit().putString("drive_account", email).apply()

    fun lastBackupAt(c: Context): Long = p(c).getLong("last_backup_at", 0)
    fun lastError(c: Context): String? = p(c).getString("last_error", null)
    fun recordBackup(c: Context, at: Long, error: String?) {
        val e = p(c).edit().putLong("last_backup_at", at)
        if (error == null) e.remove("last_error") else e.putString("last_error", error)
        e.apply()
    }
    fun recordError(c: Context, error: String?) = p(c).edit().putString("last_error", error).apply()

    /** The first-run restore offer was answered (or a restore / setup happened here). */
    fun offerAnswered(c: Context): Boolean = p(c).getBoolean("offer_answered", false)
    fun setOfferAnswered(c: Context) = p(c).edit().putBoolean("offer_answered", true).apply()

    fun setUpHere(c: Context): Boolean = hasPassword(c) || folder(c) != null || driveAccount(c) != null
}
