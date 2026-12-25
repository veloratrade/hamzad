package com.velora.multiclone.backup

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.velora.multiclone.CrashLog
import com.velora.multiclone.GoldEdgeDrawable
import com.velora.multiclone.HzGold
import com.velora.multiclone.R
import com.velora.multiclone.SettingsMenu
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.SignInScreen
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.PasswordKey
import com.velora.multiclone.core.backup.SafeBackup
import com.velora.multiclone.forceRtl
import java.io.File

/**
 * ⚙ تنظیمات → «پشتیبان‌گیری و بازیابی» (0.2.22, owner 2026-12-25): «تنظیم رمز پشتیبان»,
 * «پوشهٔ پشتیبان روی گوشی», «اتصال Google Drive», «پشتیبان‌گیری الان», «بازیابی از پشتیبان»
 * (and «حساب گوگل» when this build has the Google sign-in). Same look as «کلون‌های حذف‌شده».
 */
class SafeBackupActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private var busy: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(box)
        })
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_RESTORE, false)) box.post { startRestore() }
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    override fun onDestroy() {
        busy?.dismiss()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    // ---- main screen ----

    private fun show() {
        box.removeAllViews()
        val title = text(getString(R.string.safe_title), 17f, getColor(R.color.hz_gold), bold = true)
        box.addView(title)
        HzGold.goldText(title)
        box.addView(text(getString(R.string.safe_note), 13f, getColor(R.color.hz_text_dim)), lp(6))
        box.addView(text(status(), 13f, getColor(R.color.hz_gold_light)), lp(10))

        val folder = SafePrefs.folder(this)
        val folderHeld = folder != null && contentResolver.persistedUriPermissions.any { it.uri == folder && it.isWritePermission }
        row(getString(R.string.safe_password),
            getString(if (SafePrefs.hasPassword(this)) R.string.safe_password_set else R.string.safe_password_unset)) { askNewPassword() }
        row(getString(R.string.safe_folder), when {
            folder == null -> getString(R.string.safe_folder_unset)
            !folderHeld -> getString(R.string.safe_folder_lost)
            else -> SafePrefs.folderName(this) ?: folder.toString()
        }) { pickFolder(REQ_FOLDER) }
        row(getString(R.string.safe_drive), SafePrefs.driveAccount(this)?.let { getString(R.string.safe_drive_on, it) }
            ?: getString(R.string.safe_drive_unset)) { driveTapped() }
        row(getString(R.string.safe_now), null) { backupNow() }
        row(getString(R.string.safe_restore), null) { startRestore() }
        if (SettingsMenu.accountEntry(this, null) != SignInScreen.Entry.NONE) {
            row(getString(R.string.safe_account), null) { startActivity(Intent(this, BackupActivity::class.java)) }
        }
        box.addView(text(getString(R.string.safe_hw_note), 12.5f, getColor(R.color.hz_text_dim)), lp(16))
    }

    private fun status(): String {
        val lines = ArrayList<String>()
        val at = SafePrefs.lastBackupAt(this)
        lines += if (at > 0) getString(R.string.safe_last, formatDate(at)) else getString(R.string.safe_last_never)
        lines += getString(if (SafeBackupWorker.ready(this)) R.string.safe_auto_on else R.string.safe_auto_off)
        SafePrefs.lastError(this)?.let { e ->
            lines += if (e == SafeBackupWorker.NEEDS_CONSENT) getString(R.string.safe_err_consent) else getString(R.string.safe_last_error, e)
        }
        return lines.joinToString("\n")
    }

    private fun row(title: String, sub: String?, onClick: () -> Unit) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minimumHeight = dp(56)
            gravity = Gravity.CENTER_VERTICAL
            background = GoldEdgeDrawable(radiusDp = 16f)
            isClickable = true; isFocusable = true
            contentDescription = if (sub != null) "$title، $sub" else title
            setOnClickListener { onClick() }
        }
        card.addView(text(title, 15f, Color.WHITE, bold = true))
        if (sub != null) card.addView(text(sub, 12.5f, getColor(R.color.hz_text_dim)))
        box.addView(card, lp(12))
    }

    // ---- password ----

    private fun field(hint: Int, password: Boolean) = EditText(this).apply {
        setHint(hint)
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT
        textDirection = View.TEXT_DIRECTION_ANY_RTL
        isSingleLine = true
    }

    private fun askNewPassword() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val msg = getString(R.string.safe_pw_text) +
            (if (SafePrefs.hasPassword(this)) "\n" + getString(R.string.safe_pw_change_text) else "")
        col.addView(text(msg, 13f, getColor(R.color.hz_text_dim)))
        val a = field(R.string.safe_pw_hint_field, true)
        val b = field(R.string.safe_pw_repeat_field, true)
        val h = field(R.string.safe_pw_hint_label, false)
        col.addView(a); col.addView(b); col.addView(h)
        val d = AlertDialog.Builder(this)
            .setTitle(R.string.safe_pw_title)
            .setView(col)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pw = a.text.toString().toCharArray()
            val rep = b.text.toString().toCharArray()
            val hint = h.text.toString().trim().ifEmpty { null }
            val problem = PasswordKey.validate(pw, rep, hint)
            if (problem != null) {
                toast(getString(when (problem) {
                    PasswordKey.Problem.TOO_SHORT -> R.string.safe_pw_short
                    PasswordKey.Problem.TOO_LONG -> R.string.safe_pw_long
                    PasswordKey.Problem.MISMATCH -> R.string.safe_pw_mismatch
                    PasswordKey.Problem.HINT_IS_PASSWORD -> R.string.safe_pw_hint_bad
                }))
                return@setOnClickListener
            }
            d.dismiss()
            a.text.clear(); b.text.clear()
            work(getString(R.string.safe_pw_working), {
                SafePrefs.setDerived(applicationContext, PasswordKey.derive(pw), hint)
                pw.fill('\u0000'); rep.fill('\u0000')
                SafeBackupWorker.sync(applicationContext)
            }) { r ->
                r.onSuccess { toast(getString(R.string.safe_pw_saved)) }
                    .onFailure { message(getString(R.string.safe_backup_failed, it.message ?: it.javaClass.simpleName)) }
                show()
            }
        }
    }

    // ---- folder ----

    private fun pickFolder(req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
        runCatching {
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"))
        }
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, req) }
            .onFailure { message(getString(R.string.safe_backup_failed, it.message ?: "")) }
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        runCatching { @Suppress("DEPRECATION") startActivityForResult(i, REQ_FILE) }
            .onFailure { message(getString(R.string.safe_restore_error, it.message ?: "")) }
    }

    private fun keepFolder(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        contentResolver.takePersistableUriPermission(uri, flags)
        // an older folder's permission is released (only one folder is used)
        SafePrefs.folder(this)?.takeIf { it != uri }?.let { old -> runCatching { contentResolver.releasePersistableUriPermission(old, flags) } }
        SafePrefs.setFolder(this, uri, SafFolderPlace.displayName(uri))
        SafeBackupWorker.sync(applicationContext)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FOLDER, REQ_FOLDER_RESTORE -> {
                val uri = data?.data ?: return
                if (resultCode != RESULT_OK) return
                runCatching { keepFolder(uri) }.onFailure { CrashLog.record("safe folder", it); message(getString(R.string.safe_backup_failed, it.message ?: "")) }
                show()
                if (requestCode == REQ_FOLDER_RESTORE) startRestore()
            }
            REQ_FILE -> {
                val uri = data?.data ?: return
                if (resultCode != RESULT_OK) return
                fetchThenAsk { SafeBackupService.fetchUri(applicationContext, uri) }
            }
            REQ_DRIVE -> {
                if (resultCode != RESULT_OK) { show(); return }
                GoogleAuth.driveResultFromIntent(this, data)
                    .onSuccess { finishDrive(it.accessToken, it.email) }
                    .onFailure { message(getString(R.string.safe_drive_failed, it.message ?: it.javaClass.simpleName)) }
            }
        }
    }

    // ---- Google Drive ----

    private fun driveTapped() {
        val current = SafePrefs.driveAccount(this)
        if (current == null) { connectDrive(null); return }
        AlertDialog.Builder(this)
            .setTitle(R.string.safe_drive_disconnect_title)
            .setMessage(R.string.safe_drive_disconnect_text)
            .setPositiveButton(R.string.safe_drive_disconnect) { _, _ ->
                SafePrefs.setDriveAccount(this, null); SafePrefs.recordError(this, null)
                SafeBackupWorker.sync(applicationContext); show()
            }
            .setNeutralButton(R.string.safe_drive_reconnect) { _, _ -> connectDrive(current) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun connectDrive(email: String?) {
        // the Google sign-in account (if any) first, so the same account is used
        val account = email ?: BackupPrefs.account(this)
        toast(getString(R.string.safe_drive_connecting))
        GoogleAuth.authorizeDrive(this, account) { r ->
            r.onSuccess { a ->
                when (a) {
                    is GoogleAuth.DriveAuthz.Token -> finishDrive(a.accessToken, a.email)
                    is GoogleAuth.DriveAuthz.NeedsConsent -> runCatching {
                        @Suppress("DEPRECATION")
                        startIntentSenderForResult(a.pendingIntent.intentSender, REQ_DRIVE, null, 0, 0, 0, null)
                    }.onFailure { message(getString(R.string.safe_drive_failed, it.message ?: "")) }
                }
            }.onFailure { message(getString(R.string.safe_drive_failed, it.message ?: it.javaClass.simpleName)) }
        }
    }

    private fun finishDrive(token: String, email: String?) {
        work(getString(R.string.safe_drive_connecting), {
            val who = email ?: SafeDrive.emailOf(token) ?: throw IllegalStateException("no account email")
            DriveClient(token).list(SafeBackup.DRIVE_PREFIX) // proves the folder is reachable
            who
        }) { r ->
            r.onSuccess { who ->
                SafePrefs.setDriveAccount(applicationContext, who)
                SafePrefs.recordError(applicationContext, null)
                SafeBackupWorker.sync(applicationContext)
                toast(getString(R.string.safe_drive_done))
            }.onFailure { message(getString(R.string.safe_drive_failed, it.message ?: it.javaClass.simpleName)) }
            show()
        }
    }

    // ---- backup now ----

    private fun backupNow() {
        if (!SafePrefs.hasPassword(this)) { message(getString(R.string.safe_need_password)); return }
        work(getString(R.string.safe_backing_up), {
            SafeBackupService.backupNow(applicationContext, BackupManifest.KIND_MANUAL)
        }) { r ->
            r.onSuccess { o ->
                val where = o.sync.written.joinToString("، ") { whereName(it) }
                var msg = getString(R.string.safe_backup_done, PersianDigits.toPersian(o.manifest.clones.size), where)
                for ((w, t) in o.placeErrors) msg += "\n" + getString(R.string.safe_backup_partial, whereName(w), reason(t))
                message(msg)
            }.onFailure { message(reason(it).let { m -> if (it is SafeBackupService.NotReady) m else getString(R.string.safe_backup_failed, m) }) }
            show()
        }
    }

    private fun whereName(w: SafeBackup.Where) = getString(if (w == SafeBackup.Where.PHONE) R.string.safe_where_phone else R.string.safe_where_drive)

    private fun reason(t: Throwable): String = when (t) {
        is SafeBackupService.NotReady -> getString(when (t.reason) {
            SafeBackupService.Reason.NO_PASSWORD -> R.string.safe_need_password
            SafeBackupService.Reason.NO_PLACE -> R.string.safe_need_place
            SafeBackupService.Reason.NO_COPIES -> R.string.safe_no_copies
        })
        is SafeBackupService.NeedsConsent -> getString(R.string.safe_err_consent)
        is SecurityException -> getString(R.string.safe_folder_lost)
        is BackupService.UserMessage -> t.message ?: ""
        else -> t.message ?: t.javaClass.simpleName
    }

    // ---- restore ----

    private fun startRestore() {
        work(getString(R.string.safe_loading), { SafeBackupService.list(applicationContext) }) { r ->
            val (all, _) = r.getOrElse { emptyList<SafeBackup.Stored>() to emptyMap() }
            if (all.isEmpty()) {
                AlertDialog.Builder(this)
                    .setMessage(R.string.safe_none_found)
                    .setPositiveButton(R.string.safe_pick_folder) { _, _ -> pickFolder(REQ_FOLDER_RESTORE) }
                    .setNeutralButton(R.string.safe_pick_file) { _, _ -> pickFile() }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                return@work
            }
            val labels = all.map { s ->
                val where = whereName(s.where)
                if (s.cloneCount != null) getString(R.string.safe_item_count, formatDate(s.createdAt), where, PersianDigits.toPersian(s.cloneCount!!))
                else getString(R.string.safe_item, formatDate(s.createdAt), where)
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.safe_pick_backup)
                .setItems(labels) { _, i -> fetchThenAsk { SafeBackupService.fetch(applicationContext, all[i]) } }
                .setNeutralButton(R.string.safe_pick_file) { _, _ -> pickFile() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun fetchThenAsk(fetch: () -> File) {
        work(getString(R.string.safe_fetching), { val f = fetch(); f to SafeBackupService.hintOf(f) }) { r ->
            r.onSuccess { (f, hint) -> askPassword(f, hint, wrong = false) }
                .onFailure { message(getString(R.string.safe_restore_error, reason(it))) }
        }
    }

    private fun askPassword(file: File, hint: String?, wrong: Boolean) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        var msg = getString(if (wrong) R.string.safe_wrong_password else R.string.safe_enter_password)
        if (hint != null) msg += "\n" + getString(R.string.safe_hint_is, hint)
        col.addView(text(msg, 13f, getColor(R.color.hz_text_dim)))
        val f = field(R.string.safe_pw_hint_field, true)
        col.addView(f)
        AlertDialog.Builder(this)
            .setTitle(R.string.safe_pw_title)
            .setView(col)
            .setCancelable(false)
            .setPositiveButton(R.string.ok) { _, _ ->
                val pw = f.text.toString().toCharArray()
                f.text.clear()
                work(getString(R.string.safe_opening), { SafeBackupService.open(file, pw) }) { r ->
                    r.onSuccess { opened -> chooseCopies(opened, pw) }
                        .onFailure {
                            pw.fill('\u0000')
                            if (it is SafeBackupService.WrongPassword) askPassword(file, hint, wrong = true)
                            else { file.delete(); message(getString(R.string.safe_restore_error, reason(it))) }
                        }
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ -> file.delete() }
            .show()
    }

    private fun copyName(e: BackupManifest.Entry): String {
        val base = e.customName?.takeIf { it.isNotBlank() } ?: (e.appLabel + " " + PersianDigits.toPersian(e.slot + 1))
        return if (e.accounts) base + " " + getString(R.string.safe_copy_accounts) else base
    }

    private fun chooseCopies(opened: BackupService.Opened, pw: CharArray) {
        val entries = opened.manifest.clones
        val names = entries.map { copyName(it) }.toTypedArray()
        val checked = BooleanArray(entries.size) { true }
        AlertDialog.Builder(this)
            .setTitle(R.string.safe_choose_copies)
            .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
            .setCancelable(false)
            .setPositiveButton(R.string.restore_btn) { _, _ ->
                val chosen = entries.filterIndexed { i, _ -> checked[i] }.map { it.key }.toSet()
                if (chosen.isEmpty()) { opened.discard(); pw.fill('\u0000'); toast(getString(R.string.safe_restore_nothing)); return@setPositiveButton }
                work(getString(R.string.safe_restoring), { SafeBackupService.restore(applicationContext, opened, chosen, pw) }) { r ->
                    opened.discard(); pw.fill('\u0000')
                    r.onSuccess { o -> message(restoreSummary(o)) }
                        .onFailure { message(getString(R.string.safe_restore_error, reason(it))) }
                    show()
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ -> opened.discard(); pw.fill('\u0000') }
            .show()
        toast(getString(R.string.safe_choose_note))
    }

    private fun restoreSummary(o: SafeBackupService.RestoreOutcome): String {
        val lines = ArrayList<String>()
        if (o.restored.isNotEmpty()) lines += getString(R.string.safe_restore_done, o.restored.joinToString("، "))
        if (o.missingApps.isNotEmpty()) lines += getString(R.string.safe_restore_missing, o.missingApps.joinToString("، "))
        if (o.noSlot.isNotEmpty()) lines += getString(R.string.safe_restore_noslot, o.noSlot.joinToString("، "))
        if (o.failed.isNotEmpty()) lines += getString(R.string.safe_restore_failed_list, o.failed.keys.joinToString("، "))
        if (o.restored.isNotEmpty()) lines += getString(R.string.safe_hw_note)
        return lines.joinToString("\n\n").ifEmpty { getString(R.string.safe_restore_nothing) }
    }

    // ---- helpers ----

    /** Runs [task] off the UI thread with a small «…» dialog, then [done] on the UI thread. */
    private fun <T> work(label: String, task: () -> T, done: (Result<T>) -> Unit) {
        busy?.dismiss()
        busy = AlertDialog.Builder(this).setMessage(label).setCancelable(false).show()
        Thread({
            val r = runCatching(task)
            r.exceptionOrNull()?.let { if (it !is SafeBackupService.WrongPassword && it !is SafeBackupService.NotReady) CrashLog.record("safe backup ui", it) }
            runOnUiThread {
                busy?.dismiss(); busy = null
                if (!isFinishing && !isDestroyed) done(r)
            }
        }, "hamzad-safe-backup").start()
    }

    private fun formatDate(at: Long): String = runCatching {
        val loc = android.icu.util.ULocale("fa_IR@calendar=persian")
        android.icu.text.DateFormat.getDateTimeInstance(
            android.icu.text.DateFormat.MEDIUM, android.icu.text.DateFormat.SHORT, loc
        ).format(java.util.Date(at))
    }.getOrElse { PersianDigits.toPersian(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at))) }

    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun message(text: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(R.string.ok, null).show()
    }

    private fun text(s: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_ANY_RTL
        setLineSpacing(0f, 1.2f)
    }

    companion object {
        const val EXTRA_RESTORE = "safe_restore"
        private const val REQ_FOLDER = 7101
        private const val REQ_FOLDER_RESTORE = 7102
        private const val REQ_FILE = 7103
        private const val REQ_DRIVE = 7104
    }
}
