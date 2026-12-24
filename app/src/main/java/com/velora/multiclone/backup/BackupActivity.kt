package com.velora.multiclone.backup

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.CrashLog
import com.velora.multiclone.GoldEdgeDrawable
import com.velora.multiclone.HzGold
import com.velora.multiclone.NonFatal
import com.velora.multiclone.R
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.ProblemReports
import com.velora.multiclone.core.SignInScreen
import com.velora.multiclone.core.backup.AutoSync
import com.velora.multiclone.core.backup.RestoreSafety
import com.velora.multiclone.forceRtl
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * The Google account screen («ورود با گوگل», 0.2.20 design).
 *
 * 0.2.21 (owner): no backup or restore buttons. Signing in is all: the first thing after it is the
 * automatic check of the account's Drive for an earlier Hamzad backup, restored with no tap
 * ([AutoRestore]; guard in core AutoSync: an empty phone gets everything back, a phone with copies
 * only the copies that are not here; nothing is replaced). Backups are automatic (BackupWorker).
 * The screen shows one status line («در حال بازیابی اطلاعات قبلی…» / «اطلاعات قبلی بازیابی شد»)
 * and, under «پیشرفته», the recovery code and «خروج از حساب». A guest goes straight to the main
 * screen («ادامه به‌عنوان مهمان») and sees no backup UI anywhere.
 */
class BackupActivity : AppCompatActivity() {
    private lateinit var mainSignIn: MaterialButton
    private lateinit var guestBtn: MaterialButton
    private lateinit var privacyLine: TextView
    private lateinit var heroBox: View
    private lateinit var heroLogo: View
    private lateinit var heroTitle: TextView
    private lateinit var heroTagline: TextView
    private lateinit var statusBox: View
    private lateinit var statusProgress: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var accountBox: View
    private lateinit var account: TextView
    private lateinit var mainStatus: TextView
    private lateinit var relogin: TextView
    private lateinit var safetyToggle: TextView
    private lateinit var safetyBox: LinearLayout
    private lateinit var advancedToggle: TextView
    private lateinit var advancedBox: View
    private lateinit var signOut: MaterialButton
    private lateinit var recoveryCode: MaterialButton

    /** Debug builds only: signed_out | signed_in | guest | restoring | restored, drawn for the smoke's screenshots (nothing is saved). */
    private var preview: String? = null
    private val googleOn: Boolean get() = BackupPrefs.googleConfigured || preview != null

    private var pendingEmail: String? = null
    private var pendingName: String? = null
    private var safetyCount = 0

    private val statusListener: () -> Unit = { runOnUiThread { if (!isDestroyed) refreshUi() } }

    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val email = pendingEmail ?: return@registerForActivityResult
        if (r.resultCode != Activity.RESULT_OK) {
            toast(getString(R.string.backup_permission_denied)); return@registerForActivityResult
        }
        GoogleAuth.resultFromIntent(this, r.data)
            .onSuccess { onAuthorized(email, pendingName) }
            .onFailure { signInFailed("drive consent result", it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_backup)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        pendingEmail = savedInstanceState?.getString("pending_email")
        pendingName = savedInstanceState?.getString("pending_name")
        preview = if (com.velora.multiclone.BuildConfig.DEBUG) intent.getStringExtra(EXTRA_SMOKE_PREVIEW) else null
        mainSignIn = findViewById(R.id.b_main_sign_in)
        guestBtn = findViewById(R.id.b_guest)
        privacyLine = findViewById(R.id.b_signin_privacy)
        heroBox = findViewById(R.id.b_hero_box)
        heroLogo = findViewById(R.id.b_hero_logo)
        heroTitle = findViewById(R.id.b_hero_title)
        heroTagline = findViewById(R.id.b_hero_tagline)
        statusBox = findViewById(R.id.b_status_box)
        statusProgress = findViewById(R.id.b_status_progress)
        statusText = findViewById(R.id.b_status_text)
        statusDetail = findViewById(R.id.b_status_detail)
        accountBox = findViewById(R.id.b_account_box)
        account = findViewById(R.id.b_account)
        mainStatus = findViewById(R.id.b_main_status)
        relogin = findViewById(R.id.b_relogin)
        safetyToggle = findViewById(R.id.b_safety_toggle)
        safetyBox = findViewById(R.id.b_safety_box)
        advancedToggle = findViewById(R.id.b_advanced_toggle)
        advancedBox = findViewById(R.id.b_advanced_box)
        signOut = findViewById(R.id.b_sign_out)
        recoveryCode = findViewById(R.id.b_recovery_code)

        findViewById<View>(R.id.b_hero_glow).background = com.velora.multiclone.RadialGlowDrawable(android.graphics.Color.argb(120, 201, 163, 90))
        HzGold.goldText(heroTitle)
        statusBox.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1.2f)
        safetyBox.background = GoldEdgeDrawable(radiusDp = 16f)
        mainSignIn.iconTint = null // the Google "G" keeps its four colours
        mainSignIn.setOnClickListener { startSignIn() }
        guestBtn.setOnClickListener { continueAsGuest() }
        signOut.setOnClickListener { confirmSignOut() }
        recoveryCode.setOnClickListener { confirmNewRecoveryCode() }
        safetyToggle.setOnClickListener { toggle(safetyBox) }
        advancedToggle.setOnClickListener { toggle(advancedBox) }
        if (savedInstanceState?.getBoolean("safety_open") == true) safetyBox.visibility = View.VISIBLE
        if (savedInstanceState?.getBoolean("advanced_open") == true) advancedBox.visibility = View.VISIBLE
        bindToggles()
        refreshUi()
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
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }

    override fun onResume() {
        super.onResume()
        AutoRestore.addListener(statusListener)
        // an unfinished sign-in check (no network before, app closed, recovery code) goes on here;
        // on this screen the recovery code can be asked for
        if (preview == null) AutoRestore.resumeIfPending(this, recoveryUi, askPassphrase)
        refreshUi()
        if (preview == null && BackupPrefs.account(this) != null) { loadSafety(); loadRelogin() }
    }

    override fun onPause() {
        super.onPause()
        AutoRestore.removeListener(statusListener)
    }

    // ---- UI state ----

    private fun refreshUi() {
        val email = when (preview) {
            null -> BackupPrefs.account(this)
            "signed_in", "restoring", "restored" -> "you@example.com"
            else -> null
        }
        val signedIn = email != null
        val err = if (preview == null) BackupPrefs.lastError(this) else null
        val guest = if (preview != null) preview == "guest" else BackupPrefs.guest(this)
        val v = SignInScreen.view(googleOn, signedIn, err == BackupWorker.NEEDS_SIGN_IN, guest)
        mainSignIn.visibility = if (v.google) View.VISIBLE else View.GONE
        guestBtn.visibility = if (v.guestButton) View.VISIBLE else View.GONE
        privacyLine.visibility = if (v.privacy) View.VISIBLE else View.GONE
        bindHero(v.heroLarge)
        accountBox.visibility = if (signedIn) View.VISIBLE else View.GONE
        if (signedIn) {
            account.text = getString(R.string.backup_signed_in, email)
            val lines = ArrayList<String>()
            lines += getString(R.string.auto_backup_on)
            val at = if (preview == null) BackupPrefs.lastBackupAt(this) else 0L
            lines += if (at > 0) getString(R.string.backup_last, formatDate(at)) else getString(R.string.backup_last_never)
            if (err == BackupWorker.NEEDS_SIGN_IN) lines += getString(R.string.backup_needs_sign_in)
            else if (!err.isNullOrBlank()) lines += getString(R.string.backup_last_error, err)
            mainStatus.text = lines.joinToString("\n")
        }
        bindStatus(signedIn)
    }

    /** The one status line of the automatic restore (no buttons). */
    private fun bindStatus(signedIn: Boolean) {
        val s = when (preview) {
            "restoring" -> AutoSync.Status.RESTORING
            "restored" -> AutoSync.Status.RESTORED
            null -> if (signedIn) AutoRestore.status else AutoSync.Status.NONE
            else -> AutoSync.Status.NONE
        }
        val detail = when (preview) {
            "restoring" -> getString(R.string.backup_stage_downloading, Formatter.formatShortFileSize(this, 48L * 1024 * 1024))
            "restored" -> getString(R.string.auto_restore_count, PersianDigits.toPersian(3))
            null -> AutoRestore.detail
            else -> null
        }
        val text = when (s) {
            AutoSync.Status.NONE -> null
            AutoSync.Status.CHECKING -> getString(R.string.auto_restore_checking)
            AutoSync.Status.RESTORING -> getString(R.string.auto_restore_running)
            AutoSync.Status.RESTORED -> getString(R.string.auto_restore_done)
            AutoSync.Status.NOTHING_FOUND -> getString(R.string.auto_restore_none)
            AutoSync.Status.NEEDS_CODE -> getString(R.string.auto_restore_needs_code)
            AutoSync.Status.WAITING_NETWORK -> getString(R.string.auto_restore_waiting)
            AutoSync.Status.FAILED -> getString(R.string.auto_restore_failed)
        }
        statusBox.visibility = if (text == null) View.GONE else View.VISIBLE
        statusText.text = text.orEmpty()
        statusProgress.visibility = if (AutoSync.busy(s)) View.VISIBLE else View.GONE
        statusDetail.text = detail.orEmpty()
        statusDetail.visibility = if (detail.isNullOrEmpty()) View.GONE else View.VISIBLE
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
     * «ادامه به‌عنوان مهمان»: the app without Google sign-in or cloud backup; nothing leaves the
     * phone. Remembered; 0.2.21: straight to the main screen.
     */
    private fun continueAsGuest() {
        if (preview == null) {
            BackupPrefs.setGuest(this, true)
            BackupPrefs.setFirstRunPromptShown(this)
        }
        startActivity(Intent(this, com.velora.multiclone.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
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

    /** Runs [work] off the UI thread, one job at a time; [done] runs on the UI thread. */
    private fun <T> job(work: () -> T, done: (Result<T>) -> Unit) {
        if (running) { toast(getString(R.string.backup_busy)); return }
        running = true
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

    /** Blocks the job thread until the user typed the old optional passphrase (or cancelled). */
    private val askPassphrase = BackupService.PassphraseProvider { wrongBefore ->
        val latch = CountDownLatch(1)
        var out: CharArray? = null
        runOnUiThread {
            passphraseDialog(if (wrongBefore) getString(R.string.passphrase_wrong) else getString(R.string.passphrase_enter)) {
                out = it; latch.countDown()
            }
        }
        latch.await()
        out
    }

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

    /** 0.2.21: a sign-in that failed (not cancelled) is reported automatically. */
    private fun signInFailed(step: String, t: Throwable) {
        toast(getString(R.string.backup_sign_in_failed, errorText(t)))
        NonFatal.report(this, ProblemReports.Event.SIGN_IN_FAILED,
            "google sign-in failed at $step: ${t.javaClass.name}\n" + CrashLog.stack(t))
    }

    private fun startSignIn() {
        if (preview != null) return
        GoogleAuth.signIn(this) { r ->
            when (r) {
                is GoogleAuth.SignInResult.Ok -> authorizeDrive(r.account.email, r.account.displayName)
                GoogleAuth.SignInResult.Cancelled -> Unit
                is GoogleAuth.SignInResult.Failed -> signInFailed("credential", r.error)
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
            }.onFailure { signInFailed("drive authorization", it) }
        }
    }

    /**
     * Signed in. A new account (not the one already signed in here): its automatic restore check
     * runs first (AutoRestore); automatic backups wait for it and start after.
     */
    private fun onAuthorized(email: String, name: String?) {
        val previous = BackupPrefs.account(this)
        BackupPrefs.setAccount(this, email, name)
        BackupPrefs.setGuest(this, SignInScreen.guestAfter(BackupPrefs.guest(this), signedIn = true))
        if (BackupPrefs.lastError(this) == BackupWorker.NEEDS_SIGN_IN) BackupPrefs.recordError(this, null)
        val newAccount = previous == null || !previous.equals(email, ignoreCase = true)
        if (newAccount) AutoRestore.startAfterSignIn(this, email, recoveryUi, askPassphrase)
        BackupWorker.sync(this)
        refreshUi()
    }

    private fun confirmSignOut() {
        if (preview != null) return
        AlertDialog.Builder(this)
            .setTitle(R.string.backup_sign_out_title)
            .setMessage(R.string.backup_sign_out_message)
            .setPositiveButton(R.string.backup_sign_out) { _, _ ->
                GoogleAuth.signOut(this)
                BackupPrefs.forgetAccount(this)
                BackupPrefs.setAutoRestorePending(this, null)
                BackupWorker.sync(this)
                refreshUi()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- collapsible parts ----

    private fun toggle(v: View) {
        v.visibility = if (v.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        bindToggles()
    }

    private fun bindToggles() {
        safetyToggle.text = getString(R.string.safety_toggle) + if (safetyBox.visibility == View.VISIBLE) "  ▴" else "  ▾"
        advancedToggle.text = getString(R.string.advanced_toggle) + if (advancedBox.visibility == View.VISIBLE) "  ▴" else "  ▾"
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

    // ---- «نسخه‌های کنار گذاشته‌شده» (restore-safety of older «جایگزین کن» restores) ----

    private class SafetyRow(val entry: RestoreSafety.Entry, val label: String, val copyExists: Boolean)

    private fun loadSafety() {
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

    /** Shown only when something was set aside (nothing to see otherwise). */
    private fun showSafety(r: Result<List<Pair<RestoreSafety.Stamp, List<SafetyRow>>>>) {
        val list = r.getOrNull().orEmpty()
        safetyCount = list.sumOf { it.second.size }
        safetyToggle.visibility = if (safetyCount > 0) View.VISIBLE else View.GONE
        if (safetyCount == 0) { safetyBox.visibility = View.GONE; return }
        safetyBox.removeAllViews()
        val title = safetyText(getString(R.string.safety_title), 17f, getColor(R.color.hz_gold), bold = true)
        safetyBox.addView(title)
        HzGold.goldText(title)
        safetyBox.addView(safetyText(getString(R.string.safety_note), 13f, getColor(R.color.hz_text_dim)),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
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
        job({ BackupService.undoRestore(this, row.entry) }) { r ->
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

    // ---- recovery code ----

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
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, getString(R.string.code_share_text, code))
                runCatching { startActivity(Intent.createChooser(send, getString(R.string.code_share))) }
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

    private fun googleReady(): String? = BackupPrefs.account(this)?.takeIf { BackupPrefs.googleConfigured }

    private fun confirmNewRecoveryCode() {
        if (preview != null) return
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

    /** The old optional passphrase (backups made before 0.2.9 final), asked only when such a backup needs it. */
    private fun passphraseDialog(text: String, done: (CharArray?) -> Unit) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val l = TextInputLayout(this).apply {
            hint = getString(R.string.passphrase_hint)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val first = TextInputEditText(l.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        l.addView(first)
        box.addView(l)
        var answered = false
        AlertDialog.Builder(this)
            .setTitle(R.string.passphrase_title)
            .setMessage(text)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                answered = true
                val a = first.text?.toString().orEmpty()
                done(if (a.isEmpty()) null else a.toCharArray())
            }
            .setNegativeButton(R.string.cancel) { _, _ -> answered = true; done(null) }
            .setOnDismissListener { if (!answered) { answered = true; done(null) } }
            .show()
    }

    companion object {
        /** Opened from the first-launch offer: start Google sign-in at once. */
        const val EXTRA_SIGN_IN = "com.velora.multiclone.backup.SIGN_IN"
        /** Debug builds only (smoke screenshots): signed_out | signed_in | guest | restoring | restored. */
        const val EXTRA_SMOKE_PREVIEW = "smoke_preview"
        /** One job at a time for the whole process (survives the screen being recreated). */
        private val jobs = Executors.newSingleThreadExecutor { r -> Thread(r, "multiclone-backup") }
        @Volatile private var running = false
    }
}
