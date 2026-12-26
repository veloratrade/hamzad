package com.velora.multiclone.core.backup

/**
 * What a backup holds. Stored as the first entry (manifest.json) of the archive, inside the
 * encryption, so the clone list never sits in Drive in the clear. A short, non-sensitive summary
 * (date, app version, device model, copy count) is also put on the Drive file's appProperties so
 * the backup list can be shown before anything is downloaded ([BackupSummary]).
 *
 * formatVersion is bumped only for changes an older reader cannot handle; unknown fields are
 * ignored, so adding fields is not a format change. Version 2: the archive may hold "keys"
 * entries (full restore); a backup without them is still written as version 1, readable by
 * older Hamzad versions ([versionFor]).
 */
data class BackupManifest(
    val formatVersion: Int = FORMAT_VERSION,
    val appVersionName: String,
    val appVersionCode: Long,
    /** Epoch milliseconds (UTC). */
    val createdAt: Long,
    val device: Device,
    /** [KIND_MANUAL] or [KIND_AUTO]. */
    val kind: String = KIND_MANUAL,
    val clones: List<Entry>,
    /**
     * 0.2.23 «مدیریت کلون‌ها»: the home grid's order and folders for the copies in this backup
     * (key "homeLayout", inside the encryption). Optional: older backups have none and restore as
     * before; older Hamzad versions ignore it (unknown fields), so no format version change.
     */
    val homeLayout: com.velora.multiclone.core.HomeLayout? = null,
) {
    data class Device(
        val manufacturer: String,
        val model: String,
        val sdkInt: Int,
        /** Random id of this install (not a hardware id); tells this phone's auto backups apart. */
        val installId: String,
    )

    data class Entry(
        val packageName: String,
        val slot: Int,
        val appLabel: String,
        val customName: String? = null,
        /** Version of the phone's app the copy ran from when backed up (informational). */
        val sourceVersionName: String? = null,
        val sourceVersionCode: Long? = null,
        val files: Long = 0,
        val bytes: Long = 0,
        /** «بازگردانی کامل حساب» was on for this copy (restored with it). */
        val fullRestore: Boolean = false,
        /** Live keys in its software keystore when backed up (informational). */
        val softKeys: Int = 0,
        /** The copy's own AccountManager accounts in the backup (they come back signed in). */
        val accounts: Boolean = false,
        /** Its accent color («رنگ نسخه», ARGB) when it had one (0.2.11, PR #9 identity). */
        val color: Int? = null,
        /** Its pin sequence («سنجاق») when it was pinned; lower = pinned earlier (0.2.11). */
        val pinSeq: Long? = null,
        /** 0.2.22: the account types of its AccountManager accounts in the backup (informational). */
        val accountTypes: List<String> = emptyList(),
    ) {
        val key: String get() = BackupArchive.cloneKey(packageName, slot)
    }

    fun toJson(): String = MiniJson.write(
        linkedMapOf(
            "format" to FORMAT_NAME,
            "formatVersion" to formatVersion,
            "appVersionName" to appVersionName,
            "appVersionCode" to appVersionCode,
            "createdAt" to createdAt,
            "kind" to kind,
            "device" to linkedMapOf(
                "manufacturer" to device.manufacturer,
                "model" to device.model,
                "sdkInt" to device.sdkInt,
                "installId" to device.installId,
            ),
            "clones" to clones.map {
                linkedMapOf<String, Any?>(
                    "package" to it.packageName,
                    "slot" to it.slot,
                    "appLabel" to it.appLabel,
                    "customName" to it.customName,
                    "sourceVersionName" to it.sourceVersionName,
                    "sourceVersionCode" to it.sourceVersionCode,
                    "files" to it.files,
                    "bytes" to it.bytes,
                ).apply {
                    if (it.fullRestore) put("fullRestore", true)
                    if (it.softKeys > 0) put("softKeys", it.softKeys)
                    if (it.accounts) put("accounts", true)
                    it.color?.let { c -> put("color", c) }
                    it.pinSeq?.let { p -> put("pin", p) }
                    if (it.accountTypes.isNotEmpty()) put("accountTypes", it.accountTypes)
                }
            },
        ).apply {
            homeLayout?.takeIf { !it.isEmpty }?.let { put("homeLayout", com.velora.multiclone.core.HomeLayouts.toMap(it)) }
        }
    )

    val totalBytes: Long get() = clones.sumOf { it.bytes }

    fun summary(): BackupSummary =
        BackupSummary(formatVersion, appVersionName, createdAt, device.model, device.installId, kind, clones.size)

    companion object {
        const val FORMAT_NAME = "hamzad-backup"
        const val FORMAT_VERSION = 2
        /** The lowest version that can carry these copies (2 only when one has software keys). */
        fun versionFor(hasKeys: Boolean): Int = if (hasKeys) 2 else 1
        const val KIND_MANUAL = "manual"
        const val KIND_AUTO = "auto"

        class InvalidManifest(message: String) : IllegalArgumentException(message)

        /** Parses and validates; throws [InvalidManifest] (or a newer-format error) when unusable. */
        @Suppress("UNCHECKED_CAST")
        fun parse(json: String): BackupManifest {
            val o = try {
                MiniJson.parseObject(json)
            } catch (e: MiniJson.ParseException) {
                throw InvalidManifest("manifest is not valid JSON: ${e.message}")
            }
            if (o.str("format") != FORMAT_NAME) throw InvalidManifest("not a Hamzad backup")
            val v = o.int("formatVersion") ?: throw InvalidManifest("formatVersion missing")
            if (v > FORMAT_VERSION) throw NewerFormat(v)
            if (v < 1) throw InvalidManifest("bad formatVersion $v")
            val d = o["device"] as? Map<String, Any?> ?: emptyMap()
            val list = o["clones"] as? List<Any?> ?: throw InvalidManifest("clones missing")
            val seen = HashSet<String>()
            val clones = list.map { raw ->
                val c = raw as? Map<String, Any?> ?: throw InvalidManifest("bad clone entry")
                val pkg = c.str("package") ?: throw InvalidManifest("clone package missing")
                val slot = c.int("slot") ?: throw InvalidManifest("clone slot missing")
                if (!BackupArchive.isSafePackage(pkg) || slot < 0 || slot > 9999) {
                    throw InvalidManifest("bad clone $pkg@$slot")
                }
                if (!seen.add("$pkg@$slot")) throw InvalidManifest("duplicate clone $pkg@$slot")
                Entry(
                    packageName = pkg,
                    slot = slot,
                    appLabel = c.str("appLabel") ?: pkg,
                    customName = c.str("customName"),
                    sourceVersionName = c.str("sourceVersionName"),
                    sourceVersionCode = c.long("sourceVersionCode"),
                    files = c.long("files") ?: 0,
                    bytes = c.long("bytes") ?: 0,
                    fullRestore = c["fullRestore"] == true,
                    softKeys = c.int("softKeys") ?: 0,
                    accounts = c["accounts"] == true,
                    color = c.int("color"),
                    pinSeq = c.long("pin"),
                    accountTypes = (c["accountTypes"] as? List<Any?>)?.mapNotNull { (it as? String)?.take(200) }?.take(32) ?: emptyList(),
                )
            }
            return BackupManifest(
                formatVersion = v,
                appVersionName = o.str("appVersionName") ?: "?",
                appVersionCode = o.long("appVersionCode") ?: 0,
                createdAt = o.long("createdAt") ?: throw InvalidManifest("createdAt missing"),
                device = Device(
                    manufacturer = d.str("manufacturer") ?: "",
                    model = d.str("model") ?: "",
                    sdkInt = d.int("sdkInt") ?: 0,
                    installId = d.str("installId") ?: "",
                ),
                kind = o.str("kind") ?: KIND_MANUAL,
                clones = clones,
                // 0.2.23: optional; unreadable = none (never fails the backup), only this backup's copies
                homeLayout = o["homeLayout"]?.let { raw ->
                    runCatching { com.velora.multiclone.core.HomeLayouts.restrictTo(com.velora.multiclone.core.HomeLayouts.fromMap(raw), seen) }
                        .getOrNull()?.takeIf { !it.isEmpty }
                },
            )
        }
    }

    /** The backup was made by a newer version of the app with a format this one cannot read. */
    class NewerFormat(val version: Int) :
        IllegalStateException("backup format $version is newer than this app supports ($FORMAT_VERSION)")
}

/**
 * The part of a manifest kept in the clear on the Drive file (appProperties: string values,
 * each key+value under 124 bytes), enough to list backups and pick the latest one.
 */
data class BackupSummary(
    val formatVersion: Int,
    val appVersionName: String,
    val createdAt: Long,
    val deviceModel: String,
    val installId: String,
    val kind: String,
    val cloneCount: Int,
) {
    fun toProperties(): Map<String, String> = linkedMapOf(
        "hmzFormat" to formatVersion.toString(),
        "hmzApp" to appVersionName.take(40),
        "hmzCreated" to createdAt.toString(),
        "hmzDevice" to deviceModel.take(60),
        "hmzInstall" to installId.take(40),
        "hmzKind" to kind,
        "hmzClones" to cloneCount.toString(),
    )

    /**
     * What Drive shows about a backup from 0.2.9 final: only the format, time, kind, this
     * install's random id and the copy count (no phone model, no app version, no app names;
     * those stay inside the encrypted file).
     */
    fun toPrivateProperties(): Map<String, String> = linkedMapOf(
        "hmzFormat" to formatVersion.toString(),
        "hmzCreated" to createdAt.toString(),
        "hmzInstall" to installId.take(40),
        "hmzKind" to kind,
        "hmzClones" to cloneCount.toString(),
    )

    companion object {
        /** Null when the properties are not ours (or incomplete). */
        fun fromProperties(p: Map<String, String>?): BackupSummary? {
            if (p == null) return null
            return BackupSummary(
                formatVersion = p["hmzFormat"]?.toIntOrNull() ?: return null,
                appVersionName = p["hmzApp"] ?: "?",
                createdAt = p["hmzCreated"]?.toLongOrNull() ?: return null,
                deviceModel = p["hmzDevice"] ?: "",
                installId = p["hmzInstall"] ?: "",
                kind = p["hmzKind"] ?: BackupManifest.KIND_MANUAL,
                cloneCount = p["hmzClones"]?.toIntOrNull() ?: 0,
            )
        }
    }
}
