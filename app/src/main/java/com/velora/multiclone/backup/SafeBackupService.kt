package com.velora.multiclone.backup

import android.content.Context
import android.util.Log
import com.velora.multiclone.CrashLog
import com.velora.multiclone.core.backup.BackupArchive
import com.velora.multiclone.core.backup.BackupCrypto
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.PasswordKey
import com.velora.multiclone.core.backup.SafeBackup
import com.velora.multiclone.core.backup.SafeSync
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * 0.2.22 «پشتیبان رمزدار» (owner 2026-12-25). Everything blocks: call from a background thread.
 * The archive is the same as every Hamzad backup (BackupService.writeBackup: per copy its data,
 * de, Android/data, software keys and AccountManager accounts, plus the manifest), encrypted
 * with the user's password ([BackupCrypto.KeySpec.Password] / [PasswordKey]) and written to the
 * picked phone folder and/or the user's Google Drive ([SafeSync]). Restore puts the chosen copies
 * into free slots only, never over a live copy ([SafeBackup.plan]).
 */
object SafeBackupService {
    private const val TAG = "HamzadSafeBackup"
    private val lock = Any()

    class NotReady(val reason: Reason) : IOException(reason.name)
    enum class Reason { NO_PASSWORD, NO_PLACE, NO_COPIES }

    class WrongPassword : IOException("wrong password")

    private fun tempDir(c: Context) = File(c.cacheDir, "safe-tmp").apply { mkdirs() }

    fun cleanTemp(c: Context) {
        tempDir(c).listFiles()?.forEach { it.delete() } // our own cache files only
    }

    /** The phone folder (picked SAF folder, or the debug test directory), when set up. */
    fun folderPlace(c: Context): SafeSync.Place? {
        SafePrefs.testDir(c)?.let { return DirPlace(File(it)) }
        val uri = SafePrefs.folder(c) ?: return null
        val held = c.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return if (held) SafFolderPlace(c, uri) else null
    }

    /**
     * The Drive place, when connected and a token can be had without a screen. Null when not
     * connected; throws [NeedsConsent] when Google wants the user to approve again.
     */
    fun drivePlace(c: Context): SafeSync.Place? {
        val email = SafePrefs.driveAccount(c) ?: return null
        val token = GoogleAuth.tokenBlocking(c, email) ?: throw NeedsConsent()
        return DrivePlace(DriveClient(token) { old -> GoogleAuth.clearTokenBlocking(c, old); GoogleAuth.tokenBlocking(c, email) })
    }

    class NeedsConsent : IOException("drive needs consent")

    data class Places(val list: List<SafeSync.Place>, val errors: Map<SafeBackup.Where, Throwable>)

    fun places(c: Context): Places {
        val out = ArrayList<SafeSync.Place>()
        val errors = LinkedHashMap<SafeBackup.Where, Throwable>()
        runCatching { folderPlace(c) }.onSuccess { it?.let(out::add) }.onFailure { errors[SafeBackup.Where.PHONE] = it }
        runCatching { drivePlace(c) }.onSuccess { it?.let(out::add) }.onFailure { errors[SafeBackup.Where.DRIVE] = it }
        return Places(out, errors)
    }

    data class BackupOutcome(val manifest: BackupManifest, val sync: SafeSync.Outcome, val placeErrors: Map<SafeBackup.Where, Throwable>)

    /** Makes one encrypted backup of every copy and stores it in every place set up. */
    fun backupNow(c: Context, kind: String): BackupOutcome = synchronized(lock) {
        val derived = SafePrefs.derived(c) ?: throw NotReady(Reason.NO_PASSWORD)
        val places = places(c)
        if (places.list.isEmpty()) {
            places.errors.values.firstOrNull()?.let { throw it }
            throw NotReady(Reason.NO_PLACE)
        }
        val clones = BackupService.listClones(c)
        if (clones.isEmpty()) throw NotReady(Reason.NO_COPIES)
        val tmp = File(tempDir(c), "safe-${System.currentTimeMillis()}${SafeBackup.EXT}")
        try {
            val manifest = FileOutputStream(tmp).use { out ->
                BackupService.writeBackup(
                    c, out, BackupCrypto.KeySpec.PasswordKey(derived, SafePrefs.hint(c)), kind, clones, stopClones = false,
                )
            }
            val sync = SafeSync.distribute(tmp, manifest.createdAt, BackupPrefs.installId(c), manifest.clones.size, places.list)
            val errors = LinkedHashMap(places.errors).apply { putAll(sync.errors) }
            for ((w, t) in errors) CrashLog.record("safe backup to $w", t)
            Log.i(TAG, "backup ${manifest.clones.size} copies -> ${sync.written} errors=${errors.keys} pruned=${sync.pruned} size=${tmp.length()}")
            SafePrefs.recordBackup(c, if (sync.anyWritten) manifest.createdAt else SafePrefs.lastBackupAt(c),
                errors.entries.firstOrNull()?.let { "${it.key}: ${it.value.javaClass.simpleName}" })
            if (!sync.anyWritten) throw errors.values.firstOrNull() ?: IOException("no place written")
            return BackupOutcome(manifest, sync, errors)
        } finally {
            tmp.delete()
        }
    }

    /** Every backup in the places set up, newest first. */
    fun list(c: Context): Pair<List<SafeBackup.Stored>, Map<SafeBackup.Where, Throwable>> {
        val p = places(c)
        val (all, errors) = SafeSync.listAll(p.list)
        return all to (p.errors + errors)
    }

    /** The optional hint stored with a backup (read from its header), or null. */
    fun hintOf(file: File): String? = runCatching {
        (FileInputStream(file).use { BackupCrypto.peekHeader(it) } as? BackupCrypto.HeaderInfo.Password)?.hint
    }.getOrNull()

    /** Downloads (Drive) or copies (folder) a backup to a temp file so it can be read twice. */
    fun fetch(c: Context, s: SafeBackup.Stored): File {
        val place = places(c).list.firstOrNull { it.where == s.where } ?: throw NotReady(Reason.NO_PLACE)
        val tmp = File(tempDir(c), "restore-${System.currentTimeMillis()}${SafeBackup.EXT}")
        try {
            FileOutputStream(tmp).use { place.download(s, it) }
        } catch (t: Throwable) {
            tmp.delete(); throw t
        }
        return tmp
    }

    /** A file the user picked (ACTION_OPEN_DOCUMENT) copied to a temp file. */
    fun fetchUri(c: Context, uri: android.net.Uri): File {
        val tmp = File(tempDir(c), "picked-${System.currentTimeMillis()}${SafeBackup.EXT}")
        try {
            (c.contentResolver.openInputStream(uri) ?: throw IOException("not readable")).use { i ->
                FileOutputStream(tmp).use { i.copyTo(it, 256 * 1024) }
            }
        } catch (t: Throwable) {
            tmp.delete(); throw t
        }
        return tmp
    }

    /**
     * Opens a fetched backup with [password]. Wrong password -> [WrongPassword] (nothing read,
     * nothing changed); damaged / newer -> BackupService.UserMessage.
     */
    fun open(file: File, password: CharArray): BackupService.Opened {
        val spec = BackupCrypto.KeySpec.Password(password.copyOf())
        val manifest = try {
            BackupCrypto.decrypt(BufferedInputStream(FileInputStream(file))) { spec }.use { BackupArchive.readManifest(it) }
        } catch (e: BackupManifest.NewerFormat) {
            throw BackupService.UserMessage(Msg.NEWER_FORMAT)
        } catch (e: Exception) {
            if (BackupCrypto.isWrongKey(e)) throw WrongPassword()
            if (e is BackupCrypto.CorruptBackup || e is BackupArchive.BadArchive || e is BackupManifest.Companion.InvalidManifest) {
                throw BackupService.UserMessage(Msg.DAMAGED)
            }
            throw e
        }
        return BackupService.Opened(file, manifest, spec, temp = true)
    }

    data class RestoreOutcome(
        val restored: List<String>,
        val failed: Map<String, String>,
        val missingApps: List<String>,
        val noSlot: List<String>,
        val slots: Map<String, Int>,
    )

    private fun phoneHas(c: Context, pkg: String) =
        runCatching { c.packageManager.getApplicationInfo(pkg, 0); true }.getOrDefault(false)

    /**
     * Restores the [chosen] copies ("pkg@slot" of the backup) into free slots. Never replaces or
     * moves a live copy. When this install has no backup password yet, [password] becomes it (so
     * the automatic backup continues with the same password after a reinstall).
     */
    fun restore(c: Context, opened: BackupService.Opened, chosen: Set<String>, password: CharArray?): RestoreOutcome = synchronized(lock) {
        val existing = BackupService.listClones(c).groupBy { it.packageName }.mapValues { e -> e.value.mapTo(HashSet()) { it.slot } }
        val installed = opened.manifest.clones.map { it.packageName }.filter { phoneHas(c, it) }.toSet()
        val plan = SafeBackup.plan(opened.manifest.clones, chosen, existing, installed)
        val missing = plan.missingApps.map { it.customName ?: it.appLabel }
        val r = BackupService.restore(c, opened, plan.steps, missing)
        if (password != null && !SafePrefs.hasPassword(c)) {
            runCatching {
                SafePrefs.setDerived(c, PasswordKey.derive(password), hintOf(opened.file))
            }.onFailure { CrashLog.record("safe restore keep password", it) }
        }
        SafePrefs.setOfferAnswered(c)
        runCatching { SafeBackupWorker.sync(c) }
        Log.i(TAG, "restore ${plan.steps.joinToString { "${it.entry.key}->${it.targetSlot}" }} failed=${r.failed.keys} missing=$missing noSlot=${plan.noSlot.map { it.key }}")
        return RestoreOutcome(r.restored, r.failed, missing, plan.noSlot.map { it.customName ?: it.appLabel },
            plan.steps.associate { it.entry.key to it.targetSlot })
    }
}
