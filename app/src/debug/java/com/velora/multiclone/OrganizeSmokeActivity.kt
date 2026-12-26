package com.velora.multiclone

import android.app.Activity
import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import com.velora.multiclone.core.HomeLayouts

/**
 * Debug builds only (0.2.23 «مدیریت کلون‌ها», emulator smoke phase "organize" in .github/smoke.sh).
 * `am start -n com.velora.multiclone/.OrganizeSmokeActivity --es step <step>` opens the main screen
 * and, once its grid has stopped changing, runs one step on the REAL home grid:
 *  - reset      : forgets the stored order and folders; logs ORGANIZE_HOME
 *  - drag       : a finger (MotionEvents dispatched to the grid: down, held past the long-press
 *                 timeout, moved in small steps, lifted) drags cell 0 to cell 2's place;
 *                 "ORGANIZE_DRAG ok=.. before=[..] after=[..] stored=[..]"
 *  - merge      : the same finger drags cell 3 onto the middle of cell 5 and lifts: a folder;
 *                 "ORGANIZE_MERGE ok=.. folder=.. members=[..] after=[..]"
 *  - movefolder : cell 0's sheet (as ⋮ opens it), its «انتقال به پوشه» row pressed, the first
 *                 folder chosen in the list; "ORGANIZE_MOVE ok=.. key=.. folder=.. members=[..]"
 *  - dump       : "ORGANIZE_HOME cells=N ids=[..] folders=[id:name:members;..]" (shown and stored)
 *  - deletefolder: opens the first folder, «حذف پوشه», confirms; its copies must be back on the
 *                 grid and none lost: "ORGANIZE_DELFOLDER ok=.. before=N after=N back=[..]"
 * The adb side never sends a gesture (API 34 emulators were lost at adb swipes, 0.2.21). Tag MCSMOKE.
 */
class OrganizeSmokeActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val step = intent.getStringExtra("step") ?: "dump"
        val app = application
        if (step == "reset") HomeLayoutStore.clear(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                if (a !is MainActivity) return
                app.unregisterActivityLifecycleCallbacks(this)
                waitForGrid(a, step)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        startActivity(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_SCROLL_COPIES, true))
        finish()
    }

    private fun waitForGrid(a: MainActivity, step: String) {
        val list = a.findViewById<RecyclerView>(R.id.list)
        var last = ""; var stable = 0; var tries = 0
        val poll = object : Runnable {
            override fun run() {
                if (a.isDestroyed) return
                val grid = list.adapter as? HomeGridAdapter
                val now = grid?.let { it.ids().joinToString(",") + "|" + it.infos.size } ?: ""
                if (grid != null && grid.itemCount > 0 && now == last && list.childCount > 0) stable++ else stable = 0
                last = now; tries++
                if (stable >= 4 && grid != null) runStep(a, list, grid, step)
                else if (tries < 90) h.postDelayed(this, 500)
                else Log.i(TAG, "ORGANIZE_${step.uppercase()} ok=false error=grid never settled (cells=${grid?.itemCount})")
            }
        }
        h.postDelayed(poll, 2500)
    }

    private fun dumpLine(grid: HomeGridAdapter): String {
        val l = HomeLayoutStore.get(application)
        val folders = l.folders.joinToString(";") { "${it.id}:${it.name}:${it.members.joinToString("+")}" }
        val stored = HomeLayouts.resolve(l, grid.live).map { it.id }
        return "cells=${grid.itemCount} ids=[${grid.ids().joinToString(",")}] stored=[${stored.joinToString(",")}] folders=[$folders]"
    }

    private fun runStep(a: MainActivity, list: RecyclerView, grid: HomeGridAdapter, step: String) {
        when (step) {
            "reset", "dump" -> Log.i(TAG, "ORGANIZE_HOME ${dumpLine(grid)}")
            "drag" -> {
                val before = grid.ids()
                if (before.size < 4) { Log.i(TAG, "ORGANIZE_DRAG ok=false error=need 4 cells, have ${before.size}"); return }
                val from = cellCenter(list, 0); val to = cellCenter(list, 2)
                if (from == null || to == null) { Log.i(TAG, "ORGANIZE_DRAG ok=false error=cells not laid out"); return }
                val cellH = list.findViewHolderForAdapterPosition(2)!!.itemView.height
                // past the middle of cell 2 (so it swaps places instead of making a folder)
                drag(list, from, floatArrayOf(to[0], to[1] + cellH * 0.42f)) {
                    h.postDelayed({
                        val expected = before.toMutableList().apply { add(2, removeAt(0)) }
                        val after = grid.ids()
                        val stored = HomeLayouts.resolve(HomeLayoutStore.get(application), grid.live).map { it.id }
                        val ok = after == expected && stored == expected
                        Log.i(TAG, "ORGANIZE_DRAG ok=$ok moved=${before[0]} before=[${before.joinToString(",")}] after=[${after.joinToString(",")}] stored=[${stored.joinToString(",")}]")
                    }, 1500)
                }
            }
            "merge" -> {
                val before = grid.ids()
                if (before.size < 6) { Log.i(TAG, "ORGANIZE_MERGE ok=false error=need 6 cells, have ${before.size}"); return }
                val dragId = before[3]; val targetId = before[5]
                val from = cellCenter(list, 3); val to = cellCenter(list, 5)
                if (from == null || to == null) { Log.i(TAG, "ORGANIZE_MERGE ok=false error=cells not laid out"); return }
                drag(list, from, to) {
                    h.postDelayed({
                        val l = HomeLayoutStore.get(application)
                        val f = l.folders.firstOrNull { it.members == listOf(targetId, dragId) }
                        val after = grid.ids()
                        val ok = f != null && HomeLayouts.folderRef(f.id) in after && dragId !in after && targetId !in after &&
                            after.size == before.size - 1
                        Log.i(TAG, "ORGANIZE_MERGE ok=$ok drag=$dragId target=$targetId folder=${f?.id}:${f?.name} members=[${f?.members?.joinToString(",")}] after=[${after.joinToString(",")}]")
                    }, 1500)
                }
            }
            "movefolder" -> {
                val cell = (0 until grid.itemCount).map { grid.cell(it) }.firstOrNull { it is HomeGridAdapter.Cell.Copy } as? HomeGridAdapter.Cell.Copy
                val folder = HomeLayoutStore.get(application).folders.firstOrNull()
                if (cell == null || folder == null) { Log.i(TAG, "ORGANIZE_MOVE ok=false error=copy=${cell != null} folder=${folder != null}"); return }
                grid.cards.showMenu(cell.info) // the copy's sheet, as ⋮ opens it
                h.postDelayed({
                    val sheet = CloneSheet.last
                    val row = sheet?.rootView()?.findViewById<View>(R.id.sheet_movefolder)
                    val shown = row?.isShown == true
                    row?.performClick() // «انتقال به پوشه»
                    h.postDelayed({
                        val d = HomeOrganizer.lastDialog
                        val lv = d?.listView
                        if (lv == null) { Log.i(TAG, "ORGANIZE_MOVE ok=false error=no folder list (row shown=$shown)"); return@postDelayed }
                        val label = lv.adapter.getItem(0)?.toString()
                        lv.performItemClick(lv.getChildAt(0), 0, lv.adapter.getItemId(0))
                        h.postDelayed({
                            val l = HomeLayoutStore.get(application)
                            val f = l.folder(folder.id)
                            val ok = shown && label == folder.name && f != null && f.members.lastOrNull() == cell.id && cell.id !in grid.ids()
                            Log.i(TAG, "ORGANIZE_MOVE ok=$ok key=${cell.id} rowShown=$shown chose=$label folder=${folder.id} members=[${f?.members?.joinToString(",")}] after=[${grid.ids().joinToString(",")}]")
                        }, 1200)
                    }, 900)
                }, 1200)
            }
            "deletefolder" -> {
                val folder = HomeLayoutStore.get(application).folders.firstOrNull()
                if (folder == null) { Log.i(TAG, "ORGANIZE_DELFOLDER ok=false error=no folder"); return }
                val copiesBefore = grid.infos.size
                grid.organizer.openFolder(folder.id)
                h.postDelayed({
                    val sheet = grid.organizer.openSheet()
                    val btn = sheet?.rootView()?.findViewById<View>(R.id.folder_delete)
                    btn?.performClick() // «حذف پوشه»
                    h.postDelayed({
                        HomeOrganizer.lastDialog?.getButton(DialogInterface.BUTTON_POSITIVE)?.performClick()
                        h.postDelayed({
                            val l = HomeLayoutStore.get(application)
                            val ids = grid.ids()
                            val back = folder.members.filter { it in ids }
                            val ok = l.folder(folder.id) == null && back.size == folder.members.count { m -> grid.infos.any { HomeLayoutStore.key(it) == m } } &&
                                grid.infos.size == copiesBefore && HomeLayouts.folderRef(folder.id) !in ids
                            Log.i(TAG, "ORGANIZE_DELFOLDER ok=$ok folder=${folder.id} copiesBefore=$copiesBefore copiesAfter=${grid.infos.size} back=[${back.joinToString(",")}] after=[${ids.joinToString(",")}]")
                        }, 1500)
                    }, 900)
                }, 1200)
            }
            else -> Log.i(TAG, "ORGANIZE_${step.uppercase()} ok=false error=unknown step")
        }
    }

    /** Centre of the cell at [pos] in the grid's own coordinates, or null when it is not laid out. */
    private fun cellCenter(list: RecyclerView, pos: Int): FloatArray? {
        val v = list.findViewHolderForAdapterPosition(pos)?.itemView ?: return null
        if (v.width == 0) return null
        return floatArrayOf(v.left + v.width / 2f, v.top + v.height / 2f)
    }

    /**
     * A finger on the grid: down at [from], held past the long-press timeout (the drag starts),
     * moved to [to] in 24 steps, held, lifted. Events go to the grid view itself, so the screen
     * does not have to show the cells (320x640 emulator).
     */
    private fun drag(list: RecyclerView, from: FloatArray, to: FloatArray, done: () -> Unit) {
        val t0 = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) {
            val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, x, y, 0)
            list.dispatchTouchEvent(e)
            e.recycle()
        }
        send(MotionEvent.ACTION_DOWN, from[0], from[1])
        val hold = ViewConfiguration.getLongPressTimeout().toLong() + 400
        val steps = 24
        for (i in 1..steps) {
            h.postDelayed({
                val f = i / steps.toFloat()
                send(MotionEvent.ACTION_MOVE, from[0] + (to[0] - from[0]) * f, from[1] + (to[1] - from[1]) * f)
            }, hold + i * 40L)
        }
        // a few still moves at the end (the drop target is chosen while the finger rests)
        for (j in 1..4) h.postDelayed({ send(MotionEvent.ACTION_MOVE, to[0], to[1]) }, hold + steps * 40L + j * 80L)
        h.postDelayed({ send(MotionEvent.ACTION_UP, to[0], to[1]); done() }, hold + steps * 40L + 600)
    }

    private companion object { const val TAG = "MCSMOKE" }
}
