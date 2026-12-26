package com.velora.multiclone

import android.app.Activity
import android.graphics.Color
import android.text.InputFilter
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.velora.multiclone.core.HomeFolder
import com.velora.multiclone.core.HomeItem
import com.velora.multiclone.core.HomeLayout
import com.velora.multiclone.core.HomeLayouts
import com.velora.multiclone.core.PersianDigits
import kotlin.math.abs

/**
 * 0.2.23 «مدیریت کلون‌ها» (owner 2026-12-26): the home grid with the user's own order and folders.
 * Cells are copies (the same card as before, [CloneCardAdapter]) and folders ([R.layout.item_folder_card]).
 * Long-press + drag moves a cell anywhere ([HomeDrag]); a copy held over the middle of another copy
 * makes a folder, over a folder goes into it; long-press without a drag opens the sheet as before.
 * Order and folders are stored by [HomeLayoutStore]; rules in [HomeLayouts] (clonecore).
 */
class HomeGridAdapter(
    private val activity: Activity,
    /** Reloads the home list (after a rename, delete, …). */
    val changed: () -> Unit,
    busy: () -> Unit = {},
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Cell {
        abstract val id: String

        data class Copy(val info: CloneInfo) : Cell() {
            override val id: String get() = HomeLayoutStore.key(info)
        }

        data class Folder(val folder: HomeFolder, val infos: List<CloneInfo>) : Cell() {
            override val id: String get() = HomeLayouts.folderRef(folder.id)
        }
    }

    private var cells: MutableList<Cell> = ArrayList()
    /** The copies listed now, in the default order (pins, favorites, the rest). */
    var infos: List<CloneInfo> = emptyList()
        private set
    val live: List<String> get() = infos.map { HomeLayoutStore.key(it) }
    private var dragging = false
    private var pending: List<CloneInfo>? = null
    val organizer = HomeOrganizer(activity, this)
    val cards = CloneCardAdapter(activity, changed, busy, organize = { organizer.sheetActions(it) }, menuOnLongPress = false)

    fun submit(list: List<CloneInfo>) {
        if (dragging) { pending = list; return } // a list that lands mid-drag waits for the drop
        infos = list
        rebuild()
    }

    /** Draws the grid again from the stored layout (after any change to it). */
    fun rebuild() {
        val byKey = infos.associateBy { HomeLayoutStore.key(it) }
        // no copies listed (empty, or the list could not be read): no folders either
        val items = if (infos.isEmpty()) emptyList() else HomeLayouts.resolve(HomeLayoutStore.get(activity), live)
        cells = items.mapNotNullTo(ArrayList<Cell>()) { item ->
            when (item) {
                is HomeItem.Copy -> byKey[item.key]?.let { Cell.Copy(it) }
                is HomeItem.Folder -> Cell.Folder(item.folder, item.members.mapNotNull { byKey[it] })
            }
        }
        notifyDataSetChanged()
        organizer.refreshOpenFolder()
    }

    fun ids(): List<String> = cells.map { it.id }
    fun cell(pos: Int): Cell? = cells.getOrNull(pos)
    fun info(key: String): CloneInfo? = infos.firstOrNull { HomeLayoutStore.key(it) == key }

    fun startDrag() { dragging = true }

    fun move(from: Int, to: Int) {
        if (from == to || from !in cells.indices || to !in cells.indices) return
        cells.add(to, cells.removeAt(from))
        notifyItemMoved(from, to)
    }

    /** Only a copy can go into a folder or make one (a folder is never put into another). */
    fun canDrop(from: Int, onto: Int): Boolean = from != onto && cell(from) is Cell.Copy && cell(onto) != null

    /**
     * The finger was lifted. [moved]: cells changed places (order saved); [mergeInto]: dropped
     * on the middle of that cell; neither: it was a long-press, open the sheet / the folder.
     */
    fun finishDrag(pos: Int, moved: Boolean, mergeInto: Int?) {
        val dragged = cell(pos)
        val target = mergeInto?.let { cell(it) }
        dragging = false
        if (moved) {
            val order = ids()
            HomeLayoutStore.update(activity) { HomeLayouts.reorder(it, live, order) }
            Log.i(TAG, "drag: order saved ${order.joinToString(",")}")
        }
        if (dragged is Cell.Copy && target != null && target.id != dragged.id) {
            organizer.drop(dragged, target)
        } else if (!moved && dragged != null) {
            when (dragged) {
                is Cell.Copy -> cards.showMenu(dragged.info)
                is Cell.Folder -> organizer.openFolder(dragged.folder.id)
            }
        }
        val p = pending; pending = null
        if (p != null) infos = p
        rebuild()
    }

    override fun getItemCount() = cells.size
    override fun getItemViewType(position: Int) = if (cells[position] is Cell.Folder) TYPE_FOLDER else TYPE_COPY

    inner class FolderHolder(v: View) : RecyclerView.ViewHolder(v) {
        val icons: List<ImageView> = listOf(R.id.folder_icon_1, R.id.folder_icon_2, R.id.folder_icon_3, R.id.folder_icon_4).map { v.findViewById(it) }
        val emptyIcon: ImageView = v.findViewById(R.id.folder_empty_icon)
        val title: TextView = v.findViewById(R.id.folder_title)
        val sub: TextView = v.findViewById(R.id.folder_sub)
        val open: View = v.findViewById(R.id.folder_open)
        init {
            v.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1.2f)
            v.findViewById<View>(R.id.folder_icons).background = HzUi.iconBox()
            open.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1f, fillTop = Color.argb(200, 26, 22, 16), fillBottom = Color.argb(200, 14, 12, 9), edgeAlpha = 170)
            HzGold.goldText(title)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == TYPE_FOLDER) FolderHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_folder_card, parent, false))
        else cards.onCreateViewHolder(parent, viewType)

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val c = cells[position]) {
            is Cell.Copy -> cards.bindInfo(holder as CloneCardAdapter.Holder, c.info)
            is Cell.Folder -> bindFolder(holder as FolderHolder, c)
        }
    }

    private fun bindFolder(h: FolderHolder, c: Cell.Folder) {
        h.title.text = c.folder.name
        h.sub.text = activity.getString(R.string.folder_count, PersianDigits.toPersian(c.infos.size))
        h.emptyIcon.visibility = if (c.infos.isEmpty()) View.VISIBLE else View.GONE
        h.icons.forEachIndexed { i, iv ->
            val info = c.infos.getOrNull(i)
            if (info == null) { iv.setImageDrawable(null); iv.visibility = if (c.infos.isEmpty()) View.GONE else View.INVISIBLE }
            else { iv.visibility = View.VISIBLE; iv.setImageDrawable(CloneLook.badgedIcon(activity, info.clone, 24)) }
        }
        h.itemView.contentDescription = activity.getString(R.string.folder_open, c.folder.name)
        val open = View.OnClickListener { organizer.openFolder(c.folder.id) }
        h.itemView.setOnClickListener(open)
        h.open.setOnClickListener(open)
        // long-press is the drag ([HomeDrag]); consumed so no click follows it
        h.itemView.setOnLongClickListener { true }
    }

    companion object {
        const val TYPE_COPY = 0
        const val TYPE_FOLDER = 1
        const val TAG = "HamzadHome"
    }
}

/**
 * Long-press + drag on the home grid (ItemTouchHelper, every direction; RecyclerView mirrors the
 * grid for RTL, so «before» is to the right). The dragged card's centre held over the middle of
 * another card ([inMiddle]) marks it for a drop (folder) instead of swapping places. The home screen
 * scrolls while a card is dragged near its top or bottom edge.
 */
class HomeDrag(
    private val grid: HomeGridAdapter,
    private val scroll: NestedScrollView?,
) : ItemTouchHelper.Callback() {
    private var dragged: RecyclerView.ViewHolder? = null
    private var moved = false
    private var mergeTarget: RecyclerView.ViewHolder? = null

    private var rv: RecyclerView? = null

    fun attach(list: RecyclerView): ItemTouchHelper { rv = list; return ItemTouchHelper(this).also { it.attachToRecyclerView(list) } }

    override fun isLongPressDragEnabled() = true
    override fun isItemViewSwipeEnabled() = false

    override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
        makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0)

    override fun canDropOver(rv: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean =
        !(grid.canDrop(current.bindingAdapterPosition, target.bindingAdapterPosition) && inMiddle(current, target.itemView))

    override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
        val from = vh.bindingAdapterPosition; val to = target.bindingAdapterPosition
        if (from < 0 || to < 0) return false
        setMerge(null)
        grid.move(from, to)
        moved = true
        return true
    }

    override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

    override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
        super.onSelectedChanged(vh, actionState)
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
            dragged = vh; moved = false
            grid.startDrag()
            vh.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            vh.itemView.animate().scaleX(1.05f).scaleY(1.05f).alpha(0.92f).setDuration(120).start()
        } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) {
            // lifted: the card is still where the finger left it (the return animation starts next frame)
            val d = dragged; val list = rv
            if (d != null && list != null && mergeTarget == null) setMerge(findMerge(list, d))
        }
    }

    private fun findMerge(list: RecyclerView, vh: RecyclerView.ViewHolder): RecyclerView.ViewHolder? {
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            if (child === vh.itemView) continue
            val t = list.getChildViewHolder(child) ?: continue
            if (grid.canDrop(vh.bindingAdapterPosition, t.bindingAdapterPosition) && inMiddle(vh, child)) return t
        }
        return null
    }

    override fun onChildDraw(c: android.graphics.Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean) {
        super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
        if (actionState != ItemTouchHelper.ACTION_STATE_DRAG || !isCurrentlyActive) return
        setMerge(findMerge(rv, vh))
        autoScroll(vh.itemView)
    }

    override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
        super.clearView(rv, vh)
        vh.itemView.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120).start()
        val target = mergeTarget?.bindingAdapterPosition?.takeIf { it >= 0 }
        setMerge(null)
        val pos = (dragged ?: vh).bindingAdapterPosition
        dragged = null
        val m = moved; moved = false
        if (pos >= 0) grid.finishDrag(pos, m, target) else grid.finishDrag(-1, m, null)
    }

    private fun setMerge(t: RecyclerView.ViewHolder?) {
        if (t === mergeTarget) return
        mergeTarget?.itemView?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(100)?.start()
        mergeTarget = t
        t?.itemView?.animate()?.scaleX(1.08f)?.scaleY(1.08f)?.setDuration(100)?.start()
    }

    /** The dragged card's centre is within the middle of [target] (not just overlapping it). */
    private fun inMiddle(cur: RecyclerView.ViewHolder, target: View): Boolean {
        val v = cur.itemView
        val cx = v.left + v.translationX + v.width / 2f
        val cy = v.top + v.translationY + v.height / 2f
        val tx = target.left + target.width / 2f
        val ty = target.top + target.height / 2f
        return abs(cx - tx) < target.width * 0.22f && abs(cy - ty) < target.height * 0.30f
    }

    private fun autoScroll(v: View) {
        val s = scroll ?: return
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        val sl = IntArray(2); s.getLocationOnScreen(sl)
        val top = loc[1] - sl[1]
        val bottom = top + v.height
        val step = HzGold.dp(12f).toInt()
        when {
            bottom > s.height - HzGold.dp(110f) -> s.scrollBy(0, step) // above the bottom navigation
            top < HzGold.dp(60f) -> s.scrollBy(0, -step)
        }
    }
}

/** The folder actions of the home grid: sheet rows, the drop, the open folder and its buttons. */
class HomeOrganizer(private val activity: Activity, private val grid: HomeGridAdapter) {
    private var open: FolderSheet? = null

    private fun layout(): HomeLayout = HomeLayoutStore.get(activity)
    private fun update(change: (HomeLayout) -> HomeLayout): HomeLayout = HomeLayoutStore.update(activity, change)
    private fun toast(text: String) = Toast.makeText(activity.applicationContext, text, Toast.LENGTH_SHORT).show()

    fun sheetActions(info: CloneInfo): CloneSheet.Organize {
        val key = HomeLayoutStore.key(info)
        return CloneSheet.Organize(
            inFolder = HomeLayouts.folderOf(layout(), key) != null,
            newFolder = { newFolder(info) },
            moveToFolder = { chooseFolder(info) },
            moveOut = { moveOut(info) },
        )
    }

    /** A copy dropped on another copy (new folder) or on a folder (into it). */
    fun drop(dragged: HomeGridAdapter.Cell.Copy, target: HomeGridAdapter.Cell) {
        var folderId: String? = null
        val after = update { l ->
            val (n, id) = HomeLayouts.drop(l, grid.live, dragged.id, target.id)
            folderId = id
            n
        }
        val f = folderId?.let { after.folder(it) } ?: return
        Log.i(HomeGridAdapter.TAG, "drop: ${dragged.id} -> ${target.id} folder=${f.id} members=${f.members.joinToString(",")}")
        toast(if (target is HomeGridAdapter.Cell.Folder) activity.getString(R.string.folder_moved, dragged.info.clone.displayName, f.name)
            else activity.getString(R.string.folder_created, f.name))
    }

    /** «پوشهٔ جدید»: asks a name (the next «پوشهٔ n» filled in), then a folder with this copy. */
    fun newFolder(info: CloneInfo) {
        askName(activity.getString(R.string.folder_name_title), HomeLayouts.nextFolderName(layout()), R.string.folder_create) { name ->
            var made: String? = null
            val after = update { l -> HomeLayouts.newFolder(l, grid.live, HomeLayoutStore.key(info), name).also { made = it.second }.first }
            made?.let { after.folder(it) }?.let {
                toast(activity.getString(R.string.folder_created, it.name))
                Log.i(HomeGridAdapter.TAG, "newFolder: ${it.id} '${it.name}' members=${it.members.joinToString(",")}")
            }
            grid.rebuild()
        }
    }

    /** «انتقال به پوشه»: the folders (not the one it is in) and «+ پوشهٔ جدید». */
    fun chooseFolder(info: CloneInfo) {
        val key = HomeLayoutStore.key(info)
        val l = layout()
        val current = HomeLayouts.folderOf(l, key)
        val folders = l.folders.filter { it.id != current }
        val names = (folders.map { it.name } + activity.getString(R.string.folder_choose_new)).toTypedArray()
        val d = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.folder_choose_title, info.clone.displayName))
            .setItems(names) { _, which ->
                val f = folders.getOrNull(which)
                if (f == null) { newFolder(info); return@setItems }
                update { HomeLayouts.moveToFolder(it, grid.live, key, f.id) }
                Log.i(HomeGridAdapter.TAG, "moveToFolder: $key -> ${f.id}")
                toast(activity.getString(R.string.folder_moved, info.clone.displayName, f.name))
                grid.rebuild()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        d.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        lastDialog = d
    }

    fun moveOut(info: CloneInfo) {
        val key = HomeLayoutStore.key(info)
        update { HomeLayouts.moveOut(it, grid.live, key) }
        Log.i(HomeGridAdapter.TAG, "moveOut: $key")
        toast(activity.getString(R.string.folder_moved_out, info.clone.displayName))
        grid.rebuild()
    }

    fun openFolder(id: String) {
        if (layout().folder(id) == null) return
        open?.dismiss()
        open = FolderSheet(activity, grid, this, id).also { it.show() }
    }

    /** Debug (emulator smoke): the folder open now. */
    fun openSheet(): FolderSheet? = open

    fun refreshOpenFolder() {
        open?.let { if (it.isShowing()) it.bind() else open = null }
    }

    fun renameFolder(id: String) {
        val f = layout().folder(id) ?: return
        askName(activity.getString(R.string.folder_rename_title, f.name), f.name, R.string.rename_save) { name ->
            val after = update { HomeLayouts.rename(it, id, name) }
            after.folder(id)?.let { toast(activity.getString(R.string.folder_renamed, it.name)) }
            grid.rebuild()
        }
    }

    /** «حذف پوشه»: confirmed; the folder's copies go back to the grid (nothing of them is deleted). */
    fun deleteFolder(id: String, done: () -> Unit = {}) {
        val f = layout().folder(id) ?: return
        val d = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.folder_delete_title, f.name))
            .setMessage(if (f.members.isEmpty()) R.string.folder_delete_empty_message else R.string.folder_delete_message)
            .setPositiveButton(R.string.folder_delete) { _, _ ->
                update { HomeLayouts.deleteFolder(it, grid.live, id) }
                Log.i(HomeGridAdapter.TAG, "deleteFolder: $id members=${f.members.joinToString(",")}")
                toast(activity.getString(R.string.folder_deleted, f.name))
                done()
                grid.rebuild()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        d.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        lastDialog = d
    }

    private fun askName(title: String, prefill: String, positive: Int, done: (String?) -> Unit) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_rename, null)
        val field = view.findViewById<TextInputEditText>(R.id.name)
        val box = view.findViewById<TextInputLayout>(R.id.name_layout)
        box.helperText = activity.getString(R.string.folder_name_hint)
        box.placeholderText = prefill
        field.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(HomeLayouts.NAME_MAX))
        field.setText(prefill)
        field.setSelection(field.text?.length ?: 0)
        val d = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(positive) { _, _ -> done(HomeLayouts.cleanName(field.text?.toString()) ?: prefill) }
            .setNegativeButton(R.string.cancel, null)
            .show()
        d.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        lastDialog = d
    }

    companion object {
        /** Debug (emulator smoke): the last dialog shown, to press its buttons like a finger would. */
        @Volatile var lastDialog: AlertDialog? = null
    }
}

/** An open folder: its name, «تغییر نام» / «حذف پوشه», and its copies as home cards. */
class FolderSheet(
    private val activity: Activity,
    private val grid: HomeGridAdapter,
    private val organizer: HomeOrganizer,
    val folderId: String,
) {
    private val dialog = BottomSheetDialog(activity, R.style.HzSheetDialog)
    private val root: View = activity.layoutInflater.inflate(R.layout.sheet_folder, null)
    private val cards = CloneCardAdapter(activity, changed = grid.changed, organize = { organizer.sheetActions(it) })

    fun isShowing() = dialog.isShowing
    fun dismiss() = dialog.dismiss()
    fun rootView(): View = root

    fun show() {
        dialog.setContentView(root)
        root.background = SheetBackgroundDrawable()
        root.findViewById<View>(R.id.folder_icon_box).background = HzUi.iconBox()
        HzGold.goldText(root.findViewById(R.id.folder_name))
        val list = root.findViewById<RecyclerView>(R.id.folder_list)
        list.layoutManager = GridLayoutManager(activity, 2)
        list.adapter = cards
        root.findViewById<View>(R.id.folder_rename).setOnClickListener { organizer.renameFolder(folderId) }
        root.findViewById<View>(R.id.folder_delete).setOnClickListener { organizer.deleteFolder(folderId) { dialog.dismiss() } }
        val body = root.findViewById<View>(R.id.folder_body)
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
            root.outlineProvider = HzUi.roundedOutline(24f, topOnly = true)
            root.clipToOutline = true
            sheet.outlineProvider = HzUi.roundedOutline(24f, topOnly = true)
            sheet.elevation = HzGold.dp(16f)
            val behavior = BottomSheetBehavior.from(sheet)
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        bind()
        dialog.show()
        Log.i(HomeGridAdapter.TAG, "folder open: $folderId")
    }

    /** Fills it from the stored layout and the copies listed now; closes when the folder is gone. */
    fun bind() {
        val f = HomeLayoutStore.get(activity).folder(folderId)
        if (f == null) { if (dialog.isShowing) dialog.dismiss(); return }
        val byKey = grid.infos.associateBy { HomeLayoutStore.key(it) }
        val members = f.members.mapNotNull { byKey[it] }
        root.findViewById<TextView>(R.id.folder_name).text = f.name
        root.findViewById<TextView>(R.id.folder_count).text = activity.getString(R.string.folder_count, PersianDigits.toPersian(members.size))
        root.findViewById<View>(R.id.folder_empty).visibility = if (members.isEmpty()) View.VISIBLE else View.GONE
        cards.submitInOrder(members) // folder order, as arranged
    }
}
