package com.dandroid.tv.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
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
 *
 * Dynamically drops `FLAG_REQUEST_FILTER_KEY_EVENTS` while Settings / Bluetooth pairing /
 * permission dialogs or Luna are foregrounded to avoid the Android TV 11 `AccessibilityInputFilter`
 * bug that blocks `OK` confirmation on `BluetoothPairingDialog`.
 */
class RemoteShortcutAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var sidebarController: GlobalSidebarOverlayController? = null
    private var keyFilteringSuspended: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        keyFilteringSuspended = false
        sidebarController = GlobalSidebarOverlayController(this)
        serviceInfo?.let { info ->
            val desiredFlags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            if (desiredFlags != info.flags) {
                info.flags = desiredFlags
                serviceInfo = info
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        keyFilteringSuspended = false
        sidebarController?.hide()
        sidebarController = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        keyFilteringSuspended = false
        sidebarController?.hide()
        sidebarController = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return
        }
        val pkg = event.packageName?.toString()
        val cls = event.className?.toString()
        if (isTransientWindow(pkg, cls)) {
            return
        }
        setKeyFilteringSuspended(shouldSuspendKeyFiltering(pkg, cls), pkg, cls)
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (keyFilteringSuspended) return false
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

    private fun setKeyFilteringSuspended(suspended: Boolean, pkg: String?, cls: String?) {
        if (suspended == keyFilteringSuspended) return
        val info = serviceInfo ?: return
        val desiredFlags = if (suspended) {
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        } else {
            info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
        keyFilteringSuspended = suspended
        if (desiredFlags != info.flags) {
            info.flags = desiredFlags
            serviceInfo = info
        }
        if (suspended) {
            mainHandler.post { sidebarController?.hide() }
        }
        Log.i(TAG, "Key filtering ${if (suspended) "suspended" else "resumed"} for $pkg/$cls")
    }

    companion object {
        private const val TAG = "DandroidRemoteKey"

        internal val SUSPEND_KEY_FILTER_PACKAGES = setOf(
            "com.android.tv.settings",
            "com.android.settings",
            "com.android.bluetooth",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
        )

        internal fun isTransientWindow(packageName: String?, className: String?): Boolean {
            if (packageName.isNullOrBlank()) return true
            if (packageName == "android" || packageName == "com.android.systemui") return true
            val cls = className.orEmpty()
            return cls.startsWith("android.widget.") ||
                cls.startsWith("com.android.internal.") ||
                cls.contains("Toast", ignoreCase = true) ||
                cls.contains("PopupWindow", ignoreCase = true) ||
                cls.contains("InputMethod", ignoreCase = true)
        }

        internal fun shouldSuspendKeyFiltering(packageName: String?, className: String?): Boolean {
            if (packageName in SUSPEND_KEY_FILTER_PACKAGES) return true
            return packageName == "com.dandroid.tv" &&
                className?.endsWith("LunaFallbackActivity") == true
        }
    }
}
