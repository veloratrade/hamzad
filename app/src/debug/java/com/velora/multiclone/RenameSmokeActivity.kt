package com.velora.multiclone

import android.app.Activity
import android.os.Bundle
import android.util.Log
import androidx.core.content.pm.ShortcutManagerCompat

/**
 * Debug-only hook for the rename smoke phase (uses 0.2.3+ API, so the upgrade test's older
 * hosts are built without this file):
 *   --es pkg <pkg> --ez shortcut true : publishes the first copy's shortcut (dynamic, same id
 *                                        and builder as the pinned one) so its label can be read
 *   --es pkg <pkg> --es name <name>   : «تغییر نام» through the same path as the UI
 *                                        (Engine.rename + Shortcuts.update); "" = default
 *   always logs NAMES <pkg>@<slot>=[<shown name>] for every copy of <pkg> (MCSMOKE)
 */
class RenameSmokeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: "com.velora.mcsmoke"
        val name = intent.getStringExtra("name")
        val shortcut = intent.getBooleanExtra("shortcut", false)
        Engine.read({
            val clone = Engine.listClones(applicationContext).first { it.packageName == pkg }
            if (shortcut) {
                val ok = ShortcutManagerCompat.pushDynamicShortcut(
                    applicationContext, Shortcuts.info(applicationContext, clone)
                ).let { true }
                Log.i(TAG, "SHORTCUT published id=${clone.shortcutId} ok=$ok")
            }
            if (name != null) {
                val renamed = Engine.rename(clone, name)
                val updated = Shortcuts.update(applicationContext, renamed)
                Log.i(TAG, "RENAMED ${pkg}@${clone.slot} to=[${renamed.displayName}] shortcutUpdated=$updated")
            }
            Engine.listClones(applicationContext).filter { it.packageName == pkg }
        }) { result ->
            result.onSuccess { l ->
                Log.i(TAG, "NAMES " + l.joinToString(" ") { "${it.packageName}@${it.slot}=[${it.displayName}]" })
            }.onFailure { Log.i(TAG, "NAMES_ERROR ${it.javaClass.simpleName}: ${it.message}") }
            finish()
        }
    }

    private companion object {
        const val TAG = "MCSMOKE"
    }
}
