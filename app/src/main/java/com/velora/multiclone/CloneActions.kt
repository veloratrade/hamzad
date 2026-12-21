package com.velora.multiclone

import android.app.Activity
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.ErrorReport

/** What a copy's ⋮ menu (main screen) and its own screen both do. */
object CloneActions {
    fun launch(a: Activity, clone: Clone) {
        Toast.makeText(a, a.getString(R.string.launching, clone.displayName), Toast.LENGTH_SHORT).show()
        Engine.run({ Engine.launch(a.applicationContext, clone) }) { result ->
            val error = result.exceptionOrNull()
            if (error != null) {
                ReportDialog.showError(
                    a, a.getString(R.string.error_title),
                    a.getString(R.string.launch_error, ErrorReport.userMessage(error.message)),
                )
            } else if (result.getOrNull() != true) {
                ReportDialog.showError(a, a.getString(R.string.error_title), a.getString(R.string.launch_failed))
            }
        }
    }

    fun addShortcut(a: Activity, clone: Clone) {
        if (!Shortcuts.supported(a)) {
            Toast.makeText(a, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show(); return
        }
        val ok = Shortcuts.request(a, clone)
        Toast.makeText(a, if (ok) R.string.shortcut_requested else R.string.shortcut_failed, Toast.LENGTH_LONG).show()
    }

    /** «تغییر نام»: stores the name (empty = default) and relabels the shortcut. */
    fun saveName(a: Activity, clone: Clone, input: String?, done: (Clone?) -> Unit) {
        Engine.run({
            val renamed = Engine.rename(clone, input)
            Shortcuts.update(a.applicationContext, renamed)
            renamed
        }) { result ->
            result.onSuccess {
                Toast.makeText(a, a.getString(R.string.renamed, it.displayName), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(a, a.getString(R.string.rename_failed, it.message ?: ""), Toast.LENGTH_LONG).show()
            }
            done(result.getOrNull())
        }
    }

    fun renameDialog(a: Activity, clone: Clone, done: (Clone?) -> Unit) {
        val view = a.layoutInflater.inflate(R.layout.dialog_rename, null)
        val field = view.findViewById<TextInputEditText>(R.id.name)
        val layout = view.findViewById<TextInputLayout>(R.id.name_layout)
        val defaultName = CloneNaming.defaultLabel(clone.appLabel, clone.slot)
        layout.helperText = a.getString(R.string.rename_hint, defaultName)
        layout.placeholderText = defaultName
        field.setText(clone.customName ?: "")
        field.setSelection(field.text?.length ?: 0)
        AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.rename_title, clone.displayName))
            .setView(view)
            .setPositiveButton(R.string.rename_save) { _, _ -> saveName(a, clone, field.text?.toString(), done) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun confirmDelete(a: Activity, clone: Clone, done: (Boolean) -> Unit) {
        AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.delete_title, clone.displayName))
            .setMessage(R.string.delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                Engine.run({ Engine.delete(a.applicationContext, clone) }) { result ->
                    if (result.isSuccess) {
                        Shortcuts.remove(a, clone)
                        Toast.makeText(a, a.getString(R.string.deleted, clone.displayName), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(a, a.getString(R.string.delete_failed, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                    done(result.isSuccess)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun icon(a: Activity, pkg: String) =
        runCatching { a.packageManager.getApplicationIcon(pkg) }.getOrElse { a.getDrawable(R.mipmap.ic_launcher) }
}
