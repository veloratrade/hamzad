package com.velora.multiclone.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.velora.multiclone.core.backup.SafeBackup
import com.velora.multiclone.core.backup.SafeSync
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * 0.2.22 «پوشهٔ پشتیبان روی گوشی»: a folder the user picked once with the system picker (Storage
 * Access Framework, ACTION_OPEN_DOCUMENT_TREE, persisted permission). Files written there belong
 * to the user's storage, not to Hamzad, so they stay when Hamzad is uninstalled; after a reinstall
 * the user picks the same folder (or one file) again to restore.
 */
class SafFolderPlace(private val context: Context, private val tree: Uri) : SafeSync.Place {
    override val where = SafeBackup.Where.PHONE
    private val cr get() = context.contentResolver
    private val treeDoc: String = DocumentsContract.getTreeDocumentId(tree)
    private val parent: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, treeDoc)

    override fun list(): List<SafeBackup.Stored> {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDoc)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = ArrayList<SafeBackup.Stored>()
        cr.query(kids, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val size = if (c.isNull(2)) 0L else c.getLong(2)
                SafeBackup.parseFile(id, name, size)?.let { out += it }
            }
        } ?: throw FileNotFoundException("folder not readable")
        return out
    }

    override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored {
        val name = SafeBackup.fileName(createdAt, installId)
        val doc = DocumentsContract.createDocument(cr, parent, "application/octet-stream", name)
            ?: throw FileNotFoundException("could not create $name")
        try {
            (cr.openOutputStream(doc, "w") ?: throw FileNotFoundException("could not write $name")).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
            }
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(cr, doc) }
            throw t
        }
        val id = DocumentsContract.getDocumentId(doc)
        // the provider may have renamed it ("name (1)") when the name was taken
        return SafeBackup.parseFile(id, name, file.length()) ?: SafeBackup.Stored(id, name, where, createdAt, file.length(), null)
    }

    override fun download(s: SafeBackup.Stored, out: OutputStream) {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, s.id)
        (cr.openInputStream(uri) ?: throw FileNotFoundException(s.name)).use { it.copyTo(out, 256 * 1024) }
    }

    override fun delete(s: SafeBackup.Stored) {
        DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, s.id))
    }

    companion object {
        /** A readable name for the picked folder ("Documents/Hamzad"), for the settings row. */
        fun displayName(tree: Uri): String = runCatching {
            val id = DocumentsContract.getTreeDocumentId(tree)
            id.substringAfter(':', id).ifEmpty { id }
        }.getOrDefault(tree.lastPathSegment ?: "")
    }
}

/**
 * Debug builds only (emulator smoke, .github/offdevice.sh): the same backup / restore code path,
 * with a plain directory (e.g. /sdcard/Documents/HamzadSmoke) instead of the picked SAF folder,
 * because the system picker cannot be driven from adb.
 */
class DirPlace(private val dir: File) : SafeSync.Place {
    override val where = SafeBackup.Where.PHONE
    override fun list(): List<SafeBackup.Stored> {
        val files = dir.listFiles() ?: throw FileNotFoundException("not readable: $dir")
        return files.mapNotNull { SafeBackup.parseFile(it.name, it.name, it.length()) }
    }

    override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored {
        dir.mkdirs()
        val name = SafeBackup.fileName(createdAt, installId)
        val tmp = File(dir, "$name.part")
        file.inputStream().use { i -> tmp.outputStream().use { i.copyTo(it, 256 * 1024) } }
        val dst = File(dir, name)
        if (!tmp.renameTo(dst)) { tmp.delete(); throw FileNotFoundException("rename failed: $dst") }
        return SafeBackup.parseFile(name, name, dst.length())!!
    }

    override fun download(s: SafeBackup.Stored, out: OutputStream) {
        File(dir, s.id).inputStream().use { it.copyTo(out, 256 * 1024) }
    }

    override fun delete(s: SafeBackup.Stored) {
        File(dir, s.id).delete()
    }
}

/**
 * «اتصال Google Drive»: the Hamzad folder in the user's own Drive (appDataFolder, scope
 * drive.appdata only; the user's files are not visible to Hamzad and these are hidden from the
 * Drive UI). Only the encrypted file is uploaded; names are random and the few appProperties
 * carry no app names ([SafeBackup.driveProps]).
 */
class DrivePlace(private val drive: DriveClient) : SafeSync.Place {
    override val where = SafeBackup.Where.DRIVE

    override fun list(): List<SafeBackup.Stored> =
        drive.list(SafeBackup.DRIVE_PREFIX).mapNotNull { SafeBackup.parseDrive(it.id, it.name, it.size, it.appProperties) }

    override fun put(file: File, createdAt: Long, installId: String, cloneCount: Int): SafeBackup.Stored {
        val name = SafeBackup.DRIVE_PREFIX + com.velora.multiclone.core.backup.BackupCrypto.randomBytes(12)
            .joinToString("") { "%02x".format(it) } + ".bin"
        val props = SafeBackup.driveProps(createdAt, installId, cloneCount)
        val f = drive.upload(file, name, props)
        return SafeBackup.parseDrive(f.id, f.name, f.size, props) ?: SafeBackup.Stored(f.id, name, where, createdAt, file.length(), null)
    }

    override fun download(s: SafeBackup.Stored, out: OutputStream) = drive.download(s.id, out)

    override fun delete(s: SafeBackup.Stored) = drive.delete(s.id)
}
