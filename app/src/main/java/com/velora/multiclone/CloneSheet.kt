package com.velora.multiclone

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.imageview.ShapeableImageView
import com.velora.multiclone.core.PersianDigits
import com.velora.multiclone.core.StorageSize

/**
 * 0.2.14 ⋮ of a home card (owner: mockup D). Replaces the 0.2.8 dropdown that was clipped near the
 * bottom of the screen. A modal bottom sheet, edge to edge, 24dp top corners with a gold hairline
 * and a shadow, drag handle; the body scrolls, so it works on small screens and with large text.
 *  • header: the app's real icon with the copy's number, the copy's name, «در حال اجرا» / «آماده»,
 *    ☆ (star the app; animated);
 *  • «اجرا» (gold) / «توقف» (enabled while the copy runs);
 *  • «سنجاق» (pin order, as before), «مورد علاقه» / «حذف از مورد علاقه», «تغییر نام», «میانبر»;
 *  • «مشخصات»: state, copy number, the app's version, the copy's data size (computed off the
 *    main thread) — only what can be read reliably (no created date);
 *  • «حذف کپی» (red, with the same confirmation as before).
 * [changed] runs after anything that changes the home list; [busy] when a delete starts.
 */
class CloneSheet(
    private val activity: Activity,
    private val info: CloneInfo,
    private val changed: () -> Unit,
    private val busy: () -> Unit,
    /** 0.2.23 «مدیریت کلون‌ها»: the folder rows; null = hidden (only the home grid and folders show them). */
    private val organize: Organize? = null,
) {
    /** 0.2.23: what the folder rows do; [inFolder] shows «خارج کردن از پوشه». Each runs after the sheet closed. */
    class Organize(val inFolder: Boolean, val newFolder: () -> Unit, val moveToFolder: () -> Unit, val moveOut: () -> Unit)

    private val clone = info.clone
    private var running = info.running
    private val dialog = BottomSheetDialog(activity, R.style.HzSheetDialog)
    private val root: View = activity.layoutInflater.inflate(R.layout.sheet_clone, null)

    fun show() {
        last = this
        dialog.setContentView(root)
        root.background = SheetBackgroundDrawable()
        bindHeader()
        bindActions()
        bindDetails()
        // the body scrolls above the navigation bar (edge-to-edge)
        val body = root.findViewById<View>(R.id.sheet_body)
        val bottom = body.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
            body.updatePadding(bottom = bottom + nav.bottom)
            root.updatePadding(left = nav.left, right = nav.right)
            insets
        }
        dialog.setOnShowListener {
            dialog.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val sheet = dialog.findViewById<ViewGroup>(com.google.android.material.R.id.design_bottom_sheet) ?: return@setOnShowListener
            sheet.setBackgroundColor(Color.TRANSPARENT)
            // shadow follows the rounded top
            root.outlineProvider = HzUi.roundedOutline(24f, topOnly = true)
            root.clipToOutline = true
            sheet.outlineProvider = HzUi.roundedOutline(24f, topOnly = true)
            sheet.elevation = HzGold.dp(16f)
            val behavior = BottomSheetBehavior.from(sheet)
            behavior.skipCollapsed = true
            behavior.isFitToContents = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.show()
    }

    private fun bindHeader() {
        root.findViewById<ShapeableImageView>(R.id.sheet_icon).setImageDrawable(
            CloneLook.badgedIcon(activity, clone, 56) ?: activity.getDrawable(R.mipmap.ic_launcher)
        )
        root.findViewById<TextView>(R.id.sheet_name).text = clone.displayName
        bindStatus()
        bindStar(animate = false)
        root.findViewById<ImageButton>(R.id.sheet_star).setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            CloneActions.toggleFavorite(activity, clone) { bindStar(animate = true); bindFavRow(); changed() }
        }
    }

    private fun bindStatus() {
        val text = activity.getString(if (running) R.string.status_running else R.string.sheet_ready)
        root.findViewById<TextView>(R.id.sheet_status).apply {
            this.text = text
            setTextColor(if (running) HzGold.GREEN else activity.getColor(R.color.hz_text_secondary))
        }
        root.findViewById<View>(R.id.sheet_status_dot).background.mutate().setTint(if (running) HzGold.GREEN else HzGold.MID)
        root.findViewById<TextView>(R.id.sheet_spec_status).text = text
        root.findViewById<MaterialButton>(R.id.sheet_stop).apply {
            isEnabled = running
            alpha = if (running) 1f else 0.45f
        }
    }

    private fun bindStar(animate: Boolean) {
        val fav = FavoriteStore.isFavorite(clone.packageName, activity)
        root.findViewById<ImageButton>(R.id.sheet_star).apply {
            setImageResource(if (fav) R.drawable.hz_ic_star else R.drawable.hz_ic_star_outline)
            imageTintList = if (fav) null else ColorStateList.valueOf(activity.getColor(R.color.hz_gold_dim))
            contentDescription = activity.getString(if (fav) R.string.favorite_remove else R.string.sheet_star_add)
            if (animate) {
                scaleX = 0.5f; scaleY = 0.5f
                animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(320).start()
            }
        }
    }

    private fun bindFavRow() {
        val fav = FavoriteStore.isFavorite(clone.packageName, activity)
        root.findViewById<TextView>(R.id.sheet_fav_title).setText(if (fav) R.string.favorite_remove else R.string.favorite_add)
    }

    private fun bindPinRow() {
        val pinned = CloneLook.isPinned(clone)
        root.findViewById<TextView>(R.id.sheet_pin_title).setText(if (pinned) R.string.unpin else R.string.pin)
        root.findViewById<TextView>(R.id.sheet_pin_sub).setText(if (pinned) R.string.sheet_pinned_sub else R.string.sheet_pin_sub)
    }

    private fun bindActions() {
        for (id in intArrayOf(R.id.sheet_pin_box, R.id.sheet_fav_box, R.id.sheet_rename_box, R.id.sheet_shortcut_box)) {
            root.findViewById<View>(id).background = HzUi.iconBox()
        }
        bindPinRow()
        bindFavRow()
        root.findViewById<View>(R.id.sheet_run).setOnClickListener {
            dialog.dismiss(); CloneActions.launch(activity, clone)
        }
        root.findViewById<View>(R.id.sheet_stop).setOnClickListener { stop() }
        root.findViewById<View>(R.id.sheet_pin).setOnClickListener {
            CloneActions.togglePin(activity, clone) { bindPinRow(); changed() }
        }
        root.findViewById<View>(R.id.sheet_fav).setOnClickListener {
            CloneActions.toggleFavorite(activity, clone) { bindFavRow(); bindStar(animate = true); changed() }
        }
        root.findViewById<View>(R.id.sheet_rename).setOnClickListener {
            dialog.dismiss(); CloneActions.rename(activity, clone) { changed() }
        }
        root.findViewById<View>(R.id.sheet_shortcut).setOnClickListener {
            dialog.dismiss(); CloneActions.addShortcut(activity, clone)
        }
        root.findViewById<View>(R.id.sheet_delete).setOnClickListener {
            dialog.dismiss(); CloneActions.confirmDelete(activity, clone, started = busy) { changed() }
        }
        bindFolderRows()
    }

    private fun bindFolderRows() {
        val o = organize ?: return
        root.findViewById<View>(R.id.sheet_folder_rows).visibility = View.VISIBLE
        for (id in intArrayOf(R.id.sheet_newfolder_box, R.id.sheet_movefolder_box, R.id.sheet_outfolder_box)) {
            root.findViewById<View>(id).background = HzUi.iconBox()
        }
        val out = root.findViewById<View>(R.id.sheet_outfolder)
        val rows = out.parent as ViewGroup
        val line = rows.getChildAt(rows.indexOfChild(out) - 1)
        out.visibility = if (o.inFolder) View.VISIBLE else View.GONE
        line.visibility = out.visibility
        root.findViewById<View>(R.id.sheet_newfolder).setOnClickListener { dialog.dismiss(); o.newFolder() }
        root.findViewById<View>(R.id.sheet_movefolder).setOnClickListener { dialog.dismiss(); o.moveToFolder() }
        out.setOnClickListener { dialog.dismiss(); o.moveOut() }
    }

    /** Debug (emulator smoke): the sheet's root, to press its rows like a finger would. */
    fun rootView(): View = root

    companion object {
        /** Debug (emulator smoke, 0.2.23): the sheet shown last. */
        @Volatile var last: CloneSheet? = null
    }

    private fun stop() {
        val app = activity.applicationContext
        root.findViewById<View>(R.id.sheet_stop).isEnabled = false
        Engine.run({ Engine.stop(clone) }) { result ->
            if (result.isSuccess) {
                running = false
                Toast.makeText(app, app.getString(R.string.sheet_stopped, clone.displayName), Toast.LENGTH_SHORT).show()
                changed()
            } else {
                Toast.makeText(app, app.getString(R.string.sheet_stop_failed, clone.displayName), Toast.LENGTH_LONG).show()
            }
            if (dialog.isShowing) bindStatus()
        }
    }

    private fun bindDetails() {
        root.findViewById<TextView>(R.id.sheet_spec_number).text = PersianDigits.toPersian(clone.number)
        val version = runCatching { activity.packageManager.getPackageInfo(clone.packageName, 0).versionName }.getOrNull()
        root.findViewById<TextView>(R.id.sheet_spec_version).apply {
            text = if (version.isNullOrBlank()) activity.getString(R.string.sheet_unknown) else PersianDigits.toPersian(version)
            // version strings are Latin-ordered (11.4.2): keep them left-to-right inside the RTL row
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val size = root.findViewById<TextView>(R.id.sheet_spec_size)
        size.setText(R.string.sheet_calculating)
        Thread({
            val bytes = CloneStatus.storageBytes(clone)
            size.post {
                if (!dialog.isShowing && !root.isAttachedToWindow) return@post
                size.text = if (bytes == null) activity.getString(R.string.sheet_unknown) else StorageSize.format(bytes)
            }
        }, "hamzad-sheet-size").start()
    }
}
