package com.velora.multiclone

import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.Sizes

/**
 * One copy's screen (tap a card): icon + number, editable name (pencil), «اجرا», and the copy's
 * settings: Google services (its slot), notifications, home-screen shortcut, storage, delete.
 */
class CloneActivity : AppCompatActivity() {
    private var clone: Clone? = null
    private lateinit var name: TextInputEditText
    private lateinit var googleSwitch: MaterialSwitch
    private lateinit var notificationsSwitch: MaterialSwitch
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_clone)
        val pkg = intent.getStringExtra(Shortcuts.EXTRA_PKG)
        val slot = intent.getIntExtra(Shortcuts.EXTRA_SLOT, -1)
        if (pkg.isNullOrEmpty() || slot < 0) { finish(); return }

        name = findViewById(R.id.name)
        googleSwitch = findViewById(R.id.google_switch)
        notificationsSwitch = findViewById(R.id.notifications_switch)
        findViewById<ImageView>(R.id.icon).setImageDrawable(CloneActions.icon(this, pkg))
        findViewById<TextView>(R.id.badge).text = PersianDigits.toPersian(slot + 1)

        val nameLayout = findViewById<TextInputLayout>(R.id.name_layout)
        nameLayout.setEndIconOnClickListener {
            name.requestFocus(); name.setSelection(name.text?.length ?: 0)
            getSystemService(InputMethodManager::class.java)?.showSoftInput(name, 0)
        }
        name.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { saveName(); name.clearFocus(); hideKeyboard(); true } else false
        }
        name.setOnFocusChangeListener { _, has -> if (!has) saveName() }

        findViewById<View>(R.id.launch).setOnClickListener { clone?.let { CloneActions.launch(this, it) } }
        findViewById<View>(R.id.row_shortcut).setOnClickListener { clone?.let { CloneActions.addShortcut(this, it) } }
        findViewById<View>(R.id.row_delete).setOnClickListener {
            clone?.let { c -> CloneActions.confirmDelete(this, c) { ok -> if (ok) finish() } }
        }
        findViewById<View>(R.id.row_google).setOnClickListener { googleSwitch.toggle() }
        findViewById<View>(R.id.row_notifications).setOnClickListener { notificationsSwitch.toggle() }
        googleSwitch.setOnCheckedChangeListener { _, on -> if (!binding) setGoogle(on) }
        notificationsSwitch.setOnCheckedChangeListener { _, on -> if (!binding) setNotifications(on) }
        load(pkg, slot)
    }

    override fun onPause() {
        super.onPause()
        if (::name.isInitialized) saveName()
    }

    private fun load(pkg: String, slot: Int) {
        Engine.read({
            val row = Engine.row(applicationContext, pkg, slot)
            row?.let { Triple(it, Engine.notificationsOn(it.clone), Engine.storageBytes(it.clone)) }
        }) { result ->
            val (row, notifications, bytes) = result.getOrNull() ?: run {
                Toast.makeText(this, R.string.clone_missing, Toast.LENGTH_LONG).show(); finish(); return@read
            }
            bind(row.clone)
            binding = true
            googleSwitch.isChecked = Settings.googleServicesForSlot(this, slot)
            notificationsSwitch.isChecked = notifications
            binding = false
            showGoogleNote(row.google)
            findViewById<TextView>(R.id.storage).text = getString(R.string.storage, Sizes.persian(bytes))
        }
    }

    private fun bind(c: Clone) {
        clone = c
        if (!name.hasFocus()) name.setText(c.customName ?: c.displayName)
        findViewById<TextInputLayout>(R.id.name_layout).placeholderText =
            CloneNaming.defaultLabel(c.appLabel, c.slot)
    }

    /** Saves the field when it differs from what is shown (empty = back to the default name). */
    private fun saveName() {
        val c = clone ?: return
        val typed = CloneNaming.normalize(name.text?.toString())
        val wanted = if (typed == CloneNaming.defaultLabel(c.appLabel, c.slot)) null else typed
        if (wanted == c.customName) return
        CloneActions.saveName(this, c, wanted) { renamed ->
            if (renamed != null) { clone = renamed; if (!name.hasFocus()) name.setText(renamed.displayName) }
        }
    }

    private fun setGoogle(on: Boolean) {
        val c = clone ?: return
        Engine.run({ Engine.setGoogleForSlot(applicationContext, c.slot, on) }) { result ->
            showGoogleNote(result.getOrDefault(false))
        }
    }

    private fun showGoogleNote(hasGms: Boolean) {
        val c = clone ?: return
        val note = findViewById<TextView>(R.id.google_note)
        note.visibility = View.VISIBLE
        note.text = if (googleSwitch.isChecked && !hasGms && phoneHasGms()) getString(R.string.google_slot_missing)
        else getString(R.string.google_slot_note, PersianDigits.toPersian(c.number))
    }

    private fun phoneHasGms() = runCatching { packageManager.getApplicationInfo("com.google.android.gms", 0); true }.getOrDefault(false)

    private fun setNotifications(on: Boolean) {
        val c = clone ?: return
        Engine.run({ Engine.setNotifications(c, on) }) { result ->
            if (result.getOrNull() != true) Toast.makeText(this, R.string.setting_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(name.windowToken, 0)
    }
}
