package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.velora.multiclone.core.CloneList

/**
 * Debug builds only (0.2.22): delete -> others remain -> re-clone same app.
 * Regression for the owner's report: deleting one copy made the others disappear
 * and cloning the same app again failed (deferred quarantine cleanup).
 * Logs "DELETE_RECLONE ok=true|false before=.. afterDelete=.. recreated=.. failed=..".
 */
class DeleteRecloneSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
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

    private companion object { const val TAG = "MCSMOKE" }
}
