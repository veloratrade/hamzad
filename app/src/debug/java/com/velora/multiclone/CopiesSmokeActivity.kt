package com.velora.multiclone

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.velora.multiclone.core.CloneList

/**
 * Debug builds only (0.2.16): «کلون‌های من» with many copies.
 * `am start -n com.velora.multiclone/.CopiesSmokeActivity --es pkg <pkg> --ei ensure 14` adds copies
 * of <pkg> until it has at least that many ("COPIES_ENSURE pkgCopies=.. total=.. created=[..] failed={..}"),
 * turns «فقط مورد علاقه» off, opens CopiesActivity and, once its cards stop changing, logs
 * "COPIES_GRID cards=<card views> laidOut=<laid out, height > 0> expected=<copies listed>".
 * 0.2.15 laid out only one screen of cards there. Tag MCSMOKE.
 */
class CopiesSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        if (intent.getBooleanExtra("deletereclone", false)) { deleteReclone(pkg); return }
        val ensure = intent.getIntExtra("ensure", 14)
        val app = application
        Engine.run({
            val have = Engine.listClones(app).count { it.packageName == pkg }
            var created: List<Int> = emptyList(); var failed: Map<Int, String> = emptyMap()
            if (have < ensure) {
                val r = Engine.addClones(app, pkg, ensure - have)
                created = r.created; failed = r.failed
            }
            val all = Engine.listClones(app)
            Log.i(TAG, "COPIES_ENSURE pkgCopies=${all.count { it.packageName == pkg }} total=${all.size} created=$created failed=$failed")
            all.size
        }) { result ->
            val expected = result.getOrElse { e -> Log.i(TAG, "COPIES_ENSURE_ERROR ${e.javaClass.simpleName}: ${e.message}"); -1 }
            FavoriteStore.setOnlyFavorites(app, false)
            watch(app, expected)
            startActivity(Intent(app, CopiesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }

    /** 0.2.22 regression: delete one copy -> others remain listed -> clone same app again. */
    private fun deleteReclone(pkg: String) {
        val app = application
        Engine.run({
            var clones = Engine.listClones(app).filter { it.packageName == pkg }.sortedBy { it.slot }
            if (clones.size < 3) {
                Engine.addClones(app, pkg, 3 - clones.size)
                clones = Engine.listClones(app).filter { it.packageName == pkg }.sortedBy { it.slot }
            }
            val before = clones.map { it.slot }
            val victim = clones.first()
            val others = before.drop(1)
            Engine.delete(app, victim)
            val afterDeleteLive = Engine.listClones(app).filter { it.packageName == pkg }.map { it.slot }
            val listed = CloneList.withMissingApps(
                Engine.listClones(app), Engine.listClonesFromDisk(app),
            ) { MissingApps.phoneApp(app, it) }
                .filter { it.clone.packageName == pkg }.map { it.clone.slot }
            val report = Engine.addClones(app, pkg, 1)
            val afterReclone = Engine.listClones(app).filter { it.packageName == pkg }.map { it.slot }
            val ok = victim.slot !in afterDeleteLive &&
                others.all { it in afterDeleteLive } &&
                others.all { it in listed } &&
                report.created.size == 1 && report.failed.isEmpty() &&
                others.all { it in afterReclone } && afterReclone.size == before.size
            Log.i(TAG, "DELETE_RECLONE ok=$ok before=$before afterDelete=$afterDeleteLive listed=$listed recreated=${report.created} failed=${report.failed} afterReclone=$afterReclone")
            ok
        }) { result ->
            result.onFailure { e -> Log.i(TAG, "DELETE_RECLONE ok=false error=${e.javaClass.simpleName}: ${e.message}") }
            finish()
        }
    }

    private fun watch(app: Application, expected: Int) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                if (a !is CopiesActivity) return
                app.unregisterActivityLifecycleCallbacks(this)
                val h = Handler(Looper.getMainLooper())
                var last = -1; var stable = 0; var tries = 0
                val poll = object : Runnable {
                    override fun run() {
                        val cards = ArrayList<View>()
                        collect(a.window.decorView, cards)
                        val n = cards.size
                        if (n > 0 && n == last) stable++ else stable = 0
                        last = n; tries++
                        if ((stable >= 3 || tries >= 60) && !a.isDestroyed) {
                            val laidOut = cards.count { it.isLaidOut && it.height > 0 }
                            Log.i(TAG, "COPIES_GRID cards=$n laidOut=$laidOut expected=$expected")
                        } else if (!a.isDestroyed) h.postDelayed(this, 500)
                    }
                }
                h.postDelayed(poll, 1000)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private fun collect(v: View, out: MutableList<View>) {
        if (v.id == R.id.card) { out += v; return }
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i), out)
    }

    private companion object { const val TAG = "MCSMOKE" }
}
