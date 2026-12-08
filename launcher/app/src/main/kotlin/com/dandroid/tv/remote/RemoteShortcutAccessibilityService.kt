package com.dandroid.tv.remote

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Global key listener intercepting mapped spare TCL RC833 buttons even over active playback apps
 * without reading any screen or window content.
 */
class RemoteShortcutAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val shortcut = RemoteShortcutDispatcher.resolveAction(event.keyCode, event.scanCode)
        if (shortcut == ShortcutAction.NONE) return false

        Log.i(
            TAG,
            "keyCode=${event.keyCode} scanCode=${event.scanCode} action=${event.action} -> $shortcut"
        )
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            RemoteShortcutDispatcher.dispatch(applicationContext, shortcut)
        }
        return true
    }

    companion object {
        private const val TAG = "DandroidRemoteKey"
    }
}
