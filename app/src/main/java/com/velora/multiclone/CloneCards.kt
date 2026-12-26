package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.velora.multiclone.core.Clone

/**
 * The copy cards of the 0.2.8 home grid and of «کلون‌های من» (same card): tap = copy detail,
 * «مدیریت» = copy detail, «اجرا» = launch, ⋮ and long-press = the copy sheet (0.2.14, [CloneSheet]:
 * اجرا / توقف, «سنجاق», «مورد علاقه», «تغییر نام», «میانبر», مشخصات, «حذف کپی»). [changed] runs after a rename or delete; [busy] when a delete starts.
 */
class CloneCardAdapter(
    private val activity: Activity,
    private val changed: () -> Unit,
    private val busy: () -> Unit = {},
    /** 0.2.23: the folder rows of the copy sheet (home grid and folders only). */
    private val organize: ((CloneInfo) -> CloneSheet.Organize?)? = null,
    /**
     * 0.2.23: on the home grid a long-press starts a drag ([HomeDrag]); the sheet opens when the
     * finger is lifted without moving. Elsewhere (default) long-press opens the sheet at once.
     */
    private val menuOnLongPress: Boolean = true,
) : RecyclerView.Adapter<CloneCardAdapter.Holder>() {
    private var items: List<CloneInfo> = emptyList()

    fun submit(newItems: List<CloneInfo>) {
        // «سنجاق»: pinned copies first, in pin order
        items = CloneLook.ordered(newItems)
        notifyDataSetChanged()
    }

    inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val pin: View = v.findViewById(R.id.pin)
        val fav: View = v.findViewById(R.id.fav)
        val more: View = v.findViewById(R.id.more)
        val statusText: TextView = v.findViewById(R.id.status_text)
        val statusDot: View = v.findViewById(R.id.status_dot)
        val run: View = v.findViewById(R.id.run)
        val manage: View = v.findViewById(R.id.manage)
        init {
            v.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1.2f)
            v.findViewById<View>(R.id.ribbon).background = CornerRibbonDrawable()
            statusDot.background = statusDot.background.mutate().also { it.setTint(HzGold.GREEN) }
            run.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1f, fillTop = Color.argb(200, 26, 22, 16), fillBottom = Color.argb(200, 14, 12, 9), edgeAlpha = 170)
            manage.background = GoldEdgeDrawable(radiusDp = 18f, strokeDp = 1f, fillTop = Color.argb(200, 26, 22, 16), fillBottom = Color.argb(200, 14, 12, 9), edgeAlpha = 170)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_clone_card, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: Holder, position: Int) = bindInfo(h, items[position])

    /** 0.2.23: an open folder shows its copies in the folder's own order (no pin/favorite sort). */
    fun submitInOrder(newItems: List<CloneInfo>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun bindInfo(h: Holder, info: CloneInfo) {
        val clone = info.clone
        h.title.text = clone.displayName
        // Clone identity: the app icon with the copy's number in its accent color.
        h.icon.setImageDrawable(
            CloneLook.badgedIcon(activity, clone, 48) ?: activity.getDrawable(R.mipmap.ic_launcher)
        )
        // The emulator smoke finds a copy on this screen by its package (uiautomator dump).
        h.icon.contentDescription = clone.packageName
        h.fav.visibility = if (FavoriteStore.isFavorite(clone.packageName, activity)) View.VISIBLE else View.GONE
        if (info.needsApp) {
            // 0.2.10: the phone app is uninstalled/archived; the copy and its data stay, the card
            // sends the user to the store. Nothing on it can delete the copy.
            h.statusText.setText(R.string.needs_app)
            h.statusDot.background.setTint(HzGold.MID)
            h.itemView.setOnClickListener { MissingApps.offer(activity, clone) }
            h.manage.setOnClickListener { MissingApps.offer(activity, clone) }
            h.run.setOnClickListener { MissingApps.openStore(activity, clone.packageName) }
            h.itemView.setOnLongClickListener { if (menuOnLongPress) MissingApps.offer(activity, clone); true }
            h.more.visibility = View.INVISIBLE
            h.more.setOnClickListener(null)
            return
        }
        h.statusDot.background.setTint(if (info.notLoaded) HzGold.MID else HzGold.GREEN)
        h.more.visibility = View.VISIBLE
        // «فعال» = ready; «نیاز به بازیابی» = on disk but engine did not load it (still listed).
        h.statusText.setText(when {
            info.notLoaded -> R.string.copy_not_loaded
            info.running -> R.string.status_running
            else -> R.string.copy_active
        })
        h.itemView.setOnClickListener { openDetail(activity, clone) }
        h.manage.setOnClickListener { openDetail(activity, clone) }
        h.run.setOnClickListener { CloneActions.launch(activity, clone) }
        h.pin.visibility = if (CloneLook.isPinned(clone)) View.VISIBLE else View.GONE
        // long-press = the copy's menu («سنجاق», «تغییر نام», «میانبر», «حذف»)
        // (0.2.23 home grid: long-press is the drag; consumed here so no click follows it)
        h.itemView.setOnLongClickListener { if (menuOnLongPress) showMenu(info); true }
        h.more.setOnClickListener { showMenu(info) }
    }

    /**
     * ⋮ of a card (0.2.14): the copy sheet — scrolls, never clipped at the screen bottom. 0.2.23:
     * also what a long-press without a drag opens on the home grid ([HomeDrag]).
     */
    fun showMenu(info: CloneInfo) {
        if (info.needsApp) { MissingApps.offer(activity, info.clone); return }
        CloneSheet(activity, info, changed = changed, busy = busy, organize = organize?.invoke(info)).show()
    }

    companion object {
        fun openDetail(activity: Activity, clone: Clone) {
            activity.startActivity(
                Intent(activity, CopyDetailActivity::class.java)
                    .putExtra(CopyDetailActivity.EXTRA_PKG, clone.packageName)
                    .putExtra(CopyDetailActivity.EXTRA_SLOT, clone.slot)
            )
        }
    }
}
