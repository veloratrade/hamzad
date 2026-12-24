package com.velora.multiclone.backup

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.CrashLog
import com.velora.multiclone.GoldEdgeDrawable
import com.velora.multiclone.GoldPillDrawable
import com.velora.multiclone.HzGold
import com.velora.multiclone.R
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.backup.BackupCrypto
import com.velora.multiclone.core.backup.BackupManifest
import com.velora.multiclone.core.backup.BackupPlanner
import com.velora.multiclone.core.backup.RestoreSafety
import com.velora.multiclone.forceRtl
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * «پشتیبان‌گیری و بازیابی». The user's whole flow: «ورود با گوگل» -> approve Drive (hidden app
 * folder only) on Google's screen -> done. Automatic daily backup is then on; if this account
 * already has a backup from another phone (or from before a reinstall) it is offered right away
 * for a one-tap restore.
 */
class BackupActivity : AppCompatActivity() {
    private lateinit var account: TextView
    private lateinit var signIn: MaterialButton
    private lateinit var signOut: MaterialButton
    private lateinit var scopeNote: View
    private lateinit var driveBox: View
    private lateinit var last: TextView
    private lateinit var auto: MaterialSwitch
    private lateinit var passphrase: MaterialSwitch
    private lateinit var backupNow: MaterialButton
    private lateinit var restoreBtn: MaterialButton
    private lateinit var exportBtn: MaterialButton
    private lateinit var importBtn: MaterialButton
    private lateinit var progressBox: View
    private lateinit var progressText: TextView
    private lateinit var safetyBox: LinearLayout
    private lateinit var fullBackupBtn: TextView
    private lateinit var fullRestoreBtn: TextView
    private lateinit var mainStatus: TextView
    private lateinit var mainSignIn: MaterialButton
    // 0.2.20 sign-in screen redesign (hero, guest)
    private lateinit var guestBtn: MaterialButton
    private lateinit var guestNote: TextView
    private lateinit var privacyLine: TextView
    private lateinit var heroBox: View
    private lateinit var heroLogo: View
    private lateinit var heroTitle: TextView
    private lateinit var heroTagline: TextView
    /** Debug builds only: «signed_out» / «signed_in» / «guest» drawn for the smoke's screenshots (nothing is saved). */
    private var preview: String? = null

    private val googleOn: Boolean get() = BackupPrefs.googleConfigured || preview != null
    private lateinit var relogin: TextView
    private lateinit var safetyToggle: TextView
    private lateinit var advancedToggle: TextView
    private lateinit var advancedBox: View
    /** «بازگردانی کامل» from a picked file: restore everything without asking about conflicts. */
    private var pendingAutoRestore = false

    private var pendingEmail: String? = null
    private var pendingName: String? = null
    private var pendingExportSpec: BackupCrypto.KeySpec? = null
    private var ignoreSwitch = false

    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val email = pendingEmail ?: return@registerForActivityResult
        if (r.resultCode != Activity.RESULT_OK) {
            toast(getString(R.string.backup_permission_denied)); return@registerForActivityResult
        }
        GoogleAuth.resultFromIntent(this, r.data)
            .onSuccess { onAuthorized(email, pendingName) }
            .onFailure { toast(getString(R.string.backup_sign_in_failed, it.message ?: "")) }
    }

    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val spec = pendingExportSpec
        pendingExportSpec = null
        if (uri != null && spec != null) export(uri, spec)
    }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val auto = pendingAutoRestore
        pendingAutoRestore = false
        if (uri != null) import(uri, auto)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_backup)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        pendingEmail = savedInstanceState?.getString("pending_email")
        pendingName = savedInstanceState?.getString("pending_name")
        account = findViewById(R.id.b_account)
        signIn = findViewById(R.id.b_sign_in)
        signOut = findViewById(R.id.b_sign_out)
        scopeNote = findViewById(R.id.b_scope_note)
        driveBox = findViewById(R.id.b_drive_box)
        last = findViewById(R.id.b_last)
        auto = findViewById(R.id.b_auto)
        passphrase = findViewById(R.id.b_passphrase)
        backupNow = findViewById(R.id.b_backup_now)
        restoreBtn = findViewById(R.id.b_restore)
        exportBtn = findViewById(R.id.b_export)
        importBtn = findViewById(R.id.b_import)
        progressBox = findViewById(R.id.b_progress_box)
        progressText = findViewById(R.id.b_progress_text)
        safetyBox = findViewById(R.id.b_safety_box)
        safetyBox.background = GoldEdgeDrawable(radiusDp = 16f)
        fullBackupBtn = findViewById(R.id.b_full_backup)
        fullRestoreBtn = findViewById(R.id.b_full_restore)
        mainStatus = findViewById(R.id.b_main_status)
        mainSignIn = findViewById(R.id.b_main_sign_in)
        preview = if (com.velora.multiclone.BuildConfig.DEBUG) intent.getStringExtra(EXTRA_SMOKE_PREVIEW) else null
        guestBtn = findViewById(R.id.b_guest)
        guestNote = findViewById(R.id.b_guest_note)
        privacyLine = findViewById(R.id.b_signin_privacy)
        heroBox = findViewById(R.id.b_hero_box)
        heroLogo = findViewById(R.id.b_hero_logo)
        heroTitle = findViewById(R.id.b_hero_title)
        heroTagline = findViewById(R.id.b_hero_tagline)
        findViewById<View>(R.id.b_hero_glow).background = com.velora.multiclone.RadialGlowDrawable(android.graphics.Color.argb(120, 201, 163, 90))
        HzGold.goldText(heroTitle)
        mainSignIn.iconTint = null // the Google "G" keeps its four colours
        guestBtn.setOnClickListener { continueAsGuest() }
        relogin = findViewById(R.id.b_relogin)
        safetyToggle = findViewById(R.id.b_safety_toggle)
        advancedToggle = findViewById(R.id.b_advanced_toggle)
        advancedBox = findViewById(R.id.b_advanced_box)
        fullBackupBtn.background = GoldPillDrawable()
        fullRestoreBtn.background = GoldPillDrawable()
        fullBackupBtn.setOnClickListener { fullBackup() }
        fullRestoreBtn.setOnClickListener { fullRestore() }
        mainSignIn.setOnClickListener { startSignIn() }
        safetyToggle.setOnClickListener { toggle(safetyBox) }
        advancedToggle.setOnClickListener { toggle(advancedBox) }
        if (savedInstanceState?.getBoolean("safety_open") == true) safetyBox.visibility = View.VISIBLE
        if (savedInstanceState?.getBoolean("advanced_open") == true) advancedBox.visibility = View.VISIBLE
        pendingAutoRestore = savedInstanceState?.getBoolean("auto_restore") == true
        bindToggles()

        if (!googleOn) {
            findViewById<View>(R.id.b_google_card).visibility = View.GONE
            findViewById<View>(R.id.b_google_off).visibility = View.VISIBLE
        }
        signIn.setOnClickListener { startSignIn() }
        signOut.setOnClickListener { confirmSignOut() }
        backupNow.setOnClickListener { confirmBackupNow() }
        restoreBtn.setOnClickListener { chooseRemoteBackup() }
        auto.setOnCheckedChangeListener { _, on ->
            if (ignoreSwitch) return@setOnCheckedChangeListener
            BackupPrefs.setAutoEnabled(this, on)
            BackupWorker.sync(this)
        }
        passphrase.setOnCheckedChangeListener { _, on ->
            if (!ignoreSwitch) togglePassphrase(on)
        }
        exportBtn.setOnClickListener { startExport() }
        importBtn.setOnClickListener { pendingAutoRestore = false; openFile.launch(arrayOf("*/*")) }
        refreshUi()
        // 0.2.9 final: the old optional passphrase is replaced by the recovery code (Argon2id)
        passphrase.visibility = View.GONE
        findViewById<View>(R.id.b_recovery_code).setOnClickListener { confirmNewRecoveryCode() }
        // first-launch offer on the main screen: go straight to Google sign-in
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_SIGN_IN, false) &&
            BackupPrefs.googleConfigured && BackupPrefs.account(this) == null) startSignIn()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pending_email", pendingEmail)
        outState.putString("pending_name", pendingName)
        outState.putBoolean("safety_open", safetyBox.visibility == View.VISIBLE)
        outState.putBoolean("advanced_open", advancedBox.visibility == View.VISIBLE)
        outState.putBoolean("auto_restore", pendingAutoRestore)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        loadSafety()
        loadRelogin()
    }

    // ---- UI state ----

    private fun refreshUi() {
        val email = when (preview) {
            null -> BackupPrefs.account(this)
            "signed_in" -> "you@example.com"
            else -> null
        }
        val signedIn = email != null
        account.text = if (signedIn) getString(R.string.backup_signed_in, email) else getString(R.string.backup_signed_out)
        signIn.visibility = if (signedIn && BackupPrefs.lastError(this) != BackupWorker.NEEDS_SIGN_IN) View.GONE else View.VISIBLE
        scopeNote.visibility = if (signedIn) View.GONE else View.VISIBLE
        driveBox.visibility = if (signedIn) View.VISIBLE else View.GONE
        ignoreSwitch = true
        auto.isChecked = BackupPrefs.autoEnabled(this)
        ignoreSwitch = false
        val at = BackupPrefs.lastBackupAt(this)
        val err = BackupPrefs.lastError(this)
        val lines = ArrayList<String>()
        lines += if (at > 0) getString(R.string.backup_last, formatDate(at)) else getString(R.string.backup_last_never)
        if (err == BackupWorker.NEEDS_SIGN_IN) lines += getString(R.string.backup_needs_sign_in)
        else if (!err.isNullOrBlank()) lines += getString(R.string.backup_last_error, err)
        last.text = lines.joinToString("\n")
        val main = ArrayList<String>()
        main += if (signedIn && googleOn) getString(R.string.backup_main_drive, email) else getString(R.string.backup_main_file)
        main += lines
        if (signedIn && googleOn && BackupPrefs.autoEnabled(this)) main += getString(R.string.backup_main_auto_on)
        mainStatus.text = main.joinToString("\n")
        // 0.2.20: hero + Google / guest buttons (SignInScreen); the Google button rule is unchanged
        val guest = if (preview != null) preview == "guest" else BackupPrefs.guest(this)
        val v = com.velora.multiclone.core.SignInScreen.view(googleOn, signedIn, err == BackupWorker.NEEDS_SIGN_IN, guest)
        mainSignIn.visibility = if (v.google) View.VISIBLE else View.GONE
        guestBtn.visibility = if (v.guestButton) View.VISIBLE else View.GONE
        guestNote.visibility = if (v.guestNote) View.VISIBLE else View.GONE
        privacyLine.visibility = if (v.privacy) View.VISIBLE else View.GONE
        bindHero(v.heroLarge)
        setBusy(running)
    }

    /** Large hero (signed out) or a compact one (signed in), same look. */
    private fun bindHero(large: Boolean) {
        val d = resources.displayMetrics.density
        heroBox.layoutParams = heroBox.layoutParams.apply { height = ((if (large) 250 else 150) * d).toInt() }
        heroLogo.layoutParams = heroLogo.layoutParams.apply {
            val px = ((if (large) 210 else 120) * d).toInt(); width = px; height = px
        }
        heroTitle.textSize = if (large) 46f else 32f
        heroTagline.visibility = if (large) View.VISIBLE else View.GONE
        heroBox.requestLayout()
    }

    /**
     * «ادامه به‌عنوان مهمان»: the app without Google sign-in / cloud backup; nothing leaves the
     * phone. Remembered (the first-run offer is not shown again); signing in here later ends it.
     * This screen is not a gate, so it just closes.
     */
    private fun continueAsGuest() {
        if (preview == null) {
            BackupPrefs.setGuest(this, true)
            BackupPrefs.setFirstRunPromptShown(this)
        }
        finish()
    }

    private fun setBusy(busy: Boolean) {
        for (b in listOf(signIn, signOut, backupNow, restoreBtn, exportBtn, importBtn, auto, passphrase, mainSignIn, guestBtn)) b.isEnabled = !busy
        for (b in listOf(fullBackupBtn, fullRestoreBtn)) { b.isEnabled = !busy; b.alpha = if (busy) 0.5f else 1f }
        progressBox.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun formatDate(at: Long): String = runCatching {
        val loc = android.icu.util.ULocale("fa_IR@calendar=persian")
        android.icu.text.DateFormat.getDateTimeInstance(
            android.icu.text.DateFormat.MEDIUM, android.icu.text.DateFormat.SHORT, loc
        ).format(java.util.Date(at))
    }.getOrElse { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(at)) }

    private fun size(b: Long) = Formatter.formatShortFileSize(this, b)
    private fun fa(n: Int) = PersianDigits.toPersian(n)

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun message(title: String, text: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton(R.string.ok, null).show()
    }

    private fun errorText(t: Throwable): String = when (t) {
        is BackupService.UserMessage -> t.message ?: ""
        is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException ->
            "اتصال اینترنت برقرار نیست."
        is DriveClient.HttpError -> if (t.code == 403) "درایو اجازه نداد (" + t.code + ")." else "خطای درایو (" + t.code + ")."
        else -> t.message ?: t.javaClass.simpleName
    }

    // ---- background jobs ----

    private fun progress() = BackupService.ProgressListener { stage, done, total ->
        runOnUiThread {
            progressText.text = when (stage) {
                BackupService.Stage.PREPARING -> getString(R.string.backup_stage_preparing)
                BackupService.Stage.PACKING -> getString(R.string.backup_stage_packing, size(done))
                BackupService.Stage.UPLOADING -> getString(R.string.backup_stage_uploading, size(done), size(total))
                BackupService.Stage.DOWNLOADING -> getString(R.string.backup_stage_downloading, size(done))
                BackupService.Stage.RESTORING -> getString(R.string.backup_stage_restoring, size(done))
            }
        }
    }

    /** Runs [work] off the UI thread, one job at a time; [done] runs on the UI thread. */
    private fun <T> job(work: () -> T, done: (Result<T>) -> Unit) {
        if (running) { toast(getString(R.string.backup_busy)); return }
        running = true
        progressText.text = getString(R.string.backup_stage_preparing)
        setBusy(true)
        jobs.execute {
            val r = runCatching { work() }
            r.exceptionOrNull()?.let { if (it !is BackupService.UserMessage) CrashLog.record("backup job", it) }
            runOnUiThread {
                running = false
                if (!isDestroyed) {
                    refreshUi()
                    done(r)
                }
            }
        }
    }

    /** Blocks the job thread until the user typed the optional passphrase (or cancelled). */
    private val askPassphrase = BackupService.PassphraseProvider { wrongBefore ->
        val latch = CountDownLatch(1)
        var out: CharArray? = null
        runOnUiThread {
            passphraseDialog(if (wrongBefore) getString(R.string.passphrase_wrong) else getString(R.string.passphrase_enter), confirm = false) {
                out = it; latch.countDown()
            }
        }
        latch.await()
        out
    }

    /** A token for Drive, from the job thread. Null: Google wants consent again (UI asks). */
    private fun driveFor(email: String): DriveClient? {
        val token = GoogleAuth.tokenBlocking(this, email) ?: run {
            BackupPrefs.recordError(this, BackupWorker.NEEDS_SIGN_IN)
            return null
        }
        if (BackupPrefs.lastError(this) == BackupWorker.NEEDS_SIGN_IN) BackupPrefs.recordError(this, null)
        return DriveClient(token) { old -> GoogleAuth.clearTokenBlocking(this, old); GoogleAuth.tokenBlocking(this, email) }
    }

    private class NeedsConsent : Exception()

    private fun drive(email: String): DriveClient = driveFor(email) ?: throw NeedsConsent()

    private fun handleFailure(t: Throwable, format: Int) {
        if (t is NeedsConsent) { startSignIn(); return }
        message(getString(R.string.error_title), getString(format, errorText(t)))
    }

    // ---- sign in ----

    private fun startSignIn() {
        GoogleAuth.signIn(this) { r ->
            when (r) {
                is GoogleAuth.SignInResult.Ok -> authorizeDrive(r.account.email, r.account.displayName)
                GoogleAuth.SignInResult.Cancelled -> Unit
                is GoogleAuth.SignInResult.Failed -> toast(getString(R.string.backup_sign_in_failed, errorText(r.error)))
            }
        }
    }

    private fun authorizeDrive(email: String, name: String?) {
        pendingEmail = email
        pendingName = name
        GoogleAuth.authorize(this, email) { r ->
            r.onSuccess { a ->
                when (a) {
                    is GoogleAuth.Authz.Token -> onAuthorized(email, name)
                    is GoogleAuth.Authz.NeedsConsent ->
                        consent.launch(IntentSenderRequest.Builder(a.pendingIntent).build())
                }
            }.onFailure { toast(getString(R.string.backup_sign_in_failed, errorText(it))) }
        }
    }

    private fun onAuthorized(email: String, name: String?) {
        val previous = BackupPrefs.account(this)
        BackupPrefs.setAccount(this, email, name)
        BackupPrefs.setGuest(this, com.velora.multiclone.core.SignInScreen.guestAfter(BackupPrefs.guest(this), signedIn = true))
        if (BackupPrefs.lastError(this) == BackupWorker.NEEDS_SIGN_IN) BackupPrefs.recordError(this, null)
        BackupWorker.sync(this)
        refreshUi()
        if (previous != null && previous.equals(email, ignoreCase = true)) return
        afterFirstSignIn(email)
    }

    /**
     * Right after signing in: offer the newest backup of this account when it came from another
     * phone or an earlier install; with no backup yet and copies on this phone, make the first one.
     */
    private fun afterFirstSignIn(email: String) {
        job({
            val d = drive(email)
            // 0.2.10: the backup key goes to Drive with the sign-in, so a restore after «Clear
            // storage» / reinstall / a new phone needs nothing but this Google account.
            BackupService.ensureEscrow(this, d, email)
            val latest = BackupPlanner.latestRestorable(BackupService.remoteBackups(d))
            Triple(latest, BackupService.listClones(this).size, false)
        }) { r ->
            r.onSuccess { (latest, localCount, pass) ->
                val mine = BackupPrefs.installId(this)
                if (latest != null && latest.summary.installId != mine && !BackupPrefs.restoreOfferDone(this, email)) {
                    offerRestore(email, latest)
                } else if (latest == null && localCount > 0) {
                    toast(getString(R.string.backup_first_started))
                    backupNow(email)
                }
            }.onFailure { handleFailure(it, R.string.backup_failed) }
        }
    }

    private fun offerRestore(email: String, r: BackupPlanner.Remote) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_offer_title)
            .setMessage(getString(R.string.backup_offer_message, formatDate(r.summary.createdAt), fa(r.summary.cloneCount), deviceText(r.summary)))
            .setPositiveButton(R.string.backup_offer_restore) { _, _ ->
                BackupPrefs.setRestoreOfferDone(this, email)
                restoreRemote(email, r, full = true)
            }
            .setNegativeButton(R.string.backup_offer_later) { _, _ -> BackupPrefs.setRestoreOfferDone(this, email) }
            .show()
    }

    private fun confirmSignOut() {
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_sign_out_title)
            .setMessage(R.string.backup_sign_out_message)
            .setPositiveButton(R.string.backup_sign_out) { _, _ ->
                GoogleAuth.signOut(this)
                BackupPrefs.forgetAccount(this)
                BackupWorker.sync(this)
                refreshUi()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- backup ----

    private fun confirmBackupNow() {
        val email = BackupPrefs.account(this) ?: return startSignIn()
        job({ BackupService.listClones(this).size }) { r ->
            val n = r.getOrElse { handleFailure(it, R.string.backup_failed); return@job }
            if (n == 0) { message(getString(R.string.error_title), Msg.NOTHING_TO_BACK_UP); return@job }
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.backup_now_confirm_title, fa(n)))
                .setMessage(R.string.backup_now_confirm_message)
                .setPositiveButton(R.string.backup_now) { _, _ -> backupNow(email) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun backupNow(email: String) {
        val p = progress()
        job({
            BackupService.backupToDrive(this, drive(email), email, BackupManifest.KIND_MANUAL, stopClones = true, passphrase = askPassphrase, progress = p, ui = recoveryUi)
        }) { r ->
            r.onSuccess { res ->
                val m = res.manifest ?: return@onSuccess
                BackupPrefs.recordBackup(this, m.createdAt)
                refreshUi()
                toast(getString(R.string.backup_done, fa(m.clones.size), size(m.totalBytes)))
                nudgeRecoveryCode(email)
            }.onFailure {
                if (it !is NeedsConsent) BackupPrefs.recordError(this, errorText(it))
                handleFailure(it, R.string.backup_failed)
            }
        }
    }

    // ---- restore ----

    private fun chooseRemoteBackup() {
        val email = BackupPrefs.account(this) ?: return startSignIn()
        job({ BackupService.remoteBackups(drive(email)).filter { it.summary.cloneCount > 0 } }) { r ->
            val list = r.getOrElse { handleFailure(it, R.string.restore_failed); return@job }
            if (list.isEmpty()) { message(getString(R.string.backup_restore), getString(R.string.backup_none_found)); return@job }
            val labels = list.map {
                getString(R.string.backup_list_item, formatDate(it.summary.createdAt), fa(it.summary.cloneCount), deviceText(it.summary))
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(R.string.backup_list_title)
                .setItems(labels) { _, i -> restoreRemote(email, list[i]) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun restoreRemote(email: String, r: BackupPlanner.Remote, full: Boolean = false) {
        val p = progress()
        job({
            val opened = BackupService.downloadFromDrive(this, drive(email), email, r.id, 0, askPassphrase, p, recoveryUi)
            opened to BackupService.plan(this, opened)
        }) { res ->
            res.onSuccess { (opened, plan) -> if (full) confirmFullRestore(opened, plan.first, plan.second) else confirmRestore(opened, plan.first, plan.second) }
                .onFailure { handleFailure(it, R.string.restore_failed) }
        }
    }

    /** No conflicts: restore at once (the one tap was the offer). Conflicts: ask what to do. */
    private fun confirmRestore(opened: BackupService.Opened, plan: List<BackupPlanner.Item>, existing: Map<String, Set<Int>>) {
        val conflicts = plan.filter { it.action == BackupPlanner.Action.CONFLICT }
        val missing = plan.filter { it.action == BackupPlanner.Action.MISSING_APP }.map { it.entry.appLabel }.distinct()
        fun go(choice: BackupPlanner.ConflictChoice) {
            val steps = BackupPlanner.steps(plan, existing, choice)
            if (steps.isEmpty()) {
                opened.discard()
                message(getString(R.string.restore_partial_title),
                    if (missing.isNotEmpty()) getString(R.string.restore_missing, missing.joinToString("، ")) else getString(R.string.restore_nothing))
                return
            }
            runRestore(opened, steps, missing)
        }
        if (conflicts.isEmpty()) { go(BackupPlanner.ConflictChoice.SKIP); return }
        val names = conflicts.joinToString("\n") { "• " + (it.entry.customName ?: (it.entry.appLabel + " " + fa(it.entry.slot + 1))) }
        AlertDialog.Builder(this)
            .setTitle(R.string.restore_conflict_title)
            .setMessage(getString(R.string.restore_conflict_message, names))
            .setPositiveButton(R.string.restore_as_new) { _, _ -> go(BackupPlanner.ConflictChoice.AS_NEW_COPY) }
            .setNeutralButton(R.string.restore_replace) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(R.string.restore_replace_confirm_title)
                    .setMessage(R.string.restore_replace_confirm_message)
                    .setPositiveButton(R.string.restore_replace) { _, _ -> go(BackupPlanner.ConflictChoice.REPLACE) }
                    .setNegativeButton(R.string.cancel) { _, _ -> opened.discard() }
                    .setOnCancelListener { opened.discard() }
                    .show()
            }
            .setNegativeButton(R.string.restore_skip) { _, _ -> go(BackupPlanner.ConflictChoice.SKIP) }
            .setOnCancelListener { opened.discard() }
            .show()
    }

    private fun runRestore(opened: BackupService.Opened, steps: List<BackupPlanner.Step>, missing: List<String>) {
        val p = progress()
        job({
            try {
                BackupService.restore(this, opened, steps, missing, p)
            } finally {
                opened.discard()
            }
        }) { r ->
            r.onSuccess { res ->
                val parts = ArrayList<String>()
                if (res.restored.isNotEmpty()) parts += getString(R.string.restore_done_list, res.restored.joinToString("، "))
                if (res.failed.isNotEmpty()) parts += getString(R.string.restore_failed_list,
                    res.failed.entries.joinToString("، ") { it.key + " (" + it.value + ")" })
                if (res.missingApps.isNotEmpty()) parts += getString(R.string.restore_missing, res.missingApps.joinToString("، "))
                if (res.restored.isNotEmpty()) parts += getString(R.string.restore_relogin_note)
                val ok = res.failed.isEmpty() && res.missingApps.isEmpty()
                message(getString(if (ok) R.string.restore_done_title else R.string.restore_partial_title), parts.joinToString("\n\n"))
            }.onFailure { handleFailure(it, R.string.restore_failed) }
            loadSafety()
            loadRelogin()
        }
    }

    // ---- the two main actions (0.2.9 final) ----

    private fun toggle(v: View) {
        v.visibility = if (v.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        bindToggles()
    }

    private fun bindToggles() {
        safetyToggle.text = getString(R.string.safety_toggle) + if (safetyBox.visibility == View.VISIBLE) "  ▴" else "  ▾"
        advancedToggle.text = getString(R.string.advanced_toggle) + if (advancedBox.visibility == View.VISIBLE) "  ▴" else "  ▾"
    }

    private fun deviceText(s: com.velora.multiclone.core.backup.BackupSummary): String =
        s.deviceModel.ifEmpty { if (s.installId == BackupPrefs.installId(this)) getString(R.string.device_this) else getString(R.string.device_other) }

    private fun googleReady(): String? = BackupPrefs.account(this)?.takeIf { BackupPrefs.googleConfigured }

    /** «پشتیبان‌گیری کامل»: every copy with its data, keys and name, to Drive when signed in, else to a file. */
    private fun fullBackup() {
        if (running) { toast(getString(R.string.backup_busy)); return }
        val email = googleReady()
        if (email != null) backupNow(email) else startExport()
    }

    /**
     * «بازگردانی کامل»: the newest backup in Drive (any phone) when signed in, else a picked
     * file; every copy in it comes back, copies already here are moved aside safely first.
     */
    private fun fullRestore() {
        if (running) { toast(getString(R.string.backup_busy)); return }
        val email = googleReady()
        if (email == null) { pendingAutoRestore = true; openFile.launch(arrayOf("*/*")); return }
        job({ BackupService.remoteBackups(drive(email)).filter { it.summary.cloneCount > 0 } }) { r ->
            val list = r.getOrElse { handleFailure(it, R.string.restore_failed); return@job }
            val newest = list.maxByOrNull { it.summary.createdAt }
            if (newest == null) { message(getString(R.string.restore_full), getString(R.string.restore_full_none)); return@job }
            restoreRemote(email, newest, full = true)
        }
    }

    /** One confirmation, then everything: no per-copy choice; conflicts are REPLACE (moved aside, undoable). */
    private fun confirmFullRestore(opened: BackupService.Opened, plan: List<BackupPlanner.Item>, existing: Map<String, Set<Int>>) {
        if (isFinishing || isDestroyed) { opened.discard(); return }
        val missing = plan.filter { it.action == BackupPlanner.Action.MISSING_APP }.map { it.entry.appLabel }.distinct()
        val steps = BackupPlanner.steps(plan, existing, BackupPlanner.ConflictChoice.REPLACE)
        if (steps.isEmpty()) {
            opened.discard()
            message(getString(R.string.restore_partial_title),
                if (missing.isNotEmpty()) getString(R.string.restore_missing, missing.joinToString("، ")) else getString(R.string.restore_nothing))
            return
        }
        var started = false
        AlertDialog.Builder(this)
            .setTitle(R.string.restore_full_confirm_title)
            .setMessage(getString(R.string.restore_full_confirm_message, fa(steps.size), formatDate(opened.manifest.createdAt)))
            .setPositiveButton(R.string.restore_full) { _, _ -> started = true; runRestore(opened, steps, missing) }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (!started) opened.discard() }
            .show()
    }

    /** «این نسخه‌ها برای بکاپ کامل یک بار ورود دوباره لازم دارند: …» (keys still in the phone's hardware). */
    private fun loadRelogin() {
        jobs.execute {
            val names = runCatching {
                BackupService.copiesWithHardwareKeys(BackupService.listClones(this)).map { it.displayName }
            }.onFailure { CrashLog.record("hardware keys check", it) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (names.isEmpty()) relogin.visibility = View.GONE
                else {
                    relogin.text = getString(R.string.backup_relogin, names.joinToString("، ")) + "\n" + getString(R.string.backup_relogin_how)
                    relogin.visibility = View.VISIBLE
                }
            }
        }
    }

    // ---- «نسخه‌های کنار گذاشته‌شده» (restore-safety) ----

    private class SafetyRow(val entry: RestoreSafety.Entry, val label: String, val copyExists: Boolean)

    /** Reads the list on the job thread (files only; the copies' names from the phone). */
    private fun loadSafety() {
        if (safetyBox.childCount == 0) showSafetyText(getString(R.string.safety_loading))
        jobs.execute {
            val r = runCatching {
                val existing = runCatching { BackupService.listClones(this).map { it.packageName to it.slot }.toSet() }.getOrNull()
                BackupService.listSafety().map { s ->
                    s to s.entries.map { e -> SafetyRow(e, safetyLabel(e), existing?.contains(e.packageName to e.slot) ?: true) }
                }
            }
            r.exceptionOrNull()?.let { CrashLog.record("restore-safety list", it) }
            runOnUiThread { if (!isDestroyed) showSafety(r) }
        }
    }

    private fun safetyLabel(e: RestoreSafety.Entry): String {
        e.customName?.takeIf { it.isNotBlank() }?.let { return it }
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(e.packageName, 0)).toString() }
            .getOrDefault(e.packageName)
        return app + " " + fa(e.slot + 1)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun safetyText(s: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textDirection = View.TEXT_DIRECTION_ANY_RTL
        setLineSpacing(0f, 1.2f)
    }

    private fun safetyHeader() {
        safetyBox.removeAllViews()
        val title = safetyText(getString(R.string.safety_title), 17f, getColor(R.color.hz_gold), bold = true)
        safetyBox.addView(title)
        HzGold.goldText(title)
        safetyBox.addView(safetyText(getString(R.string.safety_note), 13f, getColor(R.color.hz_text_dim)),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun showSafetyText(s: String) {
        safetyHeader()
        safetyBox.addView(safetyText(s, 14f, android.graphics.Color.WHITE), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun showSafety(r: Result<List<Pair<RestoreSafety.Stamp, List<SafetyRow>>>>) {
        val list = r.getOrElse { showSafetyText(getString(R.string.safety_load_failed, errorText(it))); return }
        if (list.isEmpty()) { showSafetyText(getString(R.string.safety_empty)); return }
        safetyHeader()
        for ((stamp, rows) in list) {
            val when_ = stamp.at?.let { formatDate(it) } ?: stamp.stamp
            safetyBox.addView(safetyText(getString(R.string.safety_stamp, when_), 14f, getColor(R.color.hz_gold), bold = true),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
            for (row in rows) safetyBox.addView(safetyRow(row, when_), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    private fun safetyRow(row: SafetyRow, whenText: String): View {
        val e = row.entry
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        val icon = android.widget.ImageView(this).apply {
            setImageDrawable(runCatching { packageManager.getApplicationIcon(e.packageName) }.getOrElse { this@BackupActivity.getDrawable(R.mipmap.ic_launcher) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        box.addView(icon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(safetyText(row.label, 15f, android.graphics.Color.WHITE, bold = true))
        val bits = ArrayList<String>()
        bits += getString(R.string.safety_slot, fa(e.slot + 1))
        bits += size(e.bytes)
        if (e.keysDir?.let { java.io.File(it, "softkeys.bin").isFile } == true) bits += getString(R.string.safety_keys)
        col.addView(safetyText(bits.joinToString(" · "), 12.5f, getColor(R.color.hz_text_dim)))
        if (e.undoOf != null) col.addView(safetyText(getString(R.string.safety_from_backup), 12.5f, getColor(R.color.hz_text_dim)))
        if (!row.copyExists) col.addView(safetyText(getString(R.string.safety_missing_copy), 12.5f, getColor(R.color.hz_text_dim)))
        box.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val btn = safetyText(getString(R.string.safety_undo), 14f, getColor(R.color.hz_gold_light), bold = true).apply {
            gravity = android.view.Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            minHeight = dp(40); minWidth = dp(92)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GoldEdgeDrawable(radiusDp = 20f, strokeDp = 1f, edgeAlpha = 200)
            isClickable = true; isFocusable = true
            contentDescription = getString(R.string.safety_undo) + " " + row.label
            setOnClickListener { confirmUndo(row, whenText) }
        }
        box.addView(btn, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        return box
    }

    private fun confirmUndo(row: SafetyRow, whenText: String) {
        if (running) { toast(getString(R.string.backup_busy)); return }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.safety_undo_confirm_title, row.label))
            .setMessage(getString(R.string.safety_undo_confirm_message, whenText))
            .setPositiveButton(R.string.safety_undo) { _, _ -> undo(row) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun undo(row: SafetyRow) {
        job({
            runOnUiThread { progressText.text = getString(R.string.safety_stage) }
            BackupService.undoRestore(this, row.entry)
        }) { r ->
            r.onSuccess { out ->
                val lines = ArrayList<String>()
                lines += getString(R.string.safety_undo_done, row.label)
                if (out.reinstalled) lines += getString(R.string.safety_undo_reinstalled)
                if (out.result.newStamp != null) lines += getString(R.string.safety_undo_done_aside)
                message(getString(R.string.safety_undo_done_title), lines.joinToString("\n\n"))
            }.onFailure { handleFailure(it, R.string.safety_undo_failed) }
            loadSafety()
        }
    }

    // ---- optional passphrase ----

    private fun setPassphraseSwitch(on: Boolean) {
        ignoreSwitch = true
        passphrase.isChecked = on
        ignoreSwitch = false
    }

    private fun togglePassphrase(@Suppress("UNUSED_PARAMETER") on: Boolean) {
        // replaced by «کد بازیابی تازه» (the switch is hidden)
        setPassphraseSwitch(false)
    }

    // ---- recovery code (0.2.9 final) ----

    /** Blocks the job thread on the two dialogs; see BackupService.RecoveryUi. */
    private val recoveryUi = object : BackupService.RecoveryUi {
        override fun showNewCode(code: String): Boolean {
            val latch = CountDownLatch(1)
            var ok = false
            runOnUiThread { showCodeDialog(code) { ok = it; latch.countDown() } }
            latch.await()
            return ok
        }

        override fun askCode(wrongBefore: Boolean): CharArray? {
            val latch = CountDownLatch(1)
            var out: CharArray? = null
            runOnUiThread {
                codeInputDialog(if (wrongBefore) getString(R.string.code_wrong_again) else getString(R.string.code_enter)) { out = it; latch.countDown() }
            }
            latch.await()
            return out
        }
    }

    private fun showCodeDialog(code: String, done: (Boolean) -> Unit) {
        if (isFinishing || isDestroyed) { done(false); return }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        box.addView(TextView(this).apply {
            text = getString(R.string.code_new_message)
            textSize = 14f
        })
        val codeView = TextView(this).apply {
            text = code
            textSize = 22f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = android.view.Gravity.CENTER
            setTextColor(getColor(R.color.hz_gold_light))
            setPadding(0, pad / 2, 0, pad / 2)
        }
        box.addView(codeView, LinearLayout.LayoutParams(-1, -2))
        val copy = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.code_copy)
            setOnClickListener {
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.code_title), code))
                toast(getString(R.string.code_copied))
            }
        }
        box.addView(copy, LinearLayout.LayoutParams(-1, -2))
        val share = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.code_share)
            setOnClickListener {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_TEXT, getString(R.string.code_share_text, code))
                runCatching { startActivity(android.content.Intent.createChooser(send, getString(R.string.code_share))) }
            }
        }
        box.addView(share, LinearLayout.LayoutParams(-1, -2))
        var answered = false
        AlertDialog.Builder(this)
            .setTitle(R.string.code_title)
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(R.string.code_saved) { _, _ -> answered = true; done(true) }
            .setNegativeButton(R.string.cancel) { _, _ -> answered = true; done(false) }
            .setOnDismissListener { if (!answered) { answered = true; done(false) } }
            .show()
    }

    private fun codeInputDialog(text: String, done: (CharArray?) -> Unit) {
        if (isFinishing || isDestroyed) { done(null); return }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val l = TextInputLayout(this).apply { hint = getString(R.string.code_hint) }
        val e = TextInputEditText(l.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            textDirection = View.TEXT_DIRECTION_LTR
        }
        l.addView(e)
        box.addView(l)
        var answered = false
        AlertDialog.Builder(this)
            .setTitle(R.string.code_title)
            .setMessage(text)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                answered = true
                val v = e.text?.toString().orEmpty()
                done(if (v.isBlank()) null else v.toCharArray())
            }
            .setNegativeButton(R.string.cancel) { _, _ -> answered = true; done(null) }
            .setOnDismissListener { if (!answered) { answered = true; done(null) } }
            .show()
    }

    /**
     * Review 2026-12-22: with only Google Block Store holding the backup key (the default on a
     * phone with a screen lock), clearing Hamzad's storage, reinstalling it with Google backup
     * off, or a phone without Google restore loses the key, and then no backup can be opened:
     * exactly the "copies are gone" case backups exist for. After a backup, once per account, the
     * user is asked to make a recovery code (shown once, can be saved/shared). Never automatic.
     */
    private fun nudgeRecoveryCode(email: String) {
        val prefs = getSharedPreferences("hamzad_backup_nudge", MODE_PRIVATE)
        val k = "code_nudge_" + email.lowercase()
        if (prefs.getBoolean(k, false)) return
        job({ BackupService.keyProtection(drive(email)) }) { r ->
            val env = r.getOrNull() ?: return@job
            // 0.2.10: with the Drive escrow the Google account alone opens the backups; the code
            // stays optional in «پیشرفته» and is not pushed.
            if (env.recovery != null || env.hasEscrow) { prefs.edit().putBoolean(k, true).apply(); return@job }
            if (isFinishing || isDestroyed) return@job
            AlertDialog.Builder(this)
                .setTitle(R.string.code_nudge_title)
                .setMessage(R.string.code_nudge_text)
                .setPositiveButton(R.string.code_new_make) { _, _ ->
                    prefs.edit().putBoolean(k, true).apply()
                    job({ BackupService.newRecoveryCode(this, drive(email), email, recoveryUi, askPassphrase) }) { r2 ->
                        r2.onSuccess { toast(getString(R.string.code_new_done)) }.onFailure { handleFailure(it, R.string.backup_failed) }
                    }
                }
                .setNegativeButton(R.string.code_nudge_later) { _, _ -> prefs.edit().putBoolean(k, true).apply() }
                .show()
        }
    }

    private fun confirmNewRecoveryCode() {
        val email = googleReady() ?: return startSignIn()
        AlertDialog.Builder(this)
            .setTitle(R.string.code_new_title)
            .setMessage(R.string.code_new_confirm)
            .setPositiveButton(R.string.code_new_make) { _, _ ->
                job({ BackupService.newRecoveryCode(this, drive(email), email, recoveryUi, askPassphrase) }) { r ->
                    r.onSuccess { toast(getString(R.string.code_new_done)) }.onFailure { handleFailure(it, R.string.backup_failed) }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** [done] gets the passphrase, or null when cancelled. [confirm]: new passphrase, typed twice. */
    private fun passphraseDialog(text: String, confirm: Boolean, onCancel: (() -> Unit)? = null, done: (CharArray?) -> Unit) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun field(hint: Int): TextInputEditText {
            val l = TextInputLayout(this).apply {
                this.hint = getString(hint)
                endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            }
            val e = TextInputEditText(l.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            l.addView(e)
            box.addView(l)
            return e
        }
        val first = field(R.string.passphrase_hint)
        val second = if (confirm) field(R.string.passphrase_repeat) else null
        var answered = false
        AlertDialog.Builder(this)
            .setTitle(R.string.passphrase_title)
            .setMessage(text)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                answered = true
                val a = first.text?.toString().orEmpty()
                val b = second?.text?.toString()
                if (confirm && (a.length < 6 || a != b)) {
                    toast(getString(R.string.passphrase_mismatch)); onCancel?.invoke(); done(null)
                } else if (a.isEmpty()) done(null) else done(a.toCharArray())
            }
            .setNegativeButton(R.string.cancel) { _, _ -> answered = true; onCancel?.invoke(); done(null) }
            .setOnDismissListener { if (!answered) { answered = true; onCancel?.invoke(); done(null) } }
            .show()
    }

    // ---- local file ----

    private fun startExport() {
        val email = BackupPrefs.account(this)
        if (email != null && BackupPrefs.googleConfigured) {
            job({ BackupCrypto.KeySpec.Ring(BackupService.accountKeyring(this, drive(email), email, recoveryUi, askPassphrase)) as BackupCrypto.KeySpec }) { r ->
                r.onSuccess { pendingExportSpec = it; createFile.launch(BackupService.suggestedExportName()) }
                    .onFailure { handleFailure(it, R.string.export_failed) }
            }
        } else {
            // no Google account / Google Play services: the file gets its own recovery code (Argon2id)
            job({
                val code = com.velora.multiclone.core.backup.RecoveryCode.generate()
                if (!recoveryUi.showNewCode(code)) throw BackupService.UserMessage(Msg.CODE_NOT_SAVED)
                BackupCrypto.KeySpec.Recovery(code.toCharArray()) as BackupCrypto.KeySpec
            }) { r ->
                r.onSuccess { pendingExportSpec = it; createFile.launch(BackupService.suggestedExportName()) }
                    .onFailure { handleFailure(it, R.string.export_failed) }
            }
        }
    }

    private fun export(uri: Uri, spec: BackupCrypto.KeySpec) {
        val p = progress()
        job({
            contentResolver.openOutputStream(uri, "w")!!.use { BackupService.exportTo(this, it, spec, p) }
        }) { r ->
            r.onSuccess { toast(getString(R.string.export_done, fa(it.clones.size))) }
                .onFailure { handleFailure(it, R.string.export_failed) }
        }
    }

    private fun import(uri: Uri, auto: Boolean = false) {
        val email = BackupPrefs.account(this)
        job({
            val file = contentResolver.openInputStream(uri)!!.use { BackupService.importCopy(this, it) }
            try {
                val opened = when (val h = BackupService.headerOf(file)) {
                    is BackupCrypto.HeaderInfo.Account -> {
                        if (email == null || !BackupPrefs.googleConfigured) throw BackupService.UserMessage(getString(R.string.import_needs_account))
                        val ring = BackupService.accountKeyring(this, drive(email), email, recoveryUi, askPassphrase)
                        BackupService.open(file, temp = true) { BackupCrypto.KeySpec.Ring(ring) }
                    }
                    is BackupCrypto.HeaderInfo.Recovery -> {
                        var result: BackupService.Opened? = null
                        var wrong = false
                        for (i in 0 until 5) {
                            val c = recoveryUi.askCode(wrong) ?: throw BackupService.UserMessage(Msg.NEEDS_CODE)
                            try {
                                result = BackupService.open(file, temp = true) { BackupCrypto.KeySpec.Recovery(c) }
                                break
                            } catch (e: BackupService.UserMessage) {
                                if (e.message != Msg.WRONG_KEY) throw e
                                wrong = true
                            } catch (e: BackupCrypto.WrongKey) {
                                wrong = true
                            }
                        }
                        result ?: throw BackupService.UserMessage(Msg.CODE_WRONG)
                    }
                    is BackupCrypto.HeaderInfo.Passphrase -> {
                        var result: BackupService.Opened? = null
                        var wrong = false
                        for (i in 0 until 5) {
                            val p = askPassphrase.passphrase(wrong) ?: throw BackupService.UserMessage(Msg.PASSPHRASE_NEEDED)
                            try {
                                result = BackupService.open(file, temp = true) { BackupCrypto.KeySpec.Passphrase(p) }
                                break
                            } catch (e: BackupService.UserMessage) {
                                if (e.message != Msg.WRONG_KEY) throw e
                                wrong = true
                            }
                        }
                        result ?: throw BackupService.UserMessage(Msg.PASSPHRASE_WRONG)
                    }
                }
                opened to BackupService.plan(this, opened)
            } catch (t: Throwable) {
                file.delete()
                throw t
            }
        }) { r ->
            r.onSuccess { (opened, plan) -> if (auto) confirmFullRestore(opened, plan.first, plan.second) else confirmRestore(opened, plan.first, plan.second) }
                .onFailure { handleFailure(it, R.string.restore_failed) }
        }
    }

    companion object {
        /** Opened from the first-launch offer: start Google sign-in at once. */
        const val EXTRA_SIGN_IN = "com.velora.multiclone.backup.SIGN_IN"
        /** Debug builds only (smoke screenshots): signed_out | signed_in | guest. */
        const val EXTRA_SMOKE_PREVIEW = "smoke_preview"
        /** One backup job at a time for the whole process (survives the screen being recreated). */
        private val jobs = Executors.newSingleThreadExecutor { r -> Thread(r, "multiclone-backup") }
        @Volatile private var running = false
    }
}
