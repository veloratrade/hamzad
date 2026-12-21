package com.velora.multiclone

import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** «درباره»: version, privacy summary and open-source attribution (Apache-2.0 engine). */
class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        forceRtl()
        setContentView(R.layout.activity_about)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        findViewById<TextView>(R.id.about_version).text = getString(R.string.about_version, com.velora.multiclone.core.PersianDigits.toPersian(version))
        findViewById<TextView>(R.id.about_credits).movementMethod = LinkMovementMethod.getInstance()
        findViewById<MaterialButton>(R.id.about_license).setOnClickListener {
            showAsset(getString(R.string.about_license_button), "licenses/apache-2.0.txt")
        }
        findViewById<MaterialButton>(R.id.about_notice).setOnClickListener {
            showAsset(getString(R.string.about_notice_button), "licenses/NOTICE.txt")
        }
        findViewById<MaterialButton>(R.id.about_font).setOnClickListener {
            showAsset(getString(R.string.about_font_button), "licenses/vazirmatn-ofl.txt")
        }
    }

    private fun showAsset(title: String, path: String) {
        val text = runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("")
        val view = TextView(this).apply {
            setText(text)
            textDirection = android.view.View.TEXT_DIRECTION_LTR
            textSize = 12f
            setPadding(48, 24, 48, 24)
            setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }
}
