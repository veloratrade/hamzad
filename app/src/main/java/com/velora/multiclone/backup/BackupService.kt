package com.velora.multiclone.backup

import android.content.Context
import android.os.Build
import android.os.Looper
import android.util.Log
import com.velora.multiclone.CrashLog
import com.velora.multiclone.Engine
import com.velora.multiclone.CloneLook
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.backup.BackupArchive
import com.velora.multiclone.core.backup.BackupCrypto
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.BackupPlanner
import com.velora.multiclone.core.backup.BackupSummary
import com.velora.multiclone.core.backup.FullBackupCheck
import com.velora.multiclone.core.backup.KeyEnvelope
import com.velora.multiclone.core.backup.Keyring
import com.velora.multiclone.core.backup.RecoveryCode
import com.velora.multiclone.core.backup.KeySources
import com.velora.multiclone.core.backup.SecureEnvelope
import com.velora.multiclone.core.backup.RestoreSafety
import com.velora.multiclone.core.backup.LookRestore
import com.velora.multiclone.core.HomeLayouts
import com.velora.multiclone.HomeLayoutStore
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.CloneLabels
import top.niunaijun.blackbox.core.CloneStyles
import top.niunaijun.blackbox.core.env.BEnvironment
import top.niunaijun.blackbox.core.softks.FullRestore
import top.niunaijun.blackbox.core.softks.SoftKeyStore
import top.niunaijun.blackbox.fake.frameworks.BAccountManager
import top.niunaijun.blackbox.utils.KeystoreNamespace

/**
 * Backup and restore of copies. Everything here blocks: call it from a background thread
 * (BackupJobs for the screen, BackupWorker for the periodic backup), never the UI thread.
 *
 * Saved for each copy: its virtual data as the engine stores it (see BackupArchive: private
 * data, device-encrypted data, its Android/data folder) and its name. The apps themselves are
 * not saved: a copy runs from the app installed on the phone, so on restore that app must be
 * installed on the phone (from its store) first.
 *
 * Local data is never deleted: a restore only adds copies, or with REPLACE (chosen explicitly)
 * first moves the copy's current data to a "restore-safety" folder.
 *
 * Full restore («بازگردانی کامل حساب»): a copy's software keystore (its key list, decrypted from
 * this install's master key) goes into the archive, which BackupCrypto encrypts with the
 * account's backup key; on restore it is re-encrypted with the new install's master key before
 * the copy can start, and the option is turned on again for that copy.
 */
object BackupService {
    private const val TAG = "MultiCloneBackup"
    const val BACKUP_PREFIX = "hamzad-backup-"
    /** 0.2.9 final: Drive names say nothing (no app name, version or date): "hz-b-<random>.bin". */
    const val DRIVE_PREFIX = "hz-b-"
    const val EXT = ".hmzb"

    /** An error whose message is already user-facing Persian. */
    class UserMessage(message: String) : IOException(message)

    /** Asked for the optional passphrase when the account key is protected by one. */
    fun interface PassphraseProvider {
        /** Null = the user cancelled. [wrongBefore]: the previous one did not match. */
        fun passphrase(wrongBefore: Boolean): CharArray?
    }

    enum class Stage { PREPARING, PACKING, UPLOADING, DOWNLOADING, RESTORING }

    fun interface ProgressListener {
        fun onProgress(stage: Stage, done: Long, total: Long)
    }

    private val NO_PROGRESS = ProgressListener { _, _, _ -> }

    // ---- engine helpers (blocking) ----

    private fun <T> await(start: ((Result<T>) -> Unit) -> Unit): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "backup call on the UI thread" }
        val latch = CountDownLatch(1)
        var out: Result<T>? = null
        start { out = it; latch.countDown() }
        if (!latch.await(3, TimeUnit.MINUTES)) throw IOException("engine did not answer")
        return out!!.getOrThrow()
    }

    private fun <T> engine(task: () -> T): T = await { done -> Engine.run(task, done) }

    /**
     * The copies to back up: the engine's list plus every copy saved on disk that the engine did
     * not load (its phone app uninstalled / archived / mid-update). Before, such a hidden copy
     * was left out of the automatic backups, and pruning then dropped the older backups that
     * still had it. Throws when the engine could not be asked (never "no copies").
     */
    fun listClones(context: Context): List<Clone> {
        val live = await<List<Clone>> { done -> Engine.read({ Engine.listClones(context.applicationContext) }, done) }
        val disk = Engine.listClonesFromDisk(context.applicationContext)
        val hidden = com.velora.multiclone.core.CloneList.hiddenOnDisk(live, disk)
        if (hidden.isNotEmpty()) Log.w(TAG, "backing up copies the engine did not load: " + hidden.joinToString { it.packageName + "@" + it.slot })
        return com.velora.multiclone.core.CloneList.union(live, disk)
    }

    private fun parts(pkg: String, slot: Int): Map<String, File> {
        val m = LinkedHashMap<String, File>()
        m[BackupArchive.PART_DATA] = BEnvironment.getDataDir(pkg, slot)
        m[BackupArchive.PART_DE] = BEnvironment.getDeDataDir(pkg, slot)
        if (BEnvironment.getExternalVirtualRoot() != null) {
            m[BackupArchive.PART_EXT] = BEnvironment.getExternalDataDir(pkg, slot)
        }
        return m
    }

    private fun versionOf(context: Context, pkg: String): Pair<String?, Long?> = runCatching {
        val pi = context.packageManager.getPackageInfo(pkg, 0)
        pi.versionName to (if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong())
    }.getOrDefault(null to null)

    private fun phoneHas(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(pkg, 0); true }.getOrDefault(false)

    // ---- account keys (0.2.9 final: never readable in Drive) ----

    /**
     * Shows a new recovery code once and asks for one (called from a background thread; blocks
     * until the user answered). The default path with Google Block Store E2EE never uses it.
     */
    interface RecoveryUi {
        /** [code] made on this phone; true once the user says it is saved, false = cancelled. */
        fun showNewCode(code: String): Boolean

        /** The recovery code as typed, or null when cancelled. [wrongBefore]: the last one did not match. */
        fun askCode(wrongBefore: Boolean): CharArray?
    }

    /**
     * The account's keyring (see Keyring / SecureEnvelope / KeySources, docs/backup.md):
     *  1. this phone's cached copy (wrapped by a key of this phone's Android Keystore), when it
     *     matches the key file in Drive;
     *  2. Google Block Store (this phone, or restored with the phone's own restore);
     *  3. 0.2.10: the Drive escrow in the key file (the Google account alone is enough: after
     *     «Clear storage», reinstall or on a new phone with phone backup off);
     *  4. the recovery code ([ui] asks for it), for key files made before 0.2.10 on a phone that
     *     has none of the above;
     *  5. none yet: made now, with Block Store (when E2EE is available) and the Drive escrow. The
     *     key of the old plain/passphrase key file (if any) is kept in the ring so older backups
     *     still open. A recovery code is optional («ساخت کد بازیابی تازه»).
     * A key file without an escrow (made before 0.2.10) gets one as soon as this phone holds the
     * keyring.
     */
    fun accountKeyring(context: Context, drive: DriveClient, email: String, ui: RecoveryUi?, passphrase: PassphraseProvider?): Keyring {
        val file = drive.list(SecureEnvelope.FILE_NAME).minByOrNull { it.createdTime }
        if (file != null) {
            val env = SecureEnvelope.parse(String(drive.downloadBytes(file.id)))
            var ring: Keyring? = null
            var fromBlockStore = false
            for (src in KeySources.order(env, canAskUser = ui != null)) {
                ring = when (src) {
                    KeySources.Source.CACHE -> cachedRing(context, email)?.takeIf { env.matches(it) }
                    KeySources.Source.BLOCK_STORE -> BlockStoreKeys.retrieve(context)
                        ?.let { runCatching { Keyring.parse(it) }.getOrNull() }?.takeIf { env.matches(it) }
                        ?.also { fromBlockStore = true }
                    KeySources.Source.ESCROW -> runCatching { env.openWithEscrow() }
                        .onFailure { Log.w(TAG, "Drive escrow does not open: $it") }.getOrNull()
                    KeySources.Source.RECOVERY_CODE -> openWithCode(env, ui)
                }
                if (ring != null) {
                    if (src != KeySources.Source.CACHE) {
                        BackupPrefs.cacheBlob(context, ringSlot(email), ring.serialize())
                        if (!fromBlockStore) BlockStoreKeys.store(context, ring.serialize(), cloud = BlockStoreKeys.e2eeAvailable(context) == true)
                    }
                    Log.i(TAG, "keyring from $src")
                    break
                }
            }
            val found = ring ?: throw UserMessage(if (env.recovery != null) Msg.NEEDS_CODE else Msg.KEYS_NOT_ON_PHONE)
            if (KeySources.needsEscrow(env)) {
                runCatching { drive.updateBytes(file.id, env.withEscrow(found).toJson().toByteArray()) }
                    .onSuccess { Log.i(TAG, "Drive escrow added to the key file") }
                    .onFailure { Log.w(TAG, "Drive escrow not added (next time): $it") }
            }
            return found
        }
        val legacy = legacyKey(context, drive, email, passphrase)
        val fresh = Keyring.new()
        val ring = if (legacy == null) fresh else Keyring(listOf(legacy) + fresh.keys, fresh.currentId)
        val e2ee = BlockStoreKeys.e2eeAvailable(context) == true
        val inBlockStore = BlockStoreKeys.store(context, ring.serialize(), cloud = e2ee)
        val env = SecureEnvelope.create(ring, blockStore = e2ee && inBlockStore, recoveryCode = null, escrow = true)
        drive.uploadBytes(env.toJson().toByteArray(), SecureEnvelope.FILE_NAME)
        BackupPrefs.cacheBlob(context, ringSlot(email), ring.serialize())
        // two phones making one at the same moment: the oldest file wins, the same on every phone
        val oldest = drive.list(SecureEnvelope.FILE_NAME).minByOrNull { it.createdTime }
        if (oldest != null) {
            val winner = SecureEnvelope.parse(String(drive.downloadBytes(oldest.id)))
            if (!winner.matches(ring)) {
                Log.w(TAG, "another phone made the key file first; using it")
                return accountKeyring(context, drive, email, ui, passphrase)
            }
        }
        Log.i(TAG, "secure key file made: blockStore=${env.blockStore} escrow=true keys=${ring.keys.size}")
        return ring
    }

    /**
     * 0.2.10, right after a Google sign-in: makes sure the account's keyring is escrowed in Drive
     * (key file made, or an older one upgraded) without asking anything. A key file this phone
     * cannot open without a recovery code is left as it is (the code is asked at the first restore).
     */
    fun ensureEscrow(context: Context, drive: DriveClient, email: String) {
        runCatching { accountKeyring(context, drive, email, ui = null, passphrase = null) }
            .onFailure { Log.w(TAG, "escrow at sign-in skipped: $it") }
    }

    private fun ringSlot(email: String) = "ring_" + email.lowercase()

    private fun cachedRing(context: Context, email: String): Keyring? =
        BackupPrefs.cachedBlob(context, ringSlot(email))?.let { runCatching { Keyring.parse(it) }.getOrNull() }

    private fun openWithCode(env: SecureEnvelope, ui: RecoveryUi?): Keyring {
        if (env.recovery == null) throw UserMessage(Msg.KEYS_NOT_ON_PHONE)
        val u = ui ?: throw UserMessage(Msg.NEEDS_CODE)
        var wrong = false
        repeat(5) {
            val c = u.askCode(wrong) ?: throw UserMessage(Msg.NEEDS_CODE)
            try {
                if (!RecoveryCode.looksLikeCode(c)) { wrong = true; return@repeat }
                return env.openWithCode(c)
            } catch (e: BackupCrypto.WrongKey) {
                wrong = true
            } finally {
                c.fill(' ')
            }
        }
        throw UserMessage(Msg.CODE_WRONG)
    }

    /** The key of the pre-0.2.9-final key file ("hamzad-key.json"), kept only to open older backups. */
    private fun legacyKey(context: Context, drive: DriveClient, email: String, passphrase: PassphraseProvider?): ByteArray? {
        val file = drive.list(KeyEnvelope.FILE_NAME).minByOrNull { it.createdTime } ?: return null
        val env = KeyEnvelope.parse(String(drive.downloadBytes(file.id)))
        BackupPrefs.cachedKey(context, email)?.let { if (BackupCrypto.keyIdHex(it) == env.keyIdHex) return it }
        return if (!env.needsPassphrase) env.open() else openWithPassphrase(env, passphrase)
    }

    private fun openWithPassphrase(env: KeyEnvelope, provider: PassphraseProvider?): ByteArray {
        var wrong = false
        repeat(5) {
            val p = provider?.passphrase(wrong) ?: throw UserMessage(Msg.PASSPHRASE_NEEDED)
            try {
                return env.open(p)
            } catch (e: BackupCrypto.WrongKey) {
                wrong = true
            } finally {
                p.fill(' ')
            }
        }
        throw UserMessage(Msg.PASSPHRASE_WRONG)
    }

    /**
     * «کد بازیابی تازه»: a new recovery code for the account's keyring (shown once); the key
     * file in Drive is rewritten with it (an older code stops working). Keys never change, so
     * every backup stays readable.
     */
    fun newRecoveryCode(context: Context, drive: DriveClient, email: String, ui: RecoveryUi, passphrase: PassphraseProvider?) {
        val ring = accountKeyring(context, drive, email, ui, passphrase)
        val file = drive.list(SecureEnvelope.FILE_NAME).minByOrNull { it.createdTime } ?: throw IOException("key file missing")
        val old = SecureEnvelope.parse(String(drive.downloadBytes(file.id)))
        val code = RecoveryCode.generate()
        if (!ui.showNewCode(code)) throw UserMessage(Msg.CODE_NOT_SAVED)
        val env = SecureEnvelope.create(ring, blockStore = old.blockStore, recoveryCode = code.toCharArray(), escrow = true)
        drive.updateBytes(file.id, env.toJson().toByteArray())
    }

    /** Whether the account's key file asks for a recovery code on a phone without the keys (info for the screen). */
    fun keyProtection(drive: DriveClient): SecureEnvelope? =
        drive.list(SecureEnvelope.FILE_NAME).minByOrNull { it.createdTime }?.let { SecureEnvelope.parse(String(drive.downloadBytes(it.id))) }

    // ---- backup ----

    /**
     * Writes an encrypted backup of [clones] (null = all) to [out]. [stopClones]: close the copies
     * first so their databases are consistent (manual backup); the automatic backup does not
     * close a copy the user may be using.
     */
    fun writeBackup(
        context: Context,
        out: OutputStream,
        spec: BackupCrypto.KeySpec,
        kind: String,
        clones: List<Clone>? = null,
        stopClones: Boolean,
        progress: ProgressListener = NO_PROGRESS,
    ): BackupManifest {
        progress.onProgress(Stage.PREPARING, 0, 0)
        val list = clones ?: listClones(context)
        if (stopClones) {
            for (c in list) runCatching { engine { BlackBoxCore.get().stopPackage(c.packageName, c.slot) } }
        }
        // 0.2.11: each copy's look (PR #9: color, «سنجاق») goes into its entry; the name already did
        val styleColors = runCatching { CloneStyles.all() }.getOrDefault(emptyMap())
        val stylePins = runCatching { CloneStyles.pins() }.getOrDefault(emptyMap())
        val sources = list.map { c ->
            val (vn, vc) = versionOf(context, c.packageName)
            val keys = runCatching { FullRestore.exportPlain(c.slot, c.packageName) }
                .onFailure { CrashLog.record("backup software keys ${c.packageName}@${c.slot}", it) }.getOrNull()
            // «بازیابی کامل»: the copy's own AccountManager accounts (sign-in of apps that keep it there)
            val accounts = runCatching { engine { BAccountManager.get().exportAccounts(c.slot, c.packageName) } }
                .onFailure { CrashLog.record("backup accounts ${c.packageName}@${c.slot}", it) }.getOrNull()
            val blobs = LinkedHashMap<String, ByteArray>()
            if (keys != null) blobs[BackupArchive.KEYS_FILE] = keys
            if (accounts != null && accounts.isNotEmpty()) blobs[BackupArchive.ACCOUNTS_FILE] = accounts
            BackupArchive.Source(
                BackupManifest.Entry(
                    c.packageName, c.slot, c.appLabel, c.customName, vn, vc,
                    fullRestore = FullRestore.isOn(c.slot, c.packageName),
                    softKeys = if (keys != null) FullRestore.liveKeys(c.slot, c.packageName) else 0,
                    accounts = blobs.containsKey(BackupArchive.ACCOUNTS_FILE),
                    color = styleColors[CloneStyles.key(c.packageName, c.slot)],
                    pinSeq = stylePins[CloneStyles.key(c.packageName, c.slot)],
                    // 0.2.22: the account types in the backup (manifest, informational)
                    accountTypes = accountTypes(blobs[BackupArchive.ACCOUNTS_FILE]),
                ),
                parts(c.packageName, c.slot),
                blobs,
            )
        }
        val counted = sources.map { s ->
            val st = BackupArchive.scan(s)
            BackupArchive.Source(s.entry.copy(files = st.files, bytes = st.bytes), s.parts, s.blobs)
        }
        val (appVn, appVc) = versionOf(context, context.packageName)
        val manifest = BackupManifest(
            formatVersion = BackupManifest.versionFor(hasKeys = counted.any { it.blobs.isNotEmpty() }),
            appVersionName = appVn ?: "?",
            appVersionCode = appVc ?: 0,
            createdAt = System.currentTimeMillis(),
            device = BackupManifest.Device(Build.MANUFACTURER ?: "", Build.MODEL ?: "", Build.VERSION.SDK_INT, BackupPrefs.installId(context)),
            kind = kind,
            clones = counted.map { it.entry },
            // 0.2.23 «مدیریت کلون‌ها»: the home order and folders of these copies (optional field)
            homeLayout = runCatching {
                HomeLayouts.restrictTo(HomeLayoutStore.get(context), counted.map { it.entry.key }.toSet()).takeIf { !it.isEmpty }
            }.onFailure { CrashLog.record("backup home layout", it) }.getOrNull(),
        )
        val total = manifest.totalBytes
        BackupCrypto.encrypt(BufferedOutputStream(out, 256 * 1024), spec).use { enc ->
            BackupArchive.write(enc, manifest, counted, onFile = { progress.onProgress(Stage.PACKING, it, total) })
        }
        return manifest
    }

    private fun accountTypes(blob: ByteArray?): List<String> = if (blob == null) emptyList() else runCatching {
        top.niunaijun.blackbox.core.system.accounts.AccountsCodec.decode(blob).mapNotNull { it.type }.distinct().sorted()
    }.getOrDefault(emptyList())

    private fun tempDir(context: Context): File = File(context.cacheDir, "backup-tmp").apply { mkdirs() }

    private fun ensureSpace(dir: File, need: Long) {
        if (dir.usableSpace < need + 50L * 1024 * 1024) throw UserMessage(Msg.NO_SPACE)
    }

    private fun fileName(at: Long) =
        BACKUP_PREFIX + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(at)) + EXT

    private fun driveName() = DRIVE_PREFIX + BackupCrypto.randomBytes(12).joinToString("") { "%02x".format(it) } + ".bin"

    data class BackupResult(val manifest: BackupManifest?, val skippedEmpty: Boolean = false)

    /** Backs up to the user's Drive appDataFolder. Automatic backups with no copies are skipped. */
    fun backupToDrive(
        context: Context,
        drive: DriveClient,
        email: String,
        kind: String,
        stopClones: Boolean,
        passphrase: PassphraseProvider?,
        progress: ProgressListener = NO_PROGRESS,
        ui: RecoveryUi? = null,
    ): BackupResult {
        val clones = listClones(context)
        if (kind == BackupManifest.KIND_AUTO && !BackupPlanner.shouldRunAuto(clones.size)) return BackupResult(null, true)
        if (clones.isEmpty()) throw UserMessage(Msg.NOTHING_TO_BACK_UP)
        val ring = accountKeyring(context, drive, email, ui, passphrase)
        val dir = tempDir(context)
        val tmp = File(dir, "upload-${System.currentTimeMillis()}$EXT")
        try {
            val estimate = clones.sumOf { c -> parts(c.packageName, c.slot).values.sumOf { du(it) } }
            ensureSpace(dir, estimate)
            val manifest = FileOutputStream(tmp).use {
                writeBackup(context, it, BackupCrypto.KeySpec.Ring(ring), kind, clones, stopClones, progress)
            }
            val size = tmp.length()
            drive.upload(tmp, driveName(), manifest.summary().toPrivateProperties()) { done, _ ->
                progress.onProgress(Stage.UPLOADING, done, size)
            }
            BackupPrefs.recordBackup(context, manifest.createdAt)
            if (kind == BackupManifest.KIND_AUTO) prune(drive, BackupPrefs.installId(context))
            return BackupResult(manifest)
        } finally {
            tmp.delete() // our own temporary file, never user data
        }
    }

    private fun du(f: File): Long {
        if (!f.exists()) return 0
        var n = 0L
        f.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }.forEach { if (it.isFile) n += it.length() }
        return n
    }

    private fun prune(drive: DriveClient, installId: String) {
        runCatching {
            for (r in BackupPlanner.autoBackupsToPrune(remoteBackups(drive), installId)) drive.delete(r.id)
        }.onFailure { Log.w(TAG, "prune", it) }
    }

    fun remoteBackups(drive: DriveClient): List<BackupPlanner.Remote> =
        (drive.list(DRIVE_PREFIX) + drive.list(BACKUP_PREFIX)).distinctBy { it.id }.mapNotNull { f ->
            BackupSummary.fromProperties(f.appProperties)?.let { BackupPlanner.Remote(f.id, it) }
        }.sortedByDescending { it.summary.createdAt }

    // ---- restore ----

    /** A backup downloaded (or picked) and opened: its manifest and how to read it again. */
    class Opened(val file: File, val manifest: BackupManifest, val spec: BackupCrypto.KeySpec, private val temp: Boolean) {
        fun discard() {
            if (temp) file.delete()
        }
    }

    fun downloadFromDrive(
        context: Context,
        drive: DriveClient,
        email: String,
        fileId: String,
        sizeHint: Long,
        passphrase: PassphraseProvider?,
        progress: ProgressListener = NO_PROGRESS,
        ui: RecoveryUi? = null,
    ): Opened {
        val ring = accountKeyring(context, drive, email, ui, passphrase)
        val dir = tempDir(context)
        ensureSpace(dir, sizeHint)
        val tmp = File(dir, "download-${System.currentTimeMillis()}$EXT")
        try {
            FileOutputStream(tmp).use { out -> drive.download(fileId, out) { progress.onProgress(Stage.DOWNLOADING, it, sizeHint) } }
            return open(tmp, temp = true) { BackupCrypto.KeySpec.Ring(ring) }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Opens a backup file. [keyFor] supplies the key the header asks for (the account key, or a
     * passphrase for a file exported without a Google account).
     */
    fun open(file: File, temp: Boolean, keyFor: (BackupCrypto.HeaderInfo) -> BackupCrypto.KeySpec?): Opened {
        var used: BackupCrypto.KeySpec? = null
        val manifest = try {
            BackupCrypto.decrypt(BufferedInputStream(FileInputStream(file))) { info -> keyFor(info).also { used = it } }
                .use { BackupArchive.readManifest(it) }
        } catch (e: BackupManifest.NewerFormat) {
            throw UserMessage(Msg.NEWER_FORMAT)
        } catch (e: Exception) {
            if (BackupCrypto.isWrongKey(e)) throw UserMessage(Msg.WRONG_KEY)
            if (e is BackupCrypto.CorruptBackup || e is BackupArchive.BadArchive) throw UserMessage(Msg.DAMAGED)
            throw e
        }
        return Opened(file, manifest, used!!, temp)
    }

    fun headerOf(file: File): BackupCrypto.HeaderInfo = try {
        FileInputStream(file).use { BackupCrypto.peekHeader(it) }
    } catch (e: BackupCrypto.CorruptBackup) {
        throw UserMessage(Msg.DAMAGED)
    }

    fun plan(context: Context, opened: Opened): Pair<List<BackupPlanner.Item>, Map<String, Set<Int>>> {
        val existing = listClones(context).groupBy { it.packageName }.mapValues { e -> e.value.mapTo(HashSet()) { it.slot } }
        val installed = opened.manifest.clones.map { it.packageName }.filter { phoneHas(context, it) }.toSet()
        return BackupPlanner.plan(opened.manifest.clones, existing, installed) to existing
    }

    data class RestoreResult(val restored: List<String>, val failed: Map<String, String>, val missingApps: List<String>)

    /** Restores [steps] from [opened]. Never deletes anything on the phone. */
    fun restore(
        context: Context,
        opened: Opened,
        steps: List<BackupPlanner.Step>,
        missingApps: List<String>,
        progress: ProgressListener = NO_PROGRESS,
    ): RestoreResult {
        progress.onProgress(Stage.RESTORING, 0, 0)
        val failed = LinkedHashMap<String, String>()
        val ready = HashMap<String, BackupPlanner.Step>() // backup clone key -> step
        val stamp = RestoreSafety.newStamp(safetyRoots(), System.currentTimeMillis())
        for (s in steps) {
            val label = s.entry.customName ?: s.entry.appLabel
            try {
                engine {
                    runCatching { BlackBoxCore.get().createUser(s.targetSlot) }
                    if (!BlackBoxCore.get().isInstalled(s.entry.packageName, s.targetSlot)) {
                        val r = BlackBoxCore.get().installPackageAsUser(s.entry.packageName, s.targetSlot)
                        if (r == null || !r.success) throw IOException(r?.msg ?: "install failed")
                        CloneLabels.clear(s.entry.packageName, s.targetSlot)
                    }
                    runCatching { BlackBoxCore.get().stopPackage(s.entry.packageName, s.targetSlot) }
                }
                if (s.replace) moveAside(s.entry.packageName, s.targetSlot, stamp)
                ready[s.entry.key] = s
            } catch (t: Throwable) {
                CrashLog.record("restore prepare ${s.entry.key}", t)
                failed[label] = t.message ?: t.javaClass.simpleName
            }
        }
        if (ready.isNotEmpty()) {
            val total = ready.values.sumOf { it.entry.bytes }
            BackupCrypto.decrypt(BufferedInputStream(FileInputStream(opened.file))) { opened.spec }.use { input ->
                BackupArchive.extract(input, { key, part ->
                    val s = ready[key] ?: return@extract null
                    parts(s.entry.packageName, s.targetSlot)[part]?.also { it.mkdirs() }
                }, onBytes = { progress.onProgress(Stage.RESTORING, it, total) }, onBlob = { key, name, bytes ->
                    val s = ready[key]
                    if (s != null && name == BackupArchive.KEYS_FILE) {
                        // before the copy's first start: its keys, re-encrypted for this install
                        FullRestore.importPlain(s.targetSlot, s.entry.packageName, bytes, "restore-$stamp")
                    } else if (s != null && name == BackupArchive.ACCOUNTS_FILE) {
                        // its AccountManager accounts, into the slot it is restored to
                        val n = runCatching { engine { BAccountManager.get().importAccounts(s.targetSlot, s.entry.packageName, bytes) } }
                            .onFailure { CrashLog.record("restore accounts ${s.entry.key}", it) }.getOrDefault(-1)
                        if (n < 0) CrashLog.note("restore accounts ${s.entry.key}: not restored")
                        Log.i(TAG, "restore accounts ${s.entry.key} -> slot ${s.targetSlot}: $n")
                    }
                })
            }
        }
        val restored = ArrayList<String>()
        for (s in ready.values) {
            if (s.entry.fullRestore) {
                runCatching { FullRestore.setOn(s.targetSlot, s.entry.packageName, true) }
                    .onFailure { CrashLog.record("restore full-restore flag ${s.entry.key}", it) }
            }
            CloneLabels.set(s.entry.packageName, s.targetSlot, s.entry.customName)
            runCatching { engine { Engine.syncGoogleServices(context.applicationContext, s.targetSlot) } }
            restored += s.entry.customName ?: s.entry.appLabel
        }
        restoreLook(ready.values.toList())
        restoreHomeLayout(context, opened.manifest, ready.values.toList())
        return RestoreResult(restored, failed, missingApps)
    }

    /**
     * 0.2.23 «مدیریت کلون‌ها»: the restored copies get their place and folders from the backup
     * ([HomeLayouts.restore]: the phone's own order and folders never move; a backup without them,
     * from an older version, leaves the restored copies on the main grid). Never fails a restore.
     */
    private fun restoreHomeLayout(context: Context, manifest: BackupManifest, steps: List<BackupPlanner.Step>) {
        if (steps.isEmpty()) return
        runCatching {
            val map = steps.associate { it.entry.key to CloneStyles.key(it.entry.packageName, it.targetSlot) }
            val after = HomeLayoutStore.update(context) { HomeLayouts.restore(it, manifest.homeLayout, map) }
            Log.i(TAG, "restore home layout: inBackup=${manifest.homeLayout != null} folders=${after.folders.size}")
        }.onFailure { CrashLog.record("restore home layout", it) }
    }

    /**
     * 0.2.11 (owner): the restored copies get back their color and pin («سنجاق») from the backup
     * ([LookRestore]); the phone's other copies keep theirs. Presentation only, never fails a restore.
     */
    private fun restoreLook(steps: List<BackupPlanner.Step>) {
        if (steps.isEmpty()) return
        runCatching {
            val targets = steps.map { LookRestore.Target(it.entry.packageName, it.targetSlot, it.entry.color, it.entry.pinSeq) }
            val plan = LookRestore.plan(CloneStyles.pins(), targets)
            for (t in targets) CloneLook.resetFor(t.packageName, t.slot)
            if (plan.colors.isNotEmpty()) CloneStyles.putAll(plan.colors)
            for (t in targets) plan.pins[t.key]?.let { CloneStyles.setPin(t.packageName, t.slot, it) }
            CloneLook.invalidate()
            Log.i(TAG, "restore look: colors=${plan.colors.size} pinned=${targets.count { it.key in plan.pins }}")
        }.onFailure { CrashLog.record("restore look", it) }
    }

    /**
     * REPLACE: the copy's current data goes to restore-safety/<time>/<pkg>@<slot>/<part> (the
     * external part under the external virtual root) and its software keys to
     * keystore/removed/<slot>/<pkg>.restore-<time>; renamed, never deleted, all or nothing.
     */
    private fun moveAside(pkg: String, slot: Int, stamp: String) {
        try {
            RestoreSafety.moveAside(safetyRoots(), pkg, slot, safetyTarget(pkg, slot), stamp, customName = CloneLabels.get(pkg, slot) ?: "")
        } catch (e: IOException) {
            throw IOException("could not move the current data of $pkg@$slot aside: ${e.message}", e)
        }
    }

    // ---- full restore for every copy (0.2.9 final) ----

    /**
     * Copies with full restore on that still keep a key in the phone's hardware keystore (made
     * before the option was on, or one software cannot stand in for: attestation, fingerprint /
     * screen-lock bound). Such a key cannot be backed up, so that app signs in once after a
     * restore. Reads the host's key list only (aliases); never changes or deletes a key.
     */
    fun copiesWithHardwareKeys(clones: List<Clone>): List<Clone> {
        val aliases = runCatching {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            ks.aliases().toList()
        }.onFailure { Log.w(TAG, "keystore aliases", it) }.getOrDefault(emptyList())
        val keys = aliases.mapNotNull { FullBackupCheck.realKey(KeystoreNamespace.owner(it)) }
        val on = clones.filter { FullRestore.isOn(it.slot, it.packageName) }
        val hit = FullBackupCheck.copiesWithHardwareKeys(keys, on.map { it.packageName to it.slot }) { k ->
            runCatching {
                File(FullRestore.dir(k.slot, k.packageName), SoftKeyStore.FILE).isFile &&
                    FullRestore.store(k.slot, k.packageName).isHiddenReal(k.alias)
            }.getOrDefault(false)
        }.toSet()
        return on.filter { (it.packageName to it.slot) in hit }
    }

    private const val PREFS_MIGRATION = "multiclone_full_restore"
    private const val KEY_DEFAULT_ON = "default_on_v1"

    /**
     * One-time switch to «بازگردانی کامل حساب» for every existing copy (owner decision
     * 2026-12-22): writes "1" into each copy's flag file. Only the flag: no key, hardware or
     * software, is moved, changed or deleted; keys already in hardware keep working.
     */
    fun migrateFullRestoreDefault(context: Context) {
        val p = context.getSharedPreferences(PREFS_MIGRATION, Context.MODE_PRIVATE)
        if (p.getBoolean(KEY_DEFAULT_ON, false)) return
        var failed = 0
        for (c in Engine.listClonesFromDisk(context)) {
            if (FullRestore.isOn(c.slot, c.packageName) && java.io.File(FullRestore.dir(c.slot, c.packageName), top.niunaijun.blackbox.core.softks.FullRestoreFlag.FILE).isFile) continue
            runCatching { FullRestore.setOn(c.slot, c.packageName, true) }
                .onFailure { failed++; CrashLog.record("full restore default ${c.packageName}@${c.slot}", it) }
        }
        if (failed == 0) p.edit().putBoolean(KEY_DEFAULT_ON, true).apply()
        Log.i(TAG, "full restore on for every copy (migration), failed=$failed")
    }

    // ---- «نسخه‌های کنار گذاشته‌شده» (restore-safety) ----

    fun safetyRoots(): RestoreSafety.Roots =
        RestoreSafety.Roots(BEnvironment.getVirtualRoot(), BEnvironment.getExternalVirtualRoot(), FullRestore.root())

    private fun safetyTarget(pkg: String, slot: Int) = RestoreSafety.Target(parts(pkg, slot), FullRestore.dir(slot, pkg))

    /** Everything a REPLACE restore (or an undo) moved aside, newest first. Reads files only. */
    fun listSafety(): List<RestoreSafety.Stamp> = RestoreSafety.list(safetyRoots())

    data class UndoOutcome(val entry: RestoreSafety.Entry, val result: RestoreSafety.UndoResult, val reinstalled: Boolean)

    /**
     * «برگرداندن»: puts [entry] back as the data of its copy. The copy is closed first (and made
     * again in its slot when it was removed since); its current data, i.e. the restored backup,
     * is moved aside under a new stamp, so nothing is lost and this can be undone the same way.
     * All or nothing (RestoreSafety.undo rolls back a failed rename).
     */
    fun undoRestore(context: Context, entry: RestoreSafety.Entry): UndoOutcome {
        val pkg = entry.packageName
        val slot = entry.slot
        if (!phoneHas(context, pkg)) throw UserMessage(Msg.UNDO_APP_MISSING)
        if (entry.parts.any { it.name == BackupArchive.PART_EXT } && BEnvironment.getExternalVirtualRoot() == null) {
            throw UserMessage(Msg.UNDO_NO_EXTERNAL)
        }
        var reinstalled = false
        engine {
            runCatching { BlackBoxCore.get().createUser(slot) }
            if (!BlackBoxCore.get().isInstalled(pkg, slot)) {
                val r = BlackBoxCore.get().installPackageAsUser(pkg, slot)
                if (r == null || !r.success) throw UserMessage(Msg.UNDO_INSTALL_FAILED + (r?.msg?.let { " ($it)" } ?: ""))
                CloneLabels.clear(pkg, slot)
                reinstalled = true
            }
            runCatching { BlackBoxCore.get().stopPackage(pkg, slot) }
        }
        val currentName = CloneLabels.get(pkg, slot) ?: ""
        val result = try {
            RestoreSafety.undo(safetyRoots(), entry, safetyTarget(pkg, slot), System.currentTimeMillis(), currentName)
        } catch (f: RestoreSafety.UndoFailed) {
            CrashLog.record("undo restore ${entry.key} ${entry.stamp}", f)
            throw UserMessage(if (f.rolledBack) Msg.UNDO_FAILED_SAFE + "\n" + f.message else Msg.UNDO_FAILED_STUCK + "\n" + f.message)
        }
        entry.customName?.let { CloneLabels.set(pkg, slot, it.ifEmpty { null }) }
        runCatching { engine { Engine.syncGoogleServices(context.applicationContext, slot) } }
        Log.i(TAG, "undo restore ${entry.key} from ${entry.stamp}: back=${result.partsBack} keys=${result.keysBack} current-aside=${result.newStamp} reinstalled=$reinstalled")
        return UndoOutcome(entry, result, reinstalled)
    }

    // ---- local file (SAF) ----

    fun exportTo(context: Context, out: OutputStream, spec: BackupCrypto.KeySpec, progress: ProgressListener = NO_PROGRESS): BackupManifest {
        val clones = listClones(context)
        if (clones.isEmpty()) throw UserMessage(Msg.NOTHING_TO_BACK_UP)
        return writeBackup(context, out, spec, BackupManifest.KIND_MANUAL, clones, stopClones = true, progress = progress)
    }

    /** Copies a picked file into our temp folder (SAF streams cannot be read twice reliably). */
    fun importCopy(context: Context, input: InputStream): File {
        val tmp = File(tempDir(context), "import-${System.currentTimeMillis()}$EXT")
        try {
            FileOutputStream(tmp).use { input.copyTo(it, 256 * 1024) }
        } catch (t: Throwable) {
            tmp.delete(); throw t
        }
        return tmp
    }

    /** Removes temporary files left by an interrupted run (our own cache files only). */
    fun cleanTemp(context: Context) {
        File(context.cacheDir, "backup-tmp").listFiles()?.forEach { it.delete() }
    }

    fun suggestedExportName(): String = fileName(System.currentTimeMillis())
}

/** User-facing messages that the service layer throws (Persian, matching strings.xml tone). */
object Msg {
    const val PASSPHRASE_NEEDED = "برای این پشتیبان رمز اضافه لازم است."
    const val PASSPHRASE_WRONG = "رمز اضافه درست نبود."
    const val NO_SPACE = "فضای خالی گوشی برای ساخت یا دریافت پشتیبان کافی نیست."
    const val NOTHING_TO_BACK_UP = "هنوز نسخه‌ای برای پشتیبان‌گیری نیست."
    const val NEWER_FORMAT = "این پشتیبان با نسخه‌ی جدیدتر همزاد ساخته شده؛ اول برنامه را به‌روز کنید."
    const val WRONG_KEY = "این پشتیبان با حساب یا رمز دیگری ساخته شده و باز نشد."
    const val DAMAGED = "فایل پشتیبان خراب یا ناقص است."
    const val NEEDS_SETUP = "پشتیبان خودکار منتظر شماست: یک بار «پشتیبان‌گیری کامل» را بزنید تا کلید امن پشتیبان‌ها ساخته شود."
    const val NEEDS_CODE = "برای باز کردن پشتیبان‌های این حساب روی این گوشی، کد بازیابی لازم است."
    const val CODE_WRONG = "کد بازیابی درست نبود. کد ۲۴ نویسه‌ای را همان‌طور که ذخیره کرده‌اید وارد کنید."
    const val CODE_NOT_SAVED = "بدون ذخیره‌ی کد بازیابی، پشتیبان ساخته نشد. دوباره امتحان کنید و کد را جایی امن نگه دارید."
    const val KEYS_NOT_ON_PHONE = "کلید پشتیبان‌های این حساب روی این گوشی نیست. اگر گوشی را با «بازگردانی گوگل» راه نینداخته‌اید و کد بازیابی هم نساخته‌اید، این پشتیبان‌ها باز نمی‌شوند."
    const val UNDO_APP_MISSING = "برنامه‌ی این نسخه روی گوشی نصب نیست؛ اول آن را از فروشگاه نصب کنید."
    const val UNDO_NO_EXTERNAL = "حافظه‌ی Android/data همزاد در دسترس نیست؛ برگرداندن انجام نشد و چیزی جابه‌جا نشد."
    const val UNDO_INSTALL_FAILED = "ساخت دوباره‌ی نسخه انجام نشد"
    const val UNDO_FAILED_SAFE = "برگرداندن انجام نشد. همه‌چیز سر جای قبلی‌اش ماند و چیزی پاک نشد."
    const val UNDO_FAILED_STUCK = "برگرداندن نیمه‌کاره ماند و بعضی پوشه‌ها برنگشتند. چیزی پاک نشده؛ جای فعلی آن‌ها:"
}
