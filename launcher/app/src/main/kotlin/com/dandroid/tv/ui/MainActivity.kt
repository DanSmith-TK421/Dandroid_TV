package com.dandroid.tv.ui

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.dandroid.tv.R
import com.dandroid.tv.camera.BabyWatchService
import com.dandroid.tv.camera.BabyWatchState
import com.dandroid.tv.camera.CameraPipState
import com.dandroid.tv.camera.DoorbellWatchService
import com.dandroid.tv.camera.DoorbellWatchState
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.LaunchTarget
import com.dandroid.tv.data.LauncherStateBus
import com.dandroid.tv.data.NetworkState
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.NetworkTransport
import com.dandroid.tv.data.RecentAppsStore
import com.dandroid.tv.data.ResolvedPalette
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.data.TileLayoutStore
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.data.WeatherClient
import com.dandroid.tv.data.WeatherLocation
import com.dandroid.tv.data.WeatherSnapshot
import com.dandroid.tv.data.WeatherStore
import com.dandroid.tv.databinding.ActivityMainBinding
import com.dandroid.tv.model.DockTileItem
import com.dandroid.tv.model.InstalledApp
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.tado.TadoBoilerStatus
import com.dandroid.tv.tado.TadoClient
import com.dandroid.tv.tado.TadoStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Dandroid TV home launcher implementing unified 6-column Apple tvOS tiles across both Dock
 * and sliding App Drawer, live D-pad tile reordering, a translucent floating Quick Sidebar
 * (Quick Controls + Recent Apps), and the 2x2 Settings/Wallpapers overlays.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var appCatalogRepository: AppCatalogRepository
    private lateinit var networkStatusMonitor: NetworkStatusMonitor
    private lateinit var wallpaperStore: WallpaperStore
    private lateinit var tileLayoutStore: TileLayoutStore
    private lateinit var recentAppsStore: RecentAppsStore
    private lateinit var weatherStore: WeatherStore
    private lateinit var cameraStore: CameraStore
    private lateinit var smartDeviceStore: SmartDeviceStore
    private lateinit var tadoStore: TadoStore
    private val weatherClient = WeatherClient()
    private val weatherExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dandroid-weather").apply { isDaemon = true }
    }
    private val tadoExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dandroid-tado-main").apply { isDaemon = true }
    }
    private val pipStateListener: (CameraPipState.Snapshot) -> Unit = { _ ->
        updateHomeChipLabel()
    }
    private val watchStateListener: (BabyWatchState.Snapshot) -> Unit = { _ ->
        updateHomeChipLabel()
    }
    private val doorbellStateListener: (DoorbellWatchState.Snapshot) -> Unit = { _ ->
        updateHomeChipLabel()
    }
    private val busTadoListener: () -> Unit = { applyTadoState() }
    private val busWallpaperListener: () -> Unit = {
        applyWallpaperConfig(wallpaperStore.getConfig())
    }
    private val busTilesListener: () -> Unit = { rebindTileLists() }
    private val busThemeListener: () -> Unit = { syncThemeIfChanged() }
    private val timeTickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            syncThemeIfChanged()
        }
    }

    internal lateinit var wallpaperController: WallpaperController
        private set
    internal lateinit var dockController: DockController
        private set
    internal lateinit var appDrawerController: AppDrawerController
        private set

    internal var isAppDrawerExpanded: Boolean = false
        private set

    private var currentWallpaperConfig: WallpaperConfig = WallpaperConfig()
    private var currentVpnActive: Boolean = false
    private var appliedPalette: ResolvedPalette = ResolvedPalette.SONATA
    private var isTimeTickReceiverRegistered: Boolean = false
    private var activeAppDialog: AlertDialog? = null
    private var isClosingOverlays: Boolean = false
    private var isClosingSidebar: Boolean = false
    private var reopenSettingsAfterWallpapers: Boolean = false
    private val drawerInterpolator = DecelerateInterpolator()

    override fun onCreate(savedInstanceState: Bundle?) {
        val activePalette = ThemeStore(applicationContext).resolveActivePalette()
        setTheme(activePalette.themeResId)
        appliedPalette = activePalette
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        appCatalogRepository = AppCatalogRepository(
            pm = packageManager,
            lunaFallbackEnabled = isLunaFallbackEnabled(),
            selfPackageName = packageName
        )
        networkStatusMonitor = NetworkStatusMonitor(applicationContext)
        wallpaperStore = WallpaperStore(applicationContext)
        tileLayoutStore = TileLayoutStore(applicationContext)
        recentAppsStore = RecentAppsStore(applicationContext)
        weatherStore = WeatherStore(applicationContext)
        cameraStore = CameraStore(applicationContext)
        smartDeviceStore = SmartDeviceStore(applicationContext)
        tadoStore = TadoStore(applicationContext)

        wallpaperController = WallpaperController(
            primaryView = binding.wallpaperPrimary,
            secondaryView = binding.wallpaperSecondary,
            wallpaperStore = wallpaperStore
        )

        dockController = DockController(
            container = binding.dockContainer,
            pm = packageManager,
            onItemClick = ::launchDockTile,
            onItemLongPress = ::showDockTileActionsDialog,
            onMoveDown = { col -> expandAppDrawer(col) },
            onOpenSidebar = { openQuickSidebar() },
            onMoveReorder = { from, to ->
                tileLayoutStore.moveDockItem(from, to)
            },
            onMoveModeChanged = ::handleMoveModeUi
        )

        appDrawerController = AppDrawerController(
            scrollView = binding.appDrawerScroll,
            grid = binding.appDrawerGrid,
            pm = packageManager,
            catalog = appCatalogRepository,
            onAppClick = ::launchInstalledApp,
            onAppLongPress = ::showDrawerAppActionsDialog,
            onCollapseToDock = { collapseAppDrawer(focusDock = true) },
            onOpenSidebar = { openQuickSidebar() },
            onMoveReorder = { _, _ ->
                tileLayoutStore.saveDrawerOrderKeys(
                    appDrawerController.currentApps().map { it.packageName }
                )
            },
            onMoveModeChanged = ::handleMoveModeUi
        )

        val initialNetworkState = networkStatusMonitor.currentState()
        currentVpnActive = initialNetworkState.vpnActive
        rebindTileLists()
        applyNetworkState(initialNetworkState)

        applyWallpaperConfig(wallpaperStore.getConfig())
        renderWeather()
        applyTadoState()
        positionCollapsedSheetImmediate()
        binding.homeContent.post {
            if (!isAppDrawerExpanded) {
                positionCollapsedSheetImmediate()
            }
        }

        binding.brandLockup.setOnClickListener { openQuickSidebar() }
        binding.heatingPill.setOnClickListener { openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HEATING_ONLY) }
        binding.vpnPill.setOnClickListener { openSurfsharkVpn() }
        binding.homeChipSlot.setOnClickListener { openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HUB) }
        binding.inputsChip.setOnClickListener { launchTvInputs() }
        binding.settingsChip.setOnClickListener { openSettingsOverlay() }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val overlayChildren = (0 until binding.overlayHost.childCount)
                        .map { binding.overlayHost.getChildAt(it) }
                    val wallpaperOverlay = overlayChildren
                        .filterIsInstance<WallpaperOverlayView>()
                        .firstOrNull()
                    val smartHomeOverlay = overlayChildren
                        .filterIsInstance<SmartHomeOverlayView>()
                        .firstOrNull()
                    when {
                        dockController.isMoveMode -> dockController.exitMoveMode()
                        appDrawerController.isMoveMode -> appDrawerController.exitMoveMode()
                        wallpaperOverlay != null && wallpaperOverlay.isQrModalVisible() ->
                            wallpaperOverlay.closeQrModal()
                        smartHomeOverlay != null && smartHomeOverlay.isQrModalVisible() ->
                            smartHomeOverlay.closeQrModal()
                        wallpaperOverlay != null && reopenSettingsAfterWallpapers ->
                            wallpaperOverlay.close()
                        binding.overlayHost.visibility == View.VISIBLE ->
                            closeActiveOverlays()
                        binding.sidebarHost.visibility == View.VISIBLE ->
                            closeQuickSidebar()
                        isAppDrawerExpanded ->
                            collapseAppDrawer(focusDock = true)
                        binding.brandLockup.isFocused ||
                            binding.heatingPill.isFocused ||
                            binding.vpnPill.isFocused ||
                            binding.homeChipSlot.isFocused ||
                            binding.inputsChip.isFocused ||
                            binding.settingsChip.isFocused ->
                            dockController.focusLastOrDefault()
                        // Home launcher ignores Back at root dock level.
                    }
                }
            }
        )

        dockController.focusDefault()
        binding.root.post { handleShortcutIntent(intent) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleShortcutIntent(intent)) return
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            exitAnyMoveMode()
            closeActiveOverlays()
            closeQuickSidebar(restoreFocus = false)
            collapseAppDrawer(focusDock = false)
            dockController.focusDefault()
        }
    }

    override fun onStart() {
        super.onStart()
        syncThemeIfChanged()
        applyNetworkState(networkStatusMonitor.currentState())
        networkStatusMonitor.registerListener(::applyNetworkState)
        rebindTileLists()

        val latestConfig = wallpaperStore.getConfig()
        if (latestConfig != currentWallpaperConfig) {
            applyWallpaperConfig(latestConfig)
        } else {
            wallpaperController.startRotation()
            updateDateSubtitle()
        }
        refreshWeatherIfNeeded(force = false)
        applyTadoState()
        refreshTadoIfNeeded(force = false)
        CameraPipState.registerListener(pipStateListener)
        BabyWatchState.registerListener(watchStateListener)
        DoorbellWatchState.registerListener(doorbellStateListener)
        LauncherStateBus.registerTadoListener(busTadoListener)
        LauncherStateBus.registerWallpaperListener(busWallpaperListener)
        LauncherStateBus.registerTilesListener(busTilesListener)
        LauncherStateBus.registerThemeListener(busThemeListener)
        if (!isTimeTickReceiverRegistered) {
            registerReceiver(timeTickReceiver, IntentFilter(Intent.ACTION_TIME_TICK))
            isTimeTickReceiverRegistered = true
        }
        ensureBabyWatchIfEnabled()
        ensureDoorbellWatchIfEnabled()
    }

    override fun onResume() {
        super.onResume()
        // Intentionally preserve focus state on Instant On standby wake / task switch back.
    }

    override fun onStop() {
        if (isTimeTickReceiverRegistered) {
            runCatching { unregisterReceiver(timeTickReceiver) }
            isTimeTickReceiverRegistered = false
        }
        LauncherStateBus.unregisterThemeListener(busThemeListener)
        LauncherStateBus.unregisterTilesListener(busTilesListener)
        LauncherStateBus.unregisterWallpaperListener(busWallpaperListener)
        LauncherStateBus.unregisterTadoListener(busTadoListener)
        DoorbellWatchState.unregisterListener(doorbellStateListener)
        BabyWatchState.unregisterListener(watchStateListener)
        CameraPipState.unregisterListener(pipStateListener)
        networkStatusMonitor.unregisterListener()
        wallpaperController.stopRotation()
        exitAnyMoveMode()
        closeActiveOverlays()
        closeQuickSidebar(restoreFocus = false)
        super.onStop()
    }

    override fun onDestroy() {
        weatherExecutor.shutdownNow()
        tadoExecutor.shutdownNow()
        isClosingOverlays = true
        isClosingSidebar = true
        try {
            closeMountedOverlayChildren()
            closeMountedSidebarChildren()
        } finally {
            isClosingOverlays = false
            isClosingSidebar = false
        }
        wallpaperController.release()
        super.onDestroy()
    }

    internal fun applyWallpaperConfig(config: WallpaperConfig) {
        currentWallpaperConfig = config
        wallpaperController.applyConfig(config)
        updateDateSubtitle()
    }

    internal fun rebindTileLists() {
        val dockKeys = tileLayoutStore.getDockKeys()
        val dockItems = appCatalogRepository.resolveDockItems(dockKeys)
        val drawerApps = appCatalogRepository.resolveDrawerApps(
            pinnedDockKeys = dockKeys.toSet(),
            customOrder = tileLayoutStore.getDrawerOrderKeys()
        )
        dockController.bind(dockItems, currentVpnActive)
        appDrawerController.bind(drawerApps, currentVpnActive)
    }

    internal fun expandAppDrawer(preferredColumn: Int = 0) {
        if (binding.overlayHost.visibility == View.VISIBLE ||
            binding.sidebarHost.visibility == View.VISIBLE ||
            appDrawerController.tileCount() == 0
        ) {
            return
        }
        isAppDrawerExpanded = true
        appDrawerController.setDrawerFocusable(true)

        binding.drawerBackdropScrim.animate().cancel()
        binding.drawerBackdropScrim.visibility = View.VISIBLE
        binding.drawerBackdropScrim.animate()
            .alpha(1.0f)
            .setDuration(DRAWER_ANIM_MS)
            .setInterpolator(drawerInterpolator)
            .start()

        binding.centerClockContainer.animate().cancel()
        binding.centerClockContainer.animate()
            .alpha(0.0f)
            .setDuration(CLOCK_FADE_MS)
            .setInterpolator(drawerInterpolator)
            .start()

        binding.dockAndDrawerSheet.animate().cancel()
        binding.dockAndDrawerSheet.animate()
            .translationY(0f)
            .setDuration(DRAWER_ANIM_MS)
            .setInterpolator(drawerInterpolator)
            .start()

        appDrawerController.focusRowZeroColumn(preferredColumn)
    }

    internal fun collapseAppDrawer(focusDock: Boolean = true) {
        if (!isAppDrawerExpanded) return
        appDrawerController.exitMoveMode()
        isAppDrawerExpanded = false
        appDrawerController.setDrawerFocusable(false)
        binding.appDrawerScroll.scrollTo(0, 0)

        binding.drawerBackdropScrim.animate().cancel()
        binding.drawerBackdropScrim.animate()
            .alpha(0.0f)
            .setDuration(DRAWER_ANIM_MS)
            .setInterpolator(drawerInterpolator)
            .withEndAction {
                if (!isAppDrawerExpanded) {
                    binding.drawerBackdropScrim.visibility = View.GONE
                }
            }
            .start()

        binding.centerClockContainer.animate().cancel()
        binding.centerClockContainer.animate()
            .alpha(1.0f)
            .setDuration(DRAWER_ANIM_MS)
            .setInterpolator(drawerInterpolator)
            .start()

        val collapsedY = collapsedSheetOffsetPx()
        binding.dockAndDrawerSheet.animate().cancel()
        binding.dockAndDrawerSheet.animate()
            .translationY(collapsedY)
            .setDuration(DRAWER_ANIM_MS)
            .setInterpolator(drawerInterpolator)
            .start()

        if (focusDock) {
            dockController.focusLastOrDefault()
        }
    }

    internal fun openQuickSidebar() {
        if (binding.overlayHost.visibility == View.VISIBLE || binding.sidebarHost.visibility == View.VISIBLE) {
            return
        }
        exitAnyMoveMode()
        activeAppDialog?.dismiss()
        activeAppDialog = null

        val sidebar = QuickSidebarView(this)
        binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        binding.sidebarHost.removeAllViews()
        binding.sidebarHost.addView(sidebar)
        binding.sidebarHost.visibility = View.VISIBLE

        sidebar.open(
            catalog = appCatalogRepository,
            recentAppsStore = recentAppsStore,
            vpnActive = currentVpnActive,
            onInputs = ::launchTvInputs,
            onSmartDevices = { openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.SMART_DEVICES_ONLY) },
            onHeating = { openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HEATING_ONLY) },
            onCameras = { openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.CAMERAS_ONLY) },
            onWallpapers = { openWallpapersOverlay(returnToSettings = false) },
            onVpn = ::openSurfsharkVpn,
            onAmbient = ::launchAmbientMode,
            onSettings = ::openSettingsOverlay,
            onLaunchRecent = ::launchInstalledApp,
            onClose = { closeQuickSidebar(restoreFocus = true) }
        )
    }

    internal fun closeQuickSidebar(restoreFocus: Boolean = true) {
        if (isClosingSidebar) return
        isClosingSidebar = true
        try {
            val hadFocus = binding.sidebarHost.hasFocus()
            closeMountedSidebarChildren()
            binding.sidebarHost.visibility = View.GONE
            if (binding.overlayHost.visibility != View.VISIBLE) {
                binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            }
            if (restoreFocus && binding.overlayHost.visibility != View.VISIBLE) {
                val focus = currentFocus
                if (hadFocus || focus == null || !focus.isShown) {
                    if (isAppDrawerExpanded) {
                        appDrawerController.focusRowZeroColumn(0)
                    } else {
                        dockController.focusLastOrDefault()
                    }
                }
            }
        } finally {
            isClosingSidebar = false
        }
    }

    internal fun closeActiveOverlays() {
        if (isClosingOverlays) return
        reopenSettingsAfterWallpapers = false
        isClosingOverlays = true
        try {
            activeAppDialog?.dismiss()
            activeAppDialog = null

            val focusWasInOverlay = binding.overlayHost.hasFocus()
            closeMountedOverlayChildren()
            binding.overlayHost.visibility = View.GONE
            binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS

            val focus = currentFocus
            if (focusWasInOverlay || focus == null || !focus.isShown) {
                if (isAppDrawerExpanded) {
                    appDrawerController.focusRowZeroColumn(0)
                } else {
                    dockController.focusLastOrDefault()
                }
            }
        } finally {
            isClosingOverlays = false
        }
    }

    internal fun openWallpapersOverlay(returnToSettings: Boolean = false) {
        closeQuickSidebar(restoreFocus = false)
        reopenSettingsAfterWallpapers = returnToSettings
        val overlay = WallpaperOverlayView(this)
        mountOverlay(overlay)
        overlay.open(
            store = wallpaperStore,
            networkMonitor = networkStatusMonitor,
            onConfigChanged = ::applyWallpaperConfig,
            onClose = {
                if (reopenSettingsAfterWallpapers && !isClosingOverlays) {
                    reopenSettingsAfterWallpapers = false
                    openSettingsOverlay()
                } else {
                    closeActiveOverlays()
                }
            }
        )
    }

    internal fun openSettingsOverlay() {
        closeQuickSidebar(restoreFocus = false)
        reopenSettingsAfterWallpapers = false
        val overlay = SettingsOverlayView(this)
        mountOverlay(overlay)
        overlay.open(
            catalog = appCatalogRepository,
            networkMonitor = networkStatusMonitor,
            wallpaperStore = wallpaperStore,
            inputsComponent = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT,
            onOpenWallpapers = { openWallpapersOverlay(returnToSettings = true) },
            onThemeChanged = { syncThemeIfChanged() },
            onConfigureWeather = ::showWeatherLocationDialog,
            onResetTileOrder = {
                tileLayoutStore.resetDefaults()
                rebindTileLists()
            },
            onClose = ::closeActiveOverlays
        )
    }

    internal fun openSmartHomeOverlay(
        mode: SmartHomeOverlayView.SmartHomeMode = SmartHomeOverlayView.SmartHomeMode.HUB
    ) {
        closeQuickSidebar(restoreFocus = false)
        reopenSettingsAfterWallpapers = false
        val overlay = SmartHomeOverlayView(this)
        mountOverlay(overlay)
        overlay.open(
            store = cameraStore,
            monitor = networkStatusMonitor,
            onClose = ::closeActiveOverlays,
            smartDeviceStore = smartDeviceStore,
            mode = mode,
            tadoStore = tadoStore,
            onTadoUpdated = { applyTadoState() }
        )
    }

    private fun handleShortcutIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        val isKnown = action == ACTION_OPEN_SMART_HOME ||
            action == ACTION_OPEN_SMART_DEVICES ||
            action == ACTION_OPEN_HEATING ||
            action == ACTION_OPEN_CAMERAS ||
            action == ACTION_OPEN_WALLPAPERS ||
            action == ACTION_OPEN_SETTINGS ||
            action == ACTION_OPEN_SIDEBAR
        if (!isKnown) return false
        intent.action = null

        val existingSmartHome = binding.overlayHost.visibility == View.VISIBLE &&
            (0 until binding.overlayHost.childCount).any {
                binding.overlayHost.getChildAt(it) is SmartHomeOverlayView
            }
        if (action == ACTION_OPEN_SMART_HOME && existingSmartHome) {
            closeActiveOverlays()
            return true
        }

        exitAnyMoveMode()
        closeActiveOverlays()
        closeQuickSidebar(restoreFocus = false)
        collapseAppDrawer(focusDock = false)

        when (action) {
            ACTION_OPEN_SMART_HOME -> openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HUB)
            ACTION_OPEN_SMART_DEVICES -> openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.SMART_DEVICES_ONLY)
            ACTION_OPEN_HEATING -> openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.HEATING_ONLY)
            ACTION_OPEN_CAMERAS -> openSmartHomeOverlay(SmartHomeOverlayView.SmartHomeMode.CAMERAS_ONLY)
            ACTION_OPEN_WALLPAPERS -> openWallpapersOverlay(returnToSettings = false)
            ACTION_OPEN_SETTINGS -> openSettingsOverlay()
            ACTION_OPEN_SIDEBAR -> openQuickSidebar()
        }
        return true
    }

    private fun updateHomeChipLabel() {
        binding.homeChipSlot.setText(R.string.chip_home)
    }

    private fun syncThemeIfChanged() {
        val nextPalette = ThemeStore(applicationContext).resolveActivePalette()
        if (nextPalette != appliedPalette && !isFinishing && !isDestroyed) {
            recreate()
        }
    }

    internal fun applyTadoState() {
        if (!tadoStore.isLinked()) {
            binding.heatingPill.visibility = View.GONE
            binding.brandLockup.nextFocusRightId = R.id.vpnPill
            binding.vpnPill.nextFocusLeftId = R.id.brandLockup
            renderWeather()
            return
        }

        binding.heatingPill.visibility = View.VISIBLE
        binding.brandLockup.nextFocusRightId = R.id.heatingPill
        binding.vpnPill.nextFocusLeftId = R.id.heatingPill

        val warmColor = ThemeStore.resolveAttrColor(this, R.attr.dandroidStatusWarm, R.color.heating_amber_text)
        val primaryTextColor = ThemeStore.resolveAttrColor(this, R.attr.dandroidTextPrimary, R.color.text_primary_light)
        val status = tadoStore.getCachedSnapshot()?.boilerStatus ?: TadoBoilerStatus.OFF
        when (status) {
            TadoBoilerStatus.HEATING_ON -> {
                binding.heatingPill.setBackgroundResource(R.drawable.bg_heating_pill_on)
                binding.heatingPillDot.alpha = 1.0f
                binding.heatingPillText.setText(R.string.heating_on)
                binding.heatingPillText.setTextColor(warmColor)
            }

            TadoBoilerStatus.HOT_WATER_ON -> {
                binding.heatingPill.setBackgroundResource(R.drawable.bg_heating_pill_on)
                binding.heatingPillDot.alpha = 1.0f
                binding.heatingPillText.setText(R.string.hot_water_on)
                binding.heatingPillText.setTextColor(warmColor)
            }

            TadoBoilerStatus.OFF -> {
                binding.heatingPill.setBackgroundResource(R.drawable.bg_vpn_pill_off)
                binding.heatingPillDot.alpha = 0.35f
                binding.heatingPillText.setText(R.string.heating_off)
                binding.heatingPillText.setTextColor(primaryTextColor)
            }
        }
        renderWeather()
    }

    internal fun refreshTadoIfNeeded(force: Boolean = false) {
        if (!tadoStore.isLinked()) return
        if (!force && tadoStore.isCacheFresh(TadoStore.AUTO_REFRESH_INTERVAL_MS)) {
            return
        }
        try {
            tadoExecutor.execute {
                val result = TadoClient.refreshZoneStates(tadoStore, ignoreFreshness = force)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (result.isSuccess) {
                        applyTadoState()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Activity shutting down.
        }
    }

    private fun ensureBabyWatchIfEnabled() {
        val watchConfig = cameraStore.getWatchConfig()
        if (watchConfig.enabled &&
            !BabyWatchState.current.isWatching &&
            cameraStore.getCameras().isNotEmpty() &&
            Settings.canDrawOverlays(this)
        ) {
            BabyWatchService.start(this)
        }
    }

    private fun ensureDoorbellWatchIfEnabled() {
        val dbConfig = cameraStore.getDoorbellWatchConfig()
        val cameras = cameraStore.getCameras()
        val hasDoorbell = dbConfig.doorbellCameraId?.let { id -> cameras.any { it.id == id } } == true ||
            cameras.any { it.isDoorbell() }
        if (dbConfig.enabled &&
            !DoorbellWatchState.current.isWatching &&
            hasDoorbell &&
            Settings.canDrawOverlays(this)
        ) {
            DoorbellWatchService.start(this)
        }
    }

    internal fun renderWeather() {
        val location = weatherStore.getLocation()
        val selectedRoom = if (::tadoStore.isInitialized && tadoStore.isLinked()) {
            tadoStore.getCachedSnapshot()?.roomById(tadoStore.getSelectedRoomZoneId())
        } else {
            null
        }
        val insideTemp = selectedRoom?.insideTempC
        val hasIndoor = insideTemp != null
        val hasOutdoor = location != null

        if (!hasIndoor && !hasOutdoor) {
            binding.weatherPill.visibility = View.GONE
            return
        }

        binding.weatherPill.visibility = View.VISIBLE
        if (insideTemp != null) {
            binding.weatherIndoorGroup.visibility = View.VISIBLE
            binding.weatherIndoorText.text = "${String.format(Locale.UK, "%.1f", insideTemp)}°"
        } else {
            binding.weatherIndoorGroup.visibility = View.GONE
        }

        binding.weatherDivider.visibility = if (hasIndoor && hasOutdoor) View.VISIBLE else View.GONE

        if (location != null) {
            binding.weatherOutdoorGroup.visibility = View.VISIBLE
            val snapshot = weatherStore.getCachedSnapshot()
            if (snapshot != null) {
                binding.weatherIcon.setImageResource(
                    WeatherClient.iconResForWeatherCode(snapshot.weatherCode, snapshot.isDay)
                )
                binding.weatherText.text = "${snapshot.tempC.roundToInt()}°"
                if (snapshot.rainChancePct != null) {
                    binding.weatherRainGroup.visibility = View.VISIBLE
                    binding.weatherRainText.text = "${snapshot.rainChancePct}%"
                } else {
                    binding.weatherRainGroup.visibility = View.GONE
                }
            } else {
                binding.weatherIcon.setImageResource(R.drawable.ic_weather_partly_cloudy)
                binding.weatherText.text = location.name
                binding.weatherRainGroup.visibility = View.GONE
            }
        } else {
            binding.weatherOutdoorGroup.visibility = View.GONE
        }
    }

    internal fun refreshWeatherIfNeeded(force: Boolean = false) {
        val location = weatherStore.getLocation()
        if (location == null) {
            renderWeather()
            return
        }
        val cached = weatherStore.getCachedSnapshot()
        if (!force && weatherStore.isCacheFresh() && cached?.rainChancePct != null) {
            renderWeather()
            return
        }
        renderWeather()
        try {
            weatherExecutor.execute {
                val snapshot = weatherClient.fetchCurrentWeather(location.latitude, location.longitude)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (snapshot != null) {
                        weatherStore.saveSnapshot(snapshot)
                        renderWeather()
                    } else if (force) {
                        Toast.makeText(this, R.string.weather_fetch_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Activity shutting down.
        }
    }

    private fun showWeatherLocationDialog() {
        val presets = listOf(
            WeatherLocation("London", 51.5072, -0.1276),
            WeatherLocation("Belfast", 54.5973, -5.9301),
            WeatherLocation("Dublin", 53.3498, -6.2603),
            WeatherLocation("New York", 40.7128, -74.0060),
            WeatherLocation("Tokyo", 35.6762, 139.6503)
        )
        val labels = mutableListOf(getString(R.string.weather_search_city))
        val actions = mutableListOf<() -> Unit>({ showWeatherSearchDialog() })

        for (preset in presets) {
            labels += preset.name
            actions += {
                weatherStore.saveLocation(preset)
                refreshWeatherIfNeeded(force = true)
                Toast.makeText(
                    this,
                    getString(R.string.weather_updated_fmt, preset.name),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        labels += getString(R.string.weather_hide)
        actions += {
            weatherStore.clearLocation()
            renderWeather()
            Toast.makeText(this, R.string.weather_cleared, Toast.LENGTH_SHORT).show()
        }

        showActionsAlertDialog(getString(R.string.weather_dialog_title), labels, actions)
    }

    private fun showWeatherSearchDialog() {
        val dp18 = AppTileRenderer.dpToPx(this, 18f).toInt()
        val input = EditText(this).apply {
            hint = getString(R.string.weather_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine(true)
            setTextColor(ThemeStore.resolveAttrColor(this@MainActivity, R.attr.dandroidTextPrimary, R.color.text_primary_light))
            setHintTextColor(ThemeStore.resolveAttrColor(this@MainActivity, R.attr.dandroidTextMuted, R.color.text_muted_light))
        }
        val wrapper = android.widget.FrameLayout(this).apply {
            setPadding(dp18, dp18 / 2, dp18, 0)
            addView(input)
        }

        activeAppDialog?.dismiss()
        activeAppDialog = AlertDialog.Builder(this, ThemeStore.resolveDialogTheme(this))
            .setTitle(R.string.weather_search_city)
            .setView(wrapper)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val query = input.text?.toString()?.trim().orEmpty()
                if (query.isEmpty()) return@setPositiveButton
                Toast.makeText(this, R.string.weather_searching, Toast.LENGTH_SHORT).show()
                try {
                    weatherExecutor.execute {
                        val results = weatherClient.searchCities(query)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (results.isEmpty()) {
                                Toast.makeText(this, R.string.weather_no_results, Toast.LENGTH_SHORT).show()
                                return@runOnUiThread
                            }
                            val resultLabels = results.map { it.displayLabel() }
                            val resultActions = results.map { chosen ->
                                {
                                    val loc = WeatherLocation(chosen.name, chosen.latitude, chosen.longitude)
                                    weatherStore.saveLocation(loc)
                                    refreshWeatherIfNeeded(force = true)
                                    Toast.makeText(
                                        this,
                                        getString(R.string.weather_updated_fmt, chosen.name),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            showActionsAlertDialog(getString(R.string.weather_dialog_title), resultLabels, resultActions)
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // Activity shutting down.
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { activeAppDialog = null }
            .show()
    }

    private fun handleMoveModeUi(active: Boolean) {
        binding.moveModeBanner.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun exitAnyMoveMode() {
        dockController.exitMoveMode()
        appDrawerController.exitMoveMode()
    }

    private fun positionCollapsedSheetImmediate() {
        appDrawerController.setDrawerFocusable(false)
        binding.dockAndDrawerSheet.translationY = collapsedSheetOffsetPx()
        binding.centerClockContainer.alpha = 1.0f
        binding.drawerBackdropScrim.alpha = 0.0f
        binding.drawerBackdropScrim.visibility = View.GONE
    }

    private fun collapsedSheetOffsetPx(): Float {
        val density = resources.displayMetrics.density
        val containerHeight = binding.homeContent.height.takeIf { it > 0 }?.toFloat()
            ?: (DEFAULT_TV_HEIGHT_DP * density)
        val sheetTopPad = binding.dockAndDrawerSheet.paddingTop.takeIf { it > 0 }?.toFloat()
            ?: (SHEET_TOP_PAD_DP * density)
        val dockHeight = binding.dockContainer.height.takeIf { it > 0 }?.toFloat()
            ?: (ESTIMATED_DOCK_HEIGHT_DP * density)
        val drawerMarginTop = (binding.appDrawerScroll.layoutParams as? ViewGroup.MarginLayoutParams)
            ?.topMargin?.toFloat() ?: (DRAWER_TOP_MARGIN_DP * density)
        val drawerTopPad = binding.appDrawerGrid.paddingTop.takeIf { it > 0 }?.toFloat()
            ?: (DRAWER_SCROLL_TOP_PAD_DP * density)
        val peekPx = DRAWER_PEEK_DP * density
        return (containerHeight - (sheetTopPad + dockHeight + drawerMarginTop + drawerTopPad + peekPx))
            .coerceAtLeast(0f)
    }

    private fun closeMountedSidebarChildren() {
        for (i in 0 until binding.sidebarHost.childCount) {
            (binding.sidebarHost.getChildAt(i) as? QuickSidebarView)?.close()
        }
        binding.sidebarHost.removeAllViews()
    }

    private fun closeMountedOverlayChildren() {
        for (i in 0 until binding.overlayHost.childCount) {
            when (val child = binding.overlayHost.getChildAt(i)) {
                is WallpaperOverlayView -> child.close()
                is SettingsOverlayView -> child.close()
                is SmartHomeOverlayView -> child.close()
            }
        }
        binding.overlayHost.removeAllViews()
    }

    private fun mountOverlay(overlayView: View) {
        activeAppDialog?.dismiss()
        activeAppDialog = null

        val wasClosing = isClosingOverlays
        isClosingOverlays = true
        try {
            closeMountedOverlayChildren()
        } finally {
            isClosingOverlays = wasClosing
        }

        binding.homeContent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        binding.overlayHost.addView(overlayView)
        binding.overlayHost.visibility = View.VISIBLE
    }

    private fun launchDockTile(item: DockTileItem) {
        when (val target = appCatalogRepository.resolveTileLaunchTarget(item)) {
            is LaunchTarget.PackageIntent -> {
                recentAppsStore.recordLaunch(target.packageName)
                startActivitySafe(target.intent, item.title)
            }
            is LaunchTarget.WebFallback -> {
                val fallbackIntent = Intent(this, LunaFallbackActivity::class.java)
                    .putExtra(LunaFallbackActivity.EXTRA_URL, target.url)
                startActivitySafe(fallbackIntent, item.title)
            }
            is LaunchTarget.MissingApp -> {
                val msg = getString(R.string.msg_missing_app_fmt, item.title, target.primaryPackageId)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchInstalledApp(app: InstalledApp) {
        val intent = appCatalogRepository.findLaunchIntentForPackage(app.packageName)
        if (intent != null) {
            recentAppsStore.recordLaunch(app.packageName)
            startActivitySafe(intent, app.label)
        } else {
            val spec = appCatalogRepository.findSpecForPackage(app.packageName)
            if (spec != null && isLunaFallbackEnabled() && !spec.fallbackUrl.isNullOrBlank()) {
                val fallbackIntent = Intent(this, LunaFallbackActivity::class.java)
                    .putExtra(LunaFallbackActivity.EXTRA_URL, spec.fallbackUrl)
                startActivitySafe(fallbackIntent, app.label)
                return
            }
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, app.label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun openSurfsharkVpn() {
        val intent = appCatalogRepository.findLaunchIntentForPackage(AppCatalogRepository.SURFSHARK_PACKAGE)
        if (intent != null) {
            recentAppsStore.recordLaunch(AppCatalogRepository.SURFSHARK_PACKAGE)
            startActivitySafe(intent, getString(R.string.sidebar_vpn))
        } else {
            val playIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=${AppCatalogRepository.SURFSHARK_PACKAGE}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (playIntent.resolveActivity(packageManager) != null) {
                startActivitySafe(playIntent, getString(R.string.sidebar_vpn))
            } else {
                Toast.makeText(
                    this,
                    getString(R.string.msg_missing_app_fmt, "Surfshark", AppCatalogRepository.SURFSHARK_PACKAGE),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun launchTvInputs() {
        val intent = appCatalogRepository.resolveTvInputsIntent()
        if (intent != null) {
            startActivitySafe(intent, getString(R.string.chip_inputs))
        } else {
            Toast.makeText(this, R.string.msg_inputs_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchAmbientMode() {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.android.systemui", "com.android.systemui.Somnambulator"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_DREAM_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            if (intent.resolveActivity(packageManager) != null) {
                startActivitySafe(intent, getString(R.string.sidebar_ambient))
                return
            }
        }
        Toast.makeText(this, R.string.msg_ambient_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun startActivitySafe(intent: Intent, label: String) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: SecurityException) {
            Toast.makeText(
                this,
                getString(R.string.msg_launch_failed_fmt, label),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun showDockTileActionsDialog(index: Int, item: DockTileItem) {
        val labels = mutableListOf(
            getString(R.string.action_launch),
            getString(R.string.action_move_tile)
        )
        val actions = mutableListOf<() -> Unit>(
            { launchDockTile(item) },
            { dockController.startMoveMode(index) }
        )

        val dockCount = tileLayoutStore.getDockKeys().size
        if (dockCount > 1) {
            labels += getString(R.string.action_remove_from_dock)
            actions += {
                tileLayoutStore.removeFromDock(item.packageName)
                rebindTileLists()
                dockController.focusIndex((index - 1).coerceAtLeast(0))
            }
        }

        val candidates = item.spec?.candidatePackages ?: listOf(item.packageName)
        appendPackageInfoActions(item.title, findInstalledPackageInfo(candidates), labels, actions)
        showActionsAlertDialog(item.title, labels, actions)
    }

    private fun showDrawerAppActionsDialog(index: Int, app: InstalledApp) {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        labels += getString(R.string.action_launch)
        actions += { launchInstalledApp(app) }

        val currentDockKeys = tileLayoutStore.getDockKeys()
        if (currentDockKeys.size < TileLayoutStore.MAX_DOCK_SLOTS) {
            labels += getString(R.string.action_pin_to_dock)
            actions += {
                tileLayoutStore.pinToDock(app.packageName)
                rebindTileLists()
                if (isAppDrawerExpanded) {
                    appDrawerController.focusIndex(index.coerceAtMost(appDrawerController.tileCount() - 1))
                }
            }
        } else {
            labels += getString(R.string.action_pin_to_dock)
            actions += {
                showSwapDockSlotDialog(app, index)
            }
        }

        labels += getString(R.string.action_move_tile)
        actions += { appDrawerController.startMoveMode(index) }

        if (index > 0) {
            labels += getString(R.string.action_move_to_top)
            actions += {
                tileLayoutStore.moveDrawerItemToTop(appDrawerController.currentApps(), app.packageName)
                rebindTileLists()
                appDrawerController.focusRowZeroColumn(0)
            }
        }

        appendPackageInfoActions(
            title = app.label,
            installedInfo = findInstalledPackageInfo(listOf(app.packageName)),
            labels = labels,
            actions = actions
        )
        showActionsAlertDialog(app.label, labels, actions)
    }

    private fun showSwapDockSlotDialog(app: InstalledApp, drawerIndex: Int) {
        val dockItems = appCatalogRepository.resolveDockItems(tileLayoutStore.getDockKeys())
        val labels = dockItems.mapIndexed { slotIdx, dockItem ->
            getString(R.string.action_swap_dock_slot_fmt, slotIdx + 1, dockItem.title)
        }.toTypedArray()

        activeAppDialog?.dismiss()
        activeAppDialog = AlertDialog.Builder(this, ThemeStore.resolveDialogTheme(this))
            .setTitle("${app.label} → Dock")
            .setItems(labels) { _, slotIndex ->
                tileLayoutStore.pinToDock(app.packageName, replaceSlotIndex = slotIndex)
                rebindTileLists()
                if (isAppDrawerExpanded) {
                    appDrawerController.focusIndex(drawerIndex.coerceAtMost((appDrawerController.tileCount() - 1).coerceAtLeast(0)))
                }
            }
            .setOnDismissListener { activeAppDialog = null }
            .show()
    }

    private fun appendPackageInfoActions(
        title: String,
        installedInfo: ApplicationInfo?,
        labels: MutableList<String>,
        actions: MutableList<() -> Unit>
    ) {
        if (installedInfo == null) return
        val installedPkg = installedInfo.packageName
        labels += getString(R.string.action_app_info)
        actions += {
            val infoIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", installedPkg, null)
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySafe(infoIntent, title)
        }

        val isSystemApp = (installedInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        if (!isSystemApp) {
            labels += getString(R.string.action_uninstall)
            actions += {
                val uninstallIntent = Intent(
                    Intent.ACTION_DELETE,
                    Uri.fromParts("package", installedPkg, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivitySafe(uninstallIntent, title)
            }
        }
    }

    private fun showActionsAlertDialog(
        title: String,
        labels: List<String>,
        actions: List<() -> Unit>
    ) {
        activeAppDialog?.dismiss()
        activeAppDialog = AlertDialog.Builder(this, ThemeStore.resolveDialogTheme(this))
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
            }
            .setOnDismissListener { activeAppDialog = null }
            .show()
    }

    @Suppress("DEPRECATION")
    private fun findInstalledPackageInfo(candidates: List<String>): ApplicationInfo? {
        for (pkg in candidates) {
            try {
                return packageManager.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                // Continue checking fallback package IDs.
            }
        }
        return null
    }

    private fun applyNetworkState(state: NetworkState) {
        currentVpnActive = state.vpnActive
        dockController.updateVpnIndicator(state.vpnActive)
        appDrawerController.updateVpnIndicator(state.vpnActive)

        if (state.vpnActive) {
            binding.vpnPill.setBackgroundResource(R.drawable.bg_vpn_pill_on)
            binding.vpnPillDot.setBackgroundResource(R.drawable.bg_vpn_dot)
            binding.vpnPillDot.alpha = 1.0f
            binding.vpnPillText.setText(R.string.vpn_on)
            binding.vpnPillText.setTextColor(
                ThemeStore.resolveAttrColor(this, R.attr.dandroidStatusPositive, R.color.vpn_emerald_text)
            )
        } else {
            binding.vpnPill.setBackgroundResource(R.drawable.bg_vpn_pill_off)
            binding.vpnPillDot.setBackgroundResource(R.drawable.bg_vpn_dot)
            binding.vpnPillDot.alpha = 0.35f
            binding.vpnPillText.setText(R.string.vpn_off)
            binding.vpnPillText.setTextColor(
                ThemeStore.resolveAttrColor(this, R.attr.dandroidTextPrimary, R.color.text_primary_light)
            )
        }
    }

    private fun updateDateSubtitle() {
        binding.dateModeSubtitle.text = SimpleDateFormat("EEEE d MMM", Locale.UK)
            .format(Date())
            .uppercase(Locale.UK)
    }

    private fun isLunaFallbackEnabled(): Boolean =
        getSharedPreferences(PREFS_LAUNCHER, MODE_PRIVATE)
            .getBoolean(KEY_LUNA_FALLBACK_ENABLED, true)

    companion object {
        const val ACTION_OPEN_SMART_HOME = "com.dandroid.tv.action.OPEN_SMART_HOME"
        const val ACTION_OPEN_SMART_DEVICES = "com.dandroid.tv.action.OPEN_SMART_DEVICES"
        const val ACTION_OPEN_HEATING = "com.dandroid.tv.action.OPEN_HEATING"
        const val ACTION_OPEN_CAMERAS = "com.dandroid.tv.action.OPEN_CAMERAS"
        const val ACTION_OPEN_WALLPAPERS = "com.dandroid.tv.action.OPEN_WALLPAPERS"
        const val ACTION_OPEN_SETTINGS = "com.dandroid.tv.action.OPEN_SETTINGS"
        const val ACTION_OPEN_SIDEBAR = "com.dandroid.tv.action.OPEN_SIDEBAR"

        internal const val PREFS_LAUNCHER = "dandroid_launcher_prefs"
        internal const val KEY_LUNA_FALLBACK_ENABLED = "luna_fallback_enabled"

        private const val DRAWER_ANIM_MS = 240L
        private const val CLOCK_FADE_MS = 160L
        private const val DEFAULT_TV_HEIGHT_DP = 540f
        private const val SHEET_TOP_PAD_DP = 60f
        private const val ESTIMATED_DOCK_HEIGHT_DP = 96f
        private const val DRAWER_TOP_MARGIN_DP = 6f
        private const val DRAWER_SCROLL_TOP_PAD_DP = 12f
        private const val DRAWER_PEEK_DP = 24f
    }
}