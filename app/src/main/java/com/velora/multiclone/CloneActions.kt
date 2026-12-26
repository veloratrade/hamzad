package com.velora.multiclone

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.AppEvent
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneIdentity
import com.velora.multiclone.core.CloneNaming
import com.velora.multiclone.core.ErrorReport

/**
 * What can be done to one copy: «اجرا», «میانبر», «تغییر نام», «حذف». Shared by the main screen
 * (card, ⋮ menu) and the copy detail screen; same behaviour as 0.2.3's main screen.
 */
object CloneActions {
    fun launch(activity: Activity, clone: Clone) {
        // 0.2.15: one-time «اجرای بدون توقف» question on the user's first «اجرا» (StabilityPrompt).
        StabilityPrompt.beforeLaunch(activity, clone) { launchNow(activity, clone) }
    }

    private fun launchNow(activity: Activity, clone: Clone) {
        Toast.makeText(activity, activity.getString(R.string.launching, clone.displayName), Toast.LENGTH_SHORT).show()
        // 0.2.21 (phone report 2026-12-24): «اجرای نسخه‌ها» is started now, while Hamzad is in
        // front; started only after a slow launch, Android refused it (background start).
        EngineKeepService.start(activity.applicationContext)
        // 0.2.22 (case D): a copy whose phone app was just reinstalled/updated can take a few
        // seconds while the engine reloads it; keep the «در حال باز کردن» toast up meanwhile
        // instead of an error.
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val again = Runnable {
            if (!done.get() && !activity.isFinishing && !activity.isDestroyed) {
                Toast.makeText(activity, activity.getString(R.string.launching, clone.displayName), Toast.LENGTH_LONG).show()
            }
        }
        main.postDelayed(again, 1800)
        Engine.run({ Engine.launch(activity.applicationContext, clone, source = "card") }) { result ->
            done.set(true)
            main.removeCallbacks(again)
            if (activity.isFinishing || activity.isDestroyed) return@run
            val error = result.exceptionOrNull()
            if (error == null && result.getOrNull() == true) Shortcuts.onLaunched(activity, clone)
            if (error != null || result.getOrNull() != true) {
                EventStore.add(activity, AppEvent.Kind.ERROR, activity.getString(R.string.event_launch_failed, clone.displayName))
                // 0.2.20: reported automatically (non-fatal); first line = the signature
                NonFatal.report(activity, com.velora.multiclone.core.ProblemReports.Event.LAUNCH_FAILED,
                    (if (error != null) "copy launch threw ${error.javaClass.name}" else "copy launch returned false") +
                        "\napp=${clone.packageName} slot=${clone.slot} sdk=${android.os.Build.VERSION.SDK_INT}" +
                        (error?.let { "\n" + CrashLog.stack(it) } ?: ""))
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
                        // 0.2.21: backups are automatic; one a few minutes after a change
                        com.velora.multiclone.backup.BackupWorker.afterChange(app, com.velora.multiclone.core.backup.AutoSync.Change.RENAMED, 1)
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

    /**
     * «رنگ نسخه» (clone identity): the palette as round swatches; the copy's color is ringed.
     * Saves to the presentation store only and refreshes its shortcut icon. [done] after a pick.
     */
    fun pickColor(activity: Activity, clone: Clone, done: () -> Unit) {
        val names = activity.resources.getStringArray(R.array.clone_color_names)
        val current = CloneLook.color(clone)
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val grid = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        var dialog: AlertDialog? = null
        CloneIdentity.PALETTE.chunked(4).forEachIndexed { r, rowColors ->
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowColors.forEachIndexed { i, color ->
                val idx = r * 4 + i
                val name = names.getOrElse(idx) { "" }
                val selected = color == current
                val swatch = View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                        if (selected) setStroke(dp(3), Color.WHITE) else setStroke(dp(1), Color.argb(102, 255, 255, 255))
                    }
                    contentDescription = if (selected) activity.getString(R.string.color_selected, name) else name
                    isClickable = true; isFocusable = true
                    setOnClickListener {
                        dialog?.dismiss()
                        if (color == current) return@setOnClickListener
                        val app = activity.applicationContext
                        if (CloneLook.setColor(clone, color)) {
                            Thread({ Shortcuts.update(app, clone) }, "hamzad-shortcut-color").start()
                            Toast.makeText(app, app.getString(R.string.color_saved, clone.displayName), Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(app, R.string.color_failed, Toast.LENGTH_LONG).show()
                        }
                        done()
                    }
                }
                row.addView(swatch, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        val shown = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.color_title, clone.displayName))
            .setView(grid)
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog = shown
        shown.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    /**
     * «سنجاق» / «برداشتن سنجاق»: pinned copies come first on the home list and in the dynamic
     * shortcuts. Presentation store only. [done] gets whether the copy is pinned now.
     */
    fun togglePin(activity: Activity, clone: Clone, done: (Boolean) -> Unit) {
        val app = activity.applicationContext
        val pin = !CloneLook.isPinned(clone)
        if (CloneLook.setPinned(clone, pin)) {
            // 0.2.23: on a grid the user arranged, a newly pinned copy moves to the front (after earlier pins)
            if (pin) HomeLayoutStore.update(app) { l ->
                com.velora.multiclone.core.HomeLayouts.bringToFront(l, emptyList(), CloneIdentity.key(clone.packageName, clone.slot)) { it in CloneLook.pins() }
            }
            Toast.makeText(app, app.getString(if (pin) R.string.pin_done else R.string.unpin_done, clone.displayName), Toast.LENGTH_SHORT).show()
            Shortcuts.refreshDynamicAsync(app)
        } else {
            Toast.makeText(app, R.string.pin_failed, Toast.LENGTH_LONG).show()
        }
        done(CloneLook.isPinned(clone))
    }

    /** «حذف» with the 0.2.3 confirmation. [done] gets whether the copy was deleted. */
    /**
     * 0.2.13 «مورد علاقه» / «حذف از مورد علاقه»: stars the copy's app (every copy of it). Favorite
     * copies come right after the pinned ones; the app is listed under «مورد علاقه» in the picker.
     */
    fun toggleFavorite(activity: Activity, clone: Clone, done: (Boolean) -> Unit) {
        val app = activity.applicationContext
        val on = FavoriteStore.toggle(app, clone.packageName)
        Toast.makeText(app, app.getString(if (on) R.string.favorite_done else R.string.unfavorite_done, clone.displayName), Toast.LENGTH_SHORT).show()
        done(on)
    }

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
                com.velora.multiclone.backup.BackupWorker.afterChange(app, com.velora.multiclone.core.backup.AutoSync.Change.DELETED, 1)
                Toast.makeText(app, app.getString(R.string.deleted, clone.displayName), Toast.LENGTH_SHORT).show()
            } else {
                EventStore.add(app, AppEvent.Kind.ERROR, app.getString(R.string.event_delete_failed, clone.displayName))
                result.exceptionOrNull()?.let { e ->
                    NonFatal.report(app, com.velora.multiclone.core.ProblemReports.Event.DELETE_FAILED,
                        "copy delete threw ${e.javaClass.name}\napp=${clone.packageName} slot=${clone.slot}\n" + CrashLog.stack(e))
                }
                Toast.makeText(app, app.getString(R.string.delete_failed, result.exceptionOrNull()?.message ?: ""), Toast.LENGTH_LONG).show()
            }
            done(result.isSuccess)
        }
    }
}
