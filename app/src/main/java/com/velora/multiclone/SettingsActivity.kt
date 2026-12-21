package com.velora.multiclone

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.materialswitch.MaterialSwitch

/** «تنظیمات» (gear on the main screen): what the old ⋮ menu had. */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_settings)
        val google = findViewById<MaterialSwitch>(R.id.google_switch)
        google.isChecked = Settings.googleServices(this)
        google.setOnCheckedChangeListener { _, on ->
            Settings.setGoogleServices(this, on)
            Toast.makeText(
                this, if (on) R.string.google_services_on else R.string.google_services_off, Toast.LENGTH_LONG
            ).show()
        }
        findViewById<View>(R.id.row_google).setOnClickListener { google.toggle() }
        findViewById<View>(R.id.row_report).setOnClickListener { ReportDialog.open(this) }
        findViewById<View>(R.id.row_about).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }
}
