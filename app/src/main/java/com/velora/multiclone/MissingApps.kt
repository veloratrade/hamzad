package com.velora.multiclone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.appcompat.app.AlertDialog
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.CloneList
import com.velora.multiclone.core.StoreLinks

/**
 * 0.2.10 (owner): a copy whose phone app is uninstalled or archived stays in the list as
 * «نیاز به برنامه»; its card sends the user to the store to reinstall / unarchive it. The store
 * that installed the app is remembered while it is installed (an uninstalled app has no
 * installer any more).
 */
object MissingApps {
    private const val PREFS = "hamzad_installers"

    fun phoneApp(context: Context, pkg: String): CloneList.PhoneApp {
        val pm = context.packageManager
        return try {
            val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_ARCHIVED_PACKAGES))
            } else {
                pm.getApplicationInfo(pkg, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && ai.isArchived) CloneList.PhoneApp.ARCHIVED else CloneList.PhoneApp.INSTALLED
        } catch (e: PackageManager.NameNotFoundException) {
            CloneList.PhoneApp.MISSING
        } catch (t: Throwable) {
            // unknown: never mark a copy as needing its app on a read error
            CloneList.PhoneApp.INSTALLED
        }
    }

    @Suppress("DEPRECATION")
    private fun installerOf(context: Context, pkg: String): String? = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) pm.getInstallSourceInfo(pkg).installingPackageName
        else pm.getInstallerPackageName(pkg)
    }.getOrNull()

    /** Remembers the store of each listed copy's app while it is on the phone. */
    fun rememberInstallers(context: Context, clones: List<Clone>) {
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val e = p.edit()
            var changed = false
            for (pkg in clones.mapTo(HashSet()) { it.packageName }) {
                val i = installerOf(context, pkg) ?: continue
                if (p.getString(pkg, null) != i) { e.putString(pkg, i); changed = true }
            }
            if (changed) e.apply()
        }
    }

    private fun store(context: Context, pkg: String): String? =
        installerOf(context, pkg) ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(pkg, null)

    /** Live copies plus the copies whose phone app is missing/archived. Engine thread. */
    fun listed(context: Context, live: List<Clone>): List<CloneInfo> {
        rememberInstallers(context, live)
        val disk = Engine.listClonesFromDisk(context)
        return CloneList.withMissingApps(live, disk) { phoneApp(context, it) }.map {
            when {
                it.needsApp -> CloneInfo(it.clone, running = false, googlePlay = false, needsApp = true)
                it.notLoaded -> CloneInfo(it.clone, running = false, googlePlay = false, notLoaded = true)
                else -> CloneStatus.of(it.clone)
            }
        }
    }

    /** The card of a copy that needs its app: explain, then open the store. */
    fun offer(activity: Activity, clone: Clone) {
        val name = clone.customName ?: clone.appLabel
        AlertDialog.Builder(activity)
            .setTitle(R.string.needs_app_title)
            .setMessage(activity.getString(R.string.needs_app_text, name, clone.packageName))
            .setPositiveButton(R.string.needs_app_store) { _, _ -> openStore(activity, clone.packageName) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun openStore(activity: Activity, pkg: String) {
        for (l in StoreLinks.links(pkg, store(activity, pkg))) {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(l.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (l.storePackage != null) i.setPackage(l.storePackage)
            if (runCatching { activity.startActivity(i); true }.getOrDefault(false)) return
        }
        android.widget.Toast.makeText(activity, R.string.needs_app_no_store, android.widget.Toast.LENGTH_LONG).show()
    }
}
