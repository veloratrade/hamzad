package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.ErrorReport

/** Target of a home-screen shortcut: starts one clone, then closes. */
class LaunchCloneActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(Shortcuts.EXTRA_PKG)
        val slot = intent.getIntExtra(Shortcuts.EXTRA_SLOT, -1)
        if (pkg.isNullOrEmpty() || slot < 0) {
            finish(); return
        }
        val clone = Clone(pkg, slot, Engine.appLabel(this, pkg))
        Engine.run({
            if (!Engine.isInstalled(pkg, slot)) null else Engine.launch(applicationContext, clone, source = "shortcut")
        }) { result ->
            val error = result.exceptionOrNull()
            when {
                error != null -> {
                    Toast.makeText(
                        applicationContext,
                        getString(R.string.launch_error, ErrorReport.userMessage(error.message)),
                        Toast.LENGTH_LONG,
                    ).show()
                    NonFatal.report(applicationContext, com.velora.multiclone.core.ProblemReports.Event.LAUNCH_FAILED,
                        "copy launch threw ${error.javaClass.name}\napp=$pkg slot=$slot source=shortcut sdk=${android.os.Build.VERSION.SDK_INT}\n" + CrashLog.stack(error))
                }
                // counts for the dynamic shortcuts (most-used copies) like «اجرا» in Hamzad
                result.getOrNull() == true -> Shortcuts.onLaunched(applicationContext, clone)
                result.getOrNull() == null ->
                    Toast.makeText(applicationContext, R.string.clone_missing, Toast.LENGTH_LONG).show()
                else -> {
                    Toast.makeText(applicationContext, R.string.launch_failed, Toast.LENGTH_LONG).show()
                    // 0.2.21: like «اجرا» in Hamzad, a shortcut launch that fails is reported automatically
                    NonFatal.report(applicationContext, com.velora.multiclone.core.ProblemReports.Event.LAUNCH_FAILED,
                        "copy launch returned false\napp=$pkg slot=$slot source=shortcut sdk=${android.os.Build.VERSION.SDK_INT}")
                }
            }
            finish()
        }
    }
}
