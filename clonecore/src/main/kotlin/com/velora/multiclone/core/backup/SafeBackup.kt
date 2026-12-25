package com.velora.multiclone.core.backup

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 0.2.22 «پشتیبان رمزدار» (owner 2026-12-25): copies (data, keys, accounts) must survive
 * uninstalling Hamzad and a factory reset. Encrypted with the user's own password
 * ([BackupCrypto.KeySpec.Password], [PasswordKey]) and written to two places the user owns:
 *  - a folder on the phone picked once with the system file picker (Storage Access Framework):
 *    files there are not removed when Hamzad is uninstalled;
 *  - the Hamzad folder in the user's own Google Drive (appDataFolder): survives a reset.
 * Pure decisions only (names, pruning, the restore plan, the first-run offer); JVM-tested.
 */
object SafeBackup {
    /** Phone-folder file names: "hamzad-safe-<UTC yyyyMMdd-HHmmss>-<install8>.hmzb". */
    const val FILE_PREFIX = "hamzad-safe-"
    const val EXT = ".hmzb"
    /** Drive names say nothing: "hz-p-<24 hex>.bin" (app names, dates stay inside the file). */
    const val DRIVE_PREFIX = "hz-p-"
    /** Backups of this install kept in each place; older ones of this install are removed. */
    const val KEEP_PER_INSTALL = 5
    /** Drive appProperties key marking a password backup (value "1"). */
    const val PROP_PASSWORD = "hmzPw"

    enum class Where { PHONE, DRIVE }

    /** A backup file found in one place. [installTag] = first 8 chars of the install id that made it. */
    data class Stored(
        val id: String,
        val name: String,
        val where: Where,
        val createdAt: Long,
        val size: Long,
        val installTag: String?,
        val cloneCount: Int? = null,
    )

    private fun utc(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    fun installTag(installId: String): String =
        installId.filter { it.isLetterOrDigit() }.lowercase().take(8).ifEmpty { "00000000" }

    fun fileName(at: Long, installId: String): String =
        FILE_PREFIX + utc("yyyyMMdd-HHmmss").format(Date(at)) + "-" + installTag(installId) + EXT

    private val NAME = Regex("^" + Regex.escape(FILE_PREFIX) + "(\\d{8}-\\d{6})-([0-9a-z]{1,8})" + Regex.escape(EXT) + "$")

    /** A phone-folder file of ours, or null for anything else in the folder. */
    fun parseFile(id: String, name: String, size: Long): Stored? {
        val m = NAME.matchEntire(name) ?: return null
        val at = runCatching { utc("yyyyMMdd-HHmmss").parse(m.groupValues[1])?.time }.getOrNull() ?: return null
        return Stored(id, name, Where.PHONE, at, size, m.groupValues[2])
    }

    fun isDriveName(name: String) = name.startsWith(DRIVE_PREFIX) && name.endsWith(".bin")

    fun driveProps(createdAt: Long, installId: String, cloneCount: Int): Map<String, String> = linkedMapOf(
        PROP_PASSWORD to "1",
        "hmzCreated" to createdAt.toString(),
        "hmzInstall" to installTag(installId),
        "hmzClones" to cloneCount.toString(),
    )

    fun parseDrive(id: String, name: String, size: Long, props: Map<String, String>?): Stored? {
        if (!isDriveName(name) || props?.get(PROP_PASSWORD) != "1") return null
        val at = props["hmzCreated"]?.toLongOrNull() ?: return null
        return Stored(id, name, Where.DRIVE, at, size, props["hmzInstall"], props["hmzClones"]?.toIntOrNull())
    }

    /**
     * Backups to delete after a new one was written: only this install's, beyond the newest
     * [keep]. Backups of another install (the phone before a reset / reinstall) are never removed
     * automatically, so a fresh install can never prune away the backup it should restore.
     */
    fun toPrune(list: List<Stored>, installId: String, keep: Int = KEEP_PER_INSTALL): List<Stored> {
        val tag = installTag(installId)
        return list.filter { it.installTag == tag }.sortedByDescending { it.createdAt }.drop(keep)
    }

    /** Both places in one list, newest first. */
    fun merged(phone: List<Stored>, drive: List<Stored>): List<Stored> =
        (phone + drive).sortedWith(compareByDescending<Stored> { it.createdAt }.thenBy { it.where })

    /**
     * Restore plan: the chosen copies of a backup go into FREE slots only; a live copy on this
     * phone is never replaced or moved aside. A copy whose slot is taken here goes to the lowest
     * free slot of that app (if any). Copies whose app is not installed on the phone are listed in
     * [Plan.missingApps]; copies with no free slot left in [Plan.noSlot].
     */
    data class Plan(
        val steps: List<BackupPlanner.Step>,
        val missingApps: List<BackupManifest.Entry>,
        val noSlot: List<BackupManifest.Entry>,
    )

    fun plan(
        entries: List<BackupManifest.Entry>,
        chosen: Set<String>,
        existing: Map<String, Set<Int>>,
        installedApps: Set<String>,
        maxPerApp: Int = com.velora.multiclone.core.ClonePlanner.MAX_CLONES_PER_APP,
    ): Plan {
        val picked = entries.filter { it.key in chosen }
        val items = BackupPlanner.plan(picked, existing, installedApps)
        val steps = BackupPlanner.steps(items, existing, BackupPlanner.ConflictChoice.AS_NEW_COPY, maxPerApp)
        check(steps.none { it.replace }) { "safe restore must never replace" }
        val placed = steps.map { it.entry.key }.toSet()
        val missing = items.filter { it.action == BackupPlanner.Action.MISSING_APP }.map { it.entry }
        val noSlot = picked.filter { it.key !in placed && it !in missing }
        return Plan(steps, missing, noSlot)
    }

    /**
     * The one-time offer on the first start after a (re)install: only when backups were found,
     * the phone has no copies yet, nothing was restored or set up here, and it was not answered.
     */
    fun offerRestore(found: Int, phoneHasCopies: Boolean, setUpHere: Boolean, answered: Boolean): Boolean =
        found > 0 && !phoneHasCopies && !setUpHere && !answered

    /** Automatic backup runs only with a password key and at least one place, and copies to save. */
    fun autoReady(hasKey: Boolean, hasFolder: Boolean, hasDrive: Boolean, cloneCount: Int): Boolean =
        hasKey && (hasFolder || hasDrive) && cloneCount > 0
}
