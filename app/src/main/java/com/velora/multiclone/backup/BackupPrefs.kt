package com.velora.multiclone.backup

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.velora.multiclone.BuildConfig
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Backup state in the host app's own preferences (never inside a copy). The account's backup key
 * is cached here wrapped by a non-exportable Android Keystore key, so periodic backups run
 * without asking anything; the master copy of the key lives in the user's Drive appDataFolder.
 */
object BackupPrefs {
    private const val PREFS = "multiclone_backup"
    private const val KEYSTORE_ALIAS = "multiclone_backup_cache_v1"

    /** The feature is built in only when the owner's OAuth Web client ID was set at build time. */
    val googleConfigured: Boolean get() = BuildConfig.HAMZAD_WEB_CLIENT_ID.isNotBlank()
    val webClientId: String get() = BuildConfig.HAMZAD_WEB_CLIENT_ID

    private fun p(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Random id of this install (not a hardware id): tells this phone's automatic backups apart. */
    fun installId(c: Context): String {
        p(c).getString("install_id", null)?.let { return it }
        val id = UUID.randomUUID().toString()
        p(c).edit().putString("install_id", id).apply()
        return id
    }

    fun account(c: Context): String? = p(c).getString("account", null)
    fun accountName(c: Context): String? = p(c).getString("account_name", null)

    fun setAccount(c: Context, email: String?, name: String?) {
        p(c).edit().putString("account", email).putString("account_name", name).apply()
    }

    /** Automatic backup: on by default once signed in. */
    fun autoEnabled(c: Context): Boolean = p(c).getBoolean("auto", true)
    fun setAutoEnabled(c: Context, on: Boolean) = p(c).edit().putBoolean("auto", on).apply()

    fun lastBackupAt(c: Context): Long = p(c).getLong("last_backup_at", 0)
    fun lastError(c: Context): String? = p(c).getString("last_error", null)

    fun recordBackup(c: Context, at: Long) =
        p(c).edit().putLong("last_backup_at", at).remove("last_error").apply()

    fun recordError(c: Context, message: String?) = p(c).edit().putString("last_error", message).apply()

    /** True once the restore offer after sign-in was answered for this account. */
    fun restoreOfferDone(c: Context, email: String): Boolean = p(c).getBoolean("offer_done_" + email.lowercase(), false)
    fun setRestoreOfferDone(c: Context, email: String) = p(c).edit().putBoolean("offer_done_" + email.lowercase(), true).apply()

    fun firstRunPromptShown(c: Context): Boolean = p(c).getBoolean("first_run_prompt", false)
    fun setFirstRunPromptShown(c: Context) = p(c).edit().putBoolean("first_run_prompt", true).apply()

    /** 0.2.20 «ادامه به‌عنوان مهمان»: the app without Google sign-in / cloud backup (remembered; ends on sign-in). */
    fun guest(c: Context): Boolean = p(c).getBoolean("guest", false)
    fun setGuest(c: Context, on: Boolean) = p(c).edit().putBoolean("guest", on).apply()

    // ---- cached account key ----

    private fun cacheKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun slot(email: String) = "key_" + email.lowercase()

    fun cachedKey(c: Context, email: String): ByteArray? = runCatching {
        val s = p(c).getString(slot(email), null) ?: return null
        val raw = Base64.decode(s, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, cacheKey(), GCMParameterSpec(128, raw, 0, 12))
        cipher.doFinal(raw, 12, raw.size - 12)
    }.getOrNull()

    fun cacheKey(c: Context, email: String, key: ByteArray) {
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, cacheKey())
            val out = cipher.iv + cipher.doFinal(key)
            p(c).edit().putString(slot(email), Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        }
    }

    /** Any small secret for this phone only, wrapped by this phone's Android Keystore key. */
    fun cachedBlob(c: Context, slot: String): ByteArray? = runCatching {
        val s = p(c).getString(slot, null) ?: return null
        val raw = Base64.decode(s, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, cacheKey(), GCMParameterSpec(128, raw, 0, 12))
        cipher.doFinal(raw, 12, raw.size - 12)
    }.getOrNull()

    fun cacheBlob(c: Context, slot: String, bytes: ByteArray) {
        runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, cacheKey())
            val out = cipher.iv + cipher.doFinal(bytes)
            p(c).edit().putString(slot, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
        }
    }

    fun forgetAccount(c: Context) {
        val e = account(c)
        val ed = p(c).edit().remove("account").remove("account_name")
        if (e != null) ed.remove(slot(e)).remove("ring_" + e.lowercase())
        ed.apply()
    }
}
