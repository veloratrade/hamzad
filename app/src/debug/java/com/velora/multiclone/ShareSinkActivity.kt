package com.velora.multiclone

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * Debug-only (0.2.5 io smoke): a real app outside the engine that receives ACTION_SEND from a
 * copy and reads the shared content URI, like a messenger or file manager on the phone would.
 * Logs "SHARE_READ ok bytes=<n> expect=<n> authority=<a>" or "SHARE_READ ERR ...".
 */
class ShareSinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri: Uri? = runCatching {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: intent.clipData?.getItemAt(0)?.uri
        }.getOrNull()
        val expect = intent.getIntExtra("expect", -1)
        val line = if (uri == null) "SHARE_READ ERR no uri" else runCatching {
            val n = contentResolver.openInputStream(uri)?.use { it.readBytes().size } ?: -1
            "SHARE_READ ${if (n > 0 && (expect < 0 || n == expect)) "ok" else "ERR"} bytes=$n expect=$expect authority=${uri.authority}"
        }.getOrElse { "SHARE_READ ERR ${it.javaClass.simpleName}: ${it.message} authority=${uri.authority}" }
        Log.i("MCSMOKE", line)
        finish()
    }
}
