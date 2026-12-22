package com.velora.multiclone

import android.app.Activity
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.ErrorReport

/**
 * What can be done to one copy: «اجرا», «میانبر», «تغییر نام», «حذف». Shared by the main screen
 * (card, ⋮ menu) and the copy detail screen; same behaviour as 0.2.3's main screen.
 */
object CloneActions {
    fun launch(activity: Activity, clone: Clone) {
        Toast.makeText(activity, activity.getString(R.string.launching, clone.displayName), Toast.LENGTH_SHORT).show()
        Engine.run({ Engine.launch(activity.applicationContext, clone) }) { result ->
            if (activity.isFinishing || activity.isDestroyed) return@run
            val error = result.exceptionOrNull()
            if (error == null && result.getOrNull() == true) LaunchLog.record(activity, clone)
            if (error != null || result.getOrNull() != true) {
                EventStore.add(activity, AppEvent.Kind.ERROR, activity.getString(R.string.event_launch_failed, clone.displayName))
            }
            if (error != null) {
                ReportDialog.showError(
                    activity, activity.getString(R.string.error_title),
                    activity.getString(R.string.launch_error, ErrorReport.userMessage(error.message)),
                )
            } else if (result.getOrNull() != true) {
                ReportDialog.showError(activity, activity.getString(R.string.error_title), activity.getString(R.string.launch_failed))
            }
        }
    }

    fun addShortcut(activity: Activity, clone: Clone) {
        if (!Shortcuts.supported(activity)) {
            Toast.makeText(activity, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show(); return
        }
        val ok = Shortcuts.request(activity, clone)
        Toast.makeText(
            activity, if (ok) R.string.shortcut_requested else R.string.shortcut_failed, Toast.LENGTH_LONG
        ).show()
    }

    /** «تغییر نام». Empty = back to the default name. [done] gets the renamed copy (null = failed). */
    fun rename(activity: Activity, clone: Clone, done: (Clone?) -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_rename, null)
        val field = view.findViewById<TextInputEditText>(R.id.name)
        val layout = view.findViewById<TextInputLayout>(R.id.name_layout)
        val defaultName = CloneNaming.defaultLabel(clone.appLabel, clone.slot)
        layout.helperText = activity.getString(R.string.rename_hint, defaultName)
        layout.placeholderText = defaultName
        field.setText(clone.customName ?: "")
        field.setSelection(field.text?.length ?: 0)
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.rename_title, clone.displayName))
            .setView(view)
            .setPositiveButton(R.string.rename_save) { _, _ ->
                val input = field.text?.toString()
                val app = activity.applicationContext
                Engine.run({
                    val renamed = Engine.rename(clone, input)
                    Shortcuts.update(app, renamed)
                    renamed
                }) { result ->
                    result.onSuccess {
                        EventStore.add(app, AppEvent.Kind.RENAMED, app.getString(R.string.event_renamed, clone.displayName, it.displayName))
                        Toast.makeText(app, app.getString(R.string.renamed, it.displayName), Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(app, app.getString(R.string.rename_failed, it.message ?: ""), Toast.LENGTH_LONG).show()
                    }
                    done(result.getOrNull())
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    /** «حذف» with the 0.2.3 confirmation. [done] gets whether the copy was deleted. */
    fun confirmDelete(activity: Activity, clone: Clone, started: () -> Unit = {}, done: (Boolean) -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.delete_title, clone.displayName))
            .setMessage(R.string.delete_message)
            .setPositiveButton(R.string.delete) { _, _ -> started(); delete(activity, clone, done) }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun delete(activity: Activity, clone: Clone, done: (Boolean) -> Unit) {
        val app = activity.applicationContext
        Engine.run({ Engine.delete(app, clone) }) { result ->
            if (result.isSuccess) {
                Shortcuts.remove(app, clone)
                LaunchLog.forget(app, clone)
                EventStore.add(app, AppEvent.Kind.DELETED, app.getString(R.string.event_deleted, clone.displayName))
                Toast.makeText(app, app.getString(R.string.deleted, clone.displayName), Toast.LENGTH_SHORT).show()
            } else {
                EventStore.add(app, AppEvent.Kind.ERROR, app.getString(R.string.event_delete_failed, clone.displayName))
                Toast.makeText(app, app.getString(R.string.delete_failed, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
            }
            done(result.isSuccess)
        }
    }
}
