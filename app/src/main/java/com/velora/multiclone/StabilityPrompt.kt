package com.velora.multiclone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.velora.multiclone.core.Clone
import com.velora.multiclone.core.EngineRecovery

/**
 * 0.2.15 «اجرای بدون توقف»: asked once, the first time the user taps «اجرا» while Hamzad may
 * still be stopped in the background (battery optimization on) or may not show its
 * «اجرای نسخه‌ها» notification. «اجازه می‌دهم» opens [StabilityActivity] (notification
 * permission, then Android's own battery question), which then runs the copy; «بعداً» runs it at
 * once. Never asked again, whatever the answer.
 */
object StabilityPrompt {
    private const val PREFS = "multiclone_settings"
    private const val KEY = "stability_asked"

    fun ignoringBattery(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(true)

    fun notificationsAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Runs [launch] now, or after the one-time question. */
    fun beforeLaunch(activity: Activity, clone: Clone, launch: () -> Unit) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ask = EngineRecovery.shouldAskStability(
            prefs.getBoolean(KEY, false), ignoringBattery(activity), notificationsAllowed(activity))
        if (!ask || activity.isFinishing || activity.isDestroyed) {
            launch()
            return
        }
        prefs.edit().putBoolean(KEY, true).apply()
        ask(activity, clone, launch)
    }

    /** The one-time question itself (also opened by the debug UI gallery for screenshots). */
    fun ask(activity: Activity, clone: Clone, launch: () -> Unit) {
        var answered = false
        AlertDialog.Builder(activity)
            .setTitle(R.string.stability_title)
            .setMessage(R.string.stability_message)
            .setPositiveButton(R.string.stability_allow) { _, _ ->
                answered = true
                activity.startActivity(StabilityActivity.intent(activity, clone))
            }
            .setNegativeButton(R.string.stability_later) { _, _ -> answered = true; launch() }
            .setOnDismissListener { if (!answered) launch() }
            .show()
    }
}

/** Asks for the notification permission, then Android's battery question, then runs the copy. */
class StabilityActivity : Activity() {
    private var clone: Clone? = null
    private var step = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra(EXTRA_PKG)
        clone = pkg?.let {
            Clone(it, intent.getIntExtra(EXTRA_SLOT, 0), intent.getStringExtra(EXTRA_LABEL) ?: it, intent.getStringExtra(EXTRA_NAME))
        }
        step = savedInstanceState?.getInt("step") ?: 0
        if (savedInstanceState == null) next()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("step", step)
    }

    private fun next() {
        when (step++) {
            0 -> if (!StabilityPrompt.notificationsAllowed(this) && Build.VERSION.SDK_INT >= 33) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            } else next()
            1 -> if (!StabilityPrompt.ignoringBattery(this)) askBattery() else next()
            else -> runCopyAndFinish()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) next()
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        val direct = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        val list = Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        val ok = runCatching { startActivityForResult(direct, REQ_BATTERY); true }.getOrElse {
            runCatching { startActivityForResult(list, REQ_BATTERY); true }.getOrDefault(false)
        }
        if (!ok) next()
    }

    @Deprecated("platform callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BATTERY) next()
    }

    private fun runCopyAndFinish() {
        Log.i("MultiCloneKeep", "stability: battery unrestricted=${StabilityPrompt.ignoringBattery(this)} " +
            "notifications=${StabilityPrompt.notificationsAllowed(this)}")
        val c = clone ?: run { finish(); return }
        Toast.makeText(this, getString(R.string.launching, c.displayName), Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Engine.run({ Engine.launch(app, c, source = "stability") }) { r ->
            if (r.getOrNull() == true) {
                Shortcuts.onLaunched(this, c)
            } else {
                Toast.makeText(app, R.string.launch_failed, Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }

    companion object {
        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_SLOT = "slot"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_NAME = "name"
        private const val REQ_NOTIF = 4215
        private const val REQ_BATTERY = 4216

        fun intent(context: Context, clone: Clone): Intent = Intent(context, StabilityActivity::class.java)
            .putExtra(EXTRA_PKG, clone.packageName)
            .putExtra(EXTRA_SLOT, clone.slot)
            .putExtra(EXTRA_LABEL, clone.appLabel)
            .putExtra(EXTRA_NAME, clone.customName)
    }
}
