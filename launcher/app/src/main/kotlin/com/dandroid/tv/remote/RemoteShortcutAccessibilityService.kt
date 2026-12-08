package com.dandroid.tv.remote

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Global key listener intercepting mapped spare TCL RC833 buttons even over active playback apps:
 * - `4020` (`KEY_SWITCHVIDEOMODE`): launches TiviMate directly
 * - `4137` (`KEY_DASHBOARD`): toggles the floating Quick Sidebar right over the running app
 */
class RemoteShortcutAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var sidebarController: GlobalSidebarOverlayController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        sidebarController = GlobalSidebarOverlayController(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        sidebarController?.hide()
        sidebarController = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        sidebarController?.hide()
        sidebarController = null
        super.onDestroy()
    }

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
            when (shortcut) {
                ShortcutAction.TOGGLE_SIDEBAR -> {
                    if (RemoteShortcutDispatcher.shouldDispatch(shortcut, SystemClock.elapsedRealtime())) {
                        mainHandler.post {
                            val controller = sidebarController
                            if (controller != null) {
                                controller.toggle()
                            } else {
                                RemoteShortcutDispatcher.dispatch(applicationContext, shortcut)
                            }
                        }
                    }
                }

                ShortcutAction.LAUNCH_TIVIMATE -> {
                    mainHandler.post { sidebarController?.hide() }
                    RemoteShortcutDispatcher.dispatch(applicationContext, shortcut)
                }

                ShortcutAction.NONE -> Unit
            }
        }
        return true
    }

    companion object {
        private const val TAG = "DandroidRemoteKey"
    }
}
