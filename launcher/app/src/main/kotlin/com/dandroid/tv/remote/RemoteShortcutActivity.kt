package com.dandroid.tv.remote

import android.app.Activity
import android.os.Bundle

/**
 * Translucent trampoline handling TCL's `com.tcl.partnercustomizer.tkey` system action when the
 * quick-menu / partner T-key button (`4020`) is pressed on the RC833 remote.
 */
class RemoteShortcutActivity : Activity() {

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RemoteShortcutDispatcher.dispatch(applicationContext, ShortcutAction.LAUNCH_TIVIMATE)
        finish()
        overridePendingTransition(0, 0)
    }
}
