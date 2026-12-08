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
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.LauncherStateBus
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.RecentAppsStore
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.data.TileLayoutStore
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.tado.TadoStore
import com.dandroid.tv.ui.MainActivity
import com.dandroid.tv.ui.QuickSidebarView
import com.dandroid.tv.ui.SettingsOverlayView
import com.dandroid.tv.ui.SmartHomeOverlayView
import com.dandroid.tv.ui.WallpaperOverlayView

/**
 * Displays Dandroid TV's floating Quick Sidebar AND all secondary overlays (Smart Devices,
 * Heating, Cameras, Wallpapers, Settings & Stats) directly over any running foreground app
 * (such as TiviMate, YouTube, or Prime Video) via `TYPE_ACCESSIBILITY_OVERLAY`.
 */
class GlobalSidebarOverlayController(
    private val service: AccessibilityService
) {

    private val windowManager = service.getSystemService(AccessibilityService.WINDOW_SERVICE) as WindowManager
    private var rootWrapper: FrameLayout? = null
    private var activeView: View? = null
    private var returnToSettingsFromWallpapers: Boolean = false
    private var isTransitioning: Boolean = false

    fun isShowing(): Boolean = rootWrapper != null

    fun toggle() {
        if (isShowing()) {
            hide()
        } else {
            showSidebar()
        }
    }

    fun show() = showSidebar()

    private fun themedOverlayContext(): ContextThemeWrapper {
        val activeThemeResId = ThemeStore(service.applicationContext).resolveActivePalette().themeResId
        return ContextThemeWrapper(service, activeThemeResId)
    }

    fun showSidebar() {
        val themedContext = themedOverlayContext()
        val sidebar = QuickSidebarView(themedContext)
        attachFloatingView(sidebar)

        val catalog = AppCatalogRepository(service.packageManager, selfPackageName = service.packageName)
        val recentStore = RecentAppsStore(service.applicationContext)
        val vpnActive = NetworkStatusMonitor(service.applicationContext).currentState().vpnActive

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = vpnActive,
            onInputs = { launchInputs() },
            onSmartDevices = {
                showSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.SMART_DEVICES_ONLY)
            },
            onHeating = {
                showSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HEATING_ONLY)
            },
            onCameras = {
                showSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.CAMERAS_ONLY)
            },
            onWallpapers = { showWallpapersOverlay(returnToSettings = false) },
            onVpn = { launchVpn(recentStore) },
            onAmbient = { launchAmbientMode() },
            onSettings = { showSettingsOverlay() },
            onLaunchRecent = { app ->
                val intent = catalog.findLaunchIntentForPackage(app.packageName)
                if (intent != null) {
                    recentStore.recordLaunch(app.packageName)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivitySafe(intent, app.label)
                }
            },
            onClose = {
                if (!isTransitioning && activeView === sidebar) {
                    hide()
                }
            }
        )
    }

    private fun showSmartHomeOverlay(mode: SmartHomeOverlayView.SmartHomeMode) {
        returnToSettingsFromWallpapers = false
        val appCtx = service.applicationContext
        val themedContext = themedOverlayContext()
        val overlay = SmartHomeOverlayView(themedContext)
        attachFloatingView(overlay)

        overlay.open(
            store = CameraStore(appCtx),
            monitor = NetworkStatusMonitor(appCtx),
            onClose = {
                if (!isTransitioning && activeView === overlay) {
                    hide()
                }
            },
            smartDeviceStore = SmartDeviceStore(appCtx),
            mode = mode,
            tadoStore = TadoStore(appCtx),
            onTadoUpdated = { LauncherStateBus.notifyTadoChanged() }
        )
    }

    private fun showWallpapersOverlay(returnToSettings: Boolean) {
        returnToSettingsFromWallpapers = returnToSettings
        val appCtx = service.applicationContext
        val themedContext = themedOverlayContext()
        val overlay = WallpaperOverlayView(themedContext)
        attachFloatingView(overlay)

        overlay.open(
            store = WallpaperStore(appCtx),
            networkMonitor = NetworkStatusMonitor(appCtx),
            onConfigChanged = { LauncherStateBus.notifyWallpaperChanged() },
            onClose = {
                if (isTransitioning || activeView !== overlay) return@open
                if (returnToSettingsFromWallpapers) {
                    returnToSettingsFromWallpapers = false
                    showSettingsOverlay()
                } else {
                    hide()
                }
            }
        )
    }

    private fun showSettingsOverlay() {
        returnToSettingsFromWallpapers = false
        val appCtx = service.applicationContext
        val themedContext = themedOverlayContext()
        val overlay = SettingsOverlayView(themedContext)
        attachFloatingView(overlay)

        overlay.open(
            catalog = AppCatalogRepository(service.packageManager, selfPackageName = service.packageName),
            networkMonitor = NetworkStatusMonitor(appCtx),
            wallpaperStore = WallpaperStore(appCtx),
            inputsComponent = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT,
            onOpenWallpapers = { showWallpapersOverlay(returnToSettings = true) },
            onThemeChanged = {
                LauncherStateBus.notifyThemeChanged()
                showSettingsOverlay()
            },
            onConfigureWeather = {
                hide()
                RemoteShortcutDispatcher.openMainActivityAction(service, MainActivity.ACTION_OPEN_SETTINGS)
            },
            onResetTileOrder = {
                TileLayoutStore(appCtx).resetDefaults()
                LauncherStateBus.notifyTilesReset()
            },
            onClose = {
                if (!isTransitioning && activeView === overlay) {
                    hide()
                }
            }
        )
    }

    private fun attachFloatingView(view: View) {
        isTransitioning = true
        try {
            closeCurrentChild()
            activeView = view

            val container = rootWrapper
            if (container != null) {
                container.removeAllViews()
                container.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                return
            }

            val themedContext = themedOverlayContext()
            val newContainer = object : FrameLayout(themedContext) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == RemoteShortcutDispatcher.KEYCODE_TCL_DASHBOARD) {
                        if (event.action == KeyEvent.ACTION_DOWN) return true
                        if (event.action == KeyEvent.ACTION_UP) {
                            hide()
                            return true
                        }
                    }
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (event.action == KeyEvent.ACTION_DOWN) return true
                        if (event.action == KeyEvent.ACTION_UP) {
                            handleOverlayBackPress()
                            return true
                        }
                    }
                    return super.dispatchKeyEvent(event)
                }
            }
            newContainer.addView(
                view,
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
                windowManager.addView(newContainer, params)
                rootWrapper = newContainer
            } catch (e: Exception) {
                Log.e(TAG, "Failed to attach global overlay", e)
                closeCurrentChild()
                activeView = null
            }
        } finally {
            isTransitioning = false
        }
    }

    private fun handleOverlayBackPress() {
        when (val current = activeView) {
            is SmartHomeOverlayView -> {
                if (current.isQrModalVisible()) {
                    current.closeQrModal()
                } else {
                    hide()
                }
            }

            is WallpaperOverlayView -> {
                if (current.isQrModalVisible()) {
                    current.closeQrModal()
                } else if (returnToSettingsFromWallpapers) {
                    returnToSettingsFromWallpapers = false
                    showSettingsOverlay()
                } else {
                    hide()
                }
            }

            else -> hide()
        }
    }

    private fun closeCurrentChild() {
        when (val prev = activeView) {
            is QuickSidebarView -> prev.close()
            is SmartHomeOverlayView -> prev.close()
            is WallpaperOverlayView -> prev.close()
            is SettingsOverlayView -> prev.close()
        }
        activeView = null
    }

    fun hide() {
        val wrapper = rootWrapper ?: return
        if (isTransitioning) return
        isTransitioning = true
        returnToSettingsFromWallpapers = false
        try {
            rootWrapper = null
            closeCurrentChild()
            wrapper.removeAllViews()
            runCatching { windowManager.removeViewImmediate(wrapper) }
                .onFailure { runCatching { windowManager.removeView(wrapper) } }
        } finally {
            isTransitioning = false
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
