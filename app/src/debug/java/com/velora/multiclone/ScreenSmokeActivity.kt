package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Debug builds only (0.2.4+): opens the copy detail screen (not exported) for the emulator
 * smoke's screenshots: `am start -n com.velora.multiclone/.ScreenSmokeActivity --es pkg <pkg>
 * --ei slot <n>`. Logs "DETAIL_OPENED" under MCSMOKE.
 */
class ScreenSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        val slot = intent.getIntExtra("slot", 0)
        startActivity(
            Intent(this, CopyDetailActivity::class.java)
                .putExtra(CopyDetailActivity.EXTRA_PKG, pkg)
                .putExtra(CopyDetailActivity.EXTRA_SLOT, slot)
        )
        Log.i("MCSMOKE", "DETAIL_OPENED $pkg@$slot")
        finish()
    }
}
