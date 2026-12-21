package com.velora.multiclone

import android.app.Activity
import android.view.View

/** The UI is Persian, so it is always right-to-left, whatever the phone's language. */
fun Activity.forceRtl() {
    window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
}
