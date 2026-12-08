package com.dandroid.tv.remote

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.RecentAppsStore
import com.dandroid.tv.ui.MainActivity
import com.dandroid.tv.ui.QuickSidebarView

/**
 * Displays Dandroid TV's frosted Quick Sidebar directly over any running foreground app (such as
 * TiviMate, YouTube, or Prime Video) using `TYPE_ACCESSIBILITY_OVERLAY`, preserving live playback.
 */
class GlobalSidebarOverlayController(
    private val service: AccessibilityService
) {

    private val windowManager = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private var rootWrapper: FrameLayout? = null
    private var sidebarView: QuickSidebarView? = null
    private var isClosing: Boolean = false

    fun isShowing(): Boolean = rootWrapper != null

    fun toggle() {
        if (isShowing()) {
            hide()
        } else {
            show()
        }
    }

    fun show() {
        if (rootWrapper != null) return

        val themedContext = ContextThemeWrapper(service, R.style.Theme_DandroidTv)
        val container = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK ||
                    event.keyCode == RemoteShortcutDispatcher.KEYCODE_TCL_DASHBOARD
                ) {
                    if (event.action == KeyEvent.ACTION_DOWN) return true
                    if (event.action == KeyEvent.ACTION_UP) {
                        hide()
                        return true
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }

        val sidebar = QuickSidebarView(themedContext)
        container.addView(
            sidebar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager.addView(container, params)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach global Quick Sidebar overlay", e)
            return
        }

        rootWrapper = container
        sidebarView = sidebar

        val catalog = AppCatalogRepository(service.packageManager, selfPackageName = service.packageName)
        val recentStore = RecentAppsStore(service.applicationContext)
        val vpnActive = NetworkStatusMonitor(service.applicationContext).currentState().vpnActive

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = vpnActive,
            onInputs = { launchInputs() },
            onSmartDevices = {
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_SMART_DEVICES)
            },
            onHeating = {
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_HEATING)
            },
            onCameras = {
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_CAMERAS)
            },
            onWallpapers = {
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_WALLPAPERS)
            },
            onVpn = { launchVpn(recentStore) },
            onAmbient = { launchAmbientMode() },
            onSettings = {
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_SETTINGS)
            },
            onLaunchRecent = { app ->
                val intent = catalog.findLaunchIntentForPackage(app.packageName)
                if (intent != null) {
                    recentStore.recordLaunch(app.packageName)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivitySafe(intent, app.label)
                }
            },
            onClose = { hide() }
        )
    }

    fun hide() {
        val wrapper = rootWrapper ?: return
        if (isClosing) return
        isClosing = true
        try {
            val sb = sidebarView
            rootWrapper = null
            sidebarView = null
            sb?.close()
            runCatching { windowManager.removeViewImmediate(wrapper) }
                .onFailure { runCatching { windowManager.removeView(wrapper) } }
        } finally {
            isClosing = false
        }
    }

    private fun launchInputs() {
        val catalog = AppCatalogRepository(service.packageManager, selfPackageName = service.packageName)
        val intent = catalog.resolveTvInputsIntent()
            ?: Intent(Settings.ACTION_DISPLAY_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivitySafe(intent, service.getString(R.string.chip_inputs))
    }

    private fun launchVpn(recentStore: RecentAppsStore) {
        val catalog = AppCatalogRepository(service.packageManager, selfPackageName = service.packageName)
        val intent = catalog.findLaunchIntentForPackage(AppCatalogRepository.SURFSHARK_PACKAGE)
        if (intent != null) {
            recentStore.recordLaunch(AppCatalogRepository.SURFSHARK_PACKAGE)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySafe(intent, service.getString(R.string.sidebar_vpn))
        } else {
            val playIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=${AppCatalogRepository.SURFSHARK_PACKAGE}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySafe(playIntent, service.getString(R.string.sidebar_vpn))
        }
    }

    private fun launchAmbientMode() {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.android.systemui", "com.android.systemui.Somnambulator"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_DREAM_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            if (intent.resolveActivity(service.packageManager) != null) {
                startActivitySafe(intent, service.getString(R.string.sidebar_ambient))
                return
            }
        }
        Toast.makeText(service, R.string.msg_ambient_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun startActivitySafe(intent: Intent, label: String) {
        try {
            service.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                service,
                service.getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: SecurityException) {
            Toast.makeText(
                service,
                service.getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    companion object {
        private const val TAG = "DandroidGlobalSidebar"
    }
}
