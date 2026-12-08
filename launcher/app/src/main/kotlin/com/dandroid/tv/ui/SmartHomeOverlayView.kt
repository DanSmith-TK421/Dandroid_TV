package com.dandroid.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.Toast
import com.dandroid.tv.R
import com.dandroid.tv.camera.BabyWatchService
import com.dandroid.tv.camera.BabyWatchState
import com.dandroid.tv.camera.CameraPipService
import com.dandroid.tv.camera.CameraPipState
import com.dandroid.tv.camera.DiscoveredKind
import com.dandroid.tv.camera.DiscoveredLanDevice
import com.dandroid.tv.camera.DoorbellWatchService
import com.dandroid.tv.camera.DoorbellWatchState
import com.dandroid.tv.camera.TapoHubClient
import com.dandroid.tv.camera.TapoLanScanner
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.databinding.ItemCameraCardBinding
import com.dandroid.tv.databinding.ItemLanDeviceBinding
import com.dandroid.tv.databinding.ItemSmartDeviceCardBinding
import com.dandroid.tv.databinding.ItemTadoZoneCardBinding
import com.dandroid.tv.databinding.OverlaySmartHomeBinding
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.model.CameraType
import com.dandroid.tv.model.SmartDeviceKind
import com.dandroid.tv.model.SmartDeviceProfile
import com.dandroid.tv.model.TapoDeviceState
import com.dandroid.tv.smarthome.TapoTpapClient
import com.dandroid.tv.tado.TadoBoilerStatus
import com.dandroid.tv.tado.TadoClient
import com.dandroid.tv.tado.TadoHomeSnapshot
import com.dandroid.tv.tado.TadoStore
import com.dandroid.tv.tado.TadoTokenPollResult
import com.dandroid.tv.tado.TadoZoneState
import com.dandroid.tv.upload.CameraSetupServer
import com.dandroid.tv.upload.QrCodeRenderer
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Full-screen frosted Smart Home & Cameras overlay supporting phone QR setup, read-only LAN
 * Tapo/RTSP discovery, fullscreen live RTSP launch, floating Picture-in-Picture controls
 * (corner, size, sound), and background Baby Watch Mode (motion + cry/sound auto-PiP).
 */
class SmartHomeOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(ThemeStore.ensureThemedContext(context), attrs) {

    private val binding = OverlaySmartHomeBinding.inflate(LayoutInflater.from(getContext()), this, true)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dandroid-smart-home-scan").apply { isDaemon = true }
    }
    private val smartExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "dandroid-smart-home-ctrl").apply { isDaemon = true }
    }

    private val tadoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dandroid-tado-ctrl").apply { isDaemon = true }
    }

    private var cameraStore: CameraStore? = null
    private var smartDeviceStore: SmartDeviceStore? = null
    private var tadoStore: TadoStore? = null
    private var networkMonitor: NetworkStatusMonitor? = null
    private var onCloseCallback: (() -> Unit)? = null
    private var onTadoUpdatedCallback: (() -> Unit)? = null
    private var bindHostOverride: String? = null

    enum class SmartHomeMode {
        HUB,
        SMART_DEVICES_ONLY,
        HEATING_ONLY,
        CAMERAS_ONLY
    }

    enum class SmartHomeTab {
        SMART_DEVICES,
        HEATING,
        CAMERAS
    }

    private var isOpen: Boolean = false
    private var currentMode: SmartHomeMode = SmartHomeMode.HUB
    private var activeTab: SmartHomeTab = SmartHomeTab.SMART_DEVICES
    private var isScanning: Boolean = false
    private var isRefreshingSmart: Boolean = false
    private var isRefreshingTado: Boolean = false
    private var tadoLastError: String? = null
    private var sessionGeneration: Long = 0L
    private var lastScannedDevices: List<DiscoveredLanDevice>? = null
    private val smartDeviceStates = LinkedHashMap<String, TapoDeviceState>()
    private val smartBusyIds = HashSet<String>()
    private val tadoBusyZoneIds = HashSet<Int>()

    internal var activeSetupServer: CameraSetupServer? = null
        private set
    private var activeQrBitmap: Bitmap? = null

    private val pipListener: (CameraPipState.Snapshot) -> Unit = { snapshot ->
        renderActivePipBar(snapshot)
        if (isOpen) renderCameras()
    }

    private val watchListener: (BabyWatchState.Snapshot) -> Unit = { snapshot ->
        renderBabyWatchCard(snapshot)
        if (isOpen) renderCameras()
    }

    private val doorbellListener: (DoorbellWatchState.Snapshot) -> Unit = { snapshot ->
        renderDoorbellWatchCard(snapshot)
        if (isOpen) renderCameras()
    }

    init {
        binding.btnAddCameraQr.setOnClickListener { openQrModal() }
        binding.btnScanLanDevices.setOnClickListener { runLanScan() }
        binding.btnCloseSmartHome.setOnClickListener { close() }
        binding.btnCloseCameraQrModal.setOnClickListener { closeQrModal() }
        binding.cameraQrModalOverlay.setOnClickListener { closeQrModal() }
        binding.cameraQrModalCard.setOnClickListener { /* Consume modal card taps */ }

        binding.btnActivePipFullscreen.setOnClickListener {
            val camId = CameraPipState.current.cameraId ?: return@setOnClickListener
            launchFullscreenCamera(camId)
        }
        binding.btnActivePipCorner.setOnClickListener { CameraPipService.cycleCorner(context) }
        binding.btnActivePipSize.setOnClickListener { CameraPipService.cycleSize(context) }
        binding.btnActivePipMute.setOnClickListener { CameraPipService.toggleMute(context) }
        binding.btnActivePipPin.setOnClickListener { CameraPipService.pinOpen(context) }
        binding.btnActivePipStop.setOnClickListener { CameraPipService.stop(context) }

        binding.btnWatchToggle.setOnClickListener { toggleBabyWatch() }
        binding.btnWatchMotion.setOnClickListener { toggleWatchMotion() }
        binding.btnWatchSound.setOnClickListener { toggleWatchSound() }
        binding.btnWatchSensitivity.setOnClickListener { cycleWatchSensitivity() }
        binding.btnWatchAutoSound.setOnClickListener { toggleWatchAutoSound() }

        binding.btnDoorbellToggle.setOnClickListener { toggleDoorbellWatch() }
        binding.btnDoorbellSound.setOnClickListener { toggleDoorbellSound() }
        binding.btnDoorbellTest.setOnClickListener { testDoorbellPopup() }
        binding.btnRefreshSmartDevices.setOnClickListener { refreshSmartDevices() }

        binding.btnConnectTado.setOnClickListener { startTadoSignIn() }
        binding.btnTadoRefresh.setOnClickListener { refreshTado(ignoreFreshness = true) }
        binding.btnTadoSelectRoom.setOnClickListener { showSelectTvRoomDialog() }
        binding.btnTadoUnlink.setOnClickListener { confirmUnlinkTado() }
        binding.btnHotWaterToggle.setOnClickListener { toggleHotWater() }
        binding.btnHotWaterSchedule.setOnClickListener {
            val hwZone = tadoStore?.getCachedSnapshot()?.hotWaterZone() ?: return@setOnClickListener
            resumeTadoSchedule(hwZone.id)
        }

        binding.tabSmartDevices.setOnClickListener { showTab(SmartHomeTab.SMART_DEVICES) }
        binding.tabHeating.setOnClickListener {
            showTab(SmartHomeTab.HEATING)
            maybeRefreshTadoOnTabEnter()
        }
        binding.tabCameras.setOnClickListener { showTab(SmartHomeTab.CAMERAS) }
        showTab(SmartHomeTab.SMART_DEVICES)
    }

    /** Switches between Smart Devices, Heating, and Cameras sections. */
    internal fun showArea(smartDevices: Boolean) {
        showTab(if (smartDevices) SmartHomeTab.SMART_DEVICES else SmartHomeTab.CAMERAS)
    }

    internal fun showTab(tab: SmartHomeTab) {
        activeTab = tab
        binding.areaSmartDevices.visibility =
            if (tab == SmartHomeTab.SMART_DEVICES) View.VISIBLE else View.GONE
        binding.areaHeating.visibility =
            if (tab == SmartHomeTab.HEATING) View.VISIBLE else View.GONE
        val cameraVisibility = if (tab == SmartHomeTab.CAMERAS) View.VISIBLE else View.GONE
        binding.areaCamerasList.visibility = cameraVisibility
        binding.areaCamerasWatch.visibility = cameraVisibility
        updateLanSectionVisibility()
        val showDeviceSetupButtons = tab != SmartHomeTab.HEATING
        binding.btnAddCameraQr.visibility = if (showDeviceSetupButtons) View.VISIBLE else View.GONE
        binding.btnScanLanDevices.visibility = if (showDeviceSetupButtons) View.VISIBLE else View.GONE

        binding.tabSmartDevices.setTextColor(
            themeColor(
                if (tab == SmartHomeTab.SMART_DEVICES) R.attr.dandroidAccentPrimary else R.attr.dandroidTextMuted,
                if (tab == SmartHomeTab.SMART_DEVICES) R.color.accent_cyan_bright else R.color.text_muted_light
            )
        )
        binding.tabHeating.setTextColor(
            themeColor(
                if (tab == SmartHomeTab.HEATING) R.attr.dandroidStatusWarm else R.attr.dandroidTextMuted,
                if (tab == SmartHomeTab.HEATING) R.color.heating_amber_text else R.color.text_muted_light
            )
        )
        binding.tabCameras.setTextColor(
            themeColor(
                if (tab == SmartHomeTab.CAMERAS) R.attr.dandroidAccentPrimary else R.attr.dandroidTextMuted,
                if (tab == SmartHomeTab.CAMERAS) R.color.accent_cyan_bright else R.color.text_muted_light
            )
        )
    }

    private fun themeColor(attrRes: Int, fallbackColorRes: Int): Int =
        ThemeStore.resolveAttrColor(context, attrRes, fallbackColorRes)

    fun open(
        store: CameraStore,
        monitor: NetworkStatusMonitor,
        onClose: () -> Unit,
        bindHostOverride: String? = null,
        smartDeviceStore: SmartDeviceStore = SmartDeviceStore(context.applicationContext),
        mode: SmartHomeMode = SmartHomeMode.HUB,
        tadoStore: TadoStore = TadoStore(context.applicationContext),
        onTadoUpdated: () -> Unit = {}
    ) {
        this.cameraStore = store
        this.smartDeviceStore = smartDeviceStore
        this.tadoStore = tadoStore
        this.networkMonitor = monitor
        this.onCloseCallback = onClose
        this.onTadoUpdatedCallback = onTadoUpdated
        this.bindHostOverride = bindHostOverride
        this.currentMode = mode
        this.isOpen = true

        CameraPipState.registerListener(pipListener)
        BabyWatchState.registerListener(watchListener)
        DoorbellWatchState.registerListener(doorbellListener)
        renderCameras()
        renderSmartDevices()
        renderHeating()
        applyModeUi()
        renderActivePipBar(CameraPipState.current)
        renderBabyWatchCard(BabyWatchState.current)
        renderDoorbellWatchCard(DoorbellWatchState.current)
        renderLanSummary(lastScannedDevices)
        closeQrModal(restoreFocus = false)
        if (mode == SmartHomeMode.HUB || mode == SmartHomeMode.SMART_DEVICES_ONLY) {
            refreshSmartDevices()
        }
        if (mode == SmartHomeMode.HEATING_ONLY) {
            maybeRefreshTadoOnTabEnter()
        }

        binding.smartHomePanel.post { requestInitialFocusForMode() }
    }

    private fun applyModeUi() {
        when (currentMode) {
            SmartHomeMode.HUB -> {
                binding.smartHomeTitleText.setText(R.string.smart_home_title)
                binding.smartHomeSubtitleText.setText(R.string.smart_home_subtitle)
                binding.smartHomeTabsRow.visibility = View.VISIBLE
                showTab(SmartHomeTab.SMART_DEVICES)
            }

            SmartHomeMode.SMART_DEVICES_ONLY -> {
                binding.smartHomeTitleText.setText(R.string.smart_devices_overlay_title)
                binding.smartHomeSubtitleText.setText(R.string.smart_devices_overlay_subtitle)
                binding.smartHomeTabsRow.visibility = View.GONE
                showTab(SmartHomeTab.SMART_DEVICES)
            }

            SmartHomeMode.HEATING_ONLY -> {
                binding.smartHomeTitleText.setText(R.string.heating_overlay_title)
                binding.smartHomeSubtitleText.setText(R.string.heating_overlay_subtitle)
                binding.smartHomeTabsRow.visibility = View.GONE
                showTab(SmartHomeTab.HEATING)
            }

            SmartHomeMode.CAMERAS_ONLY -> {
                binding.smartHomeTitleText.setText(R.string.cameras_overlay_title)
                binding.smartHomeSubtitleText.setText(R.string.cameras_overlay_subtitle)
                binding.smartHomeTabsRow.visibility = View.GONE
                showTab(SmartHomeTab.CAMERAS)
            }
        }
    }

    private fun requestInitialFocusForMode() {
        if (!isOpen) return
        when (currentMode) {
            SmartHomeMode.HUB -> {
                binding.tabSmartDevices.requestFocus()
            }

            SmartHomeMode.SMART_DEVICES_ONLY -> {
                val firstToggle = binding.smartDevicesListContainer.getChildAt(0)
                    ?.findViewById<View>(R.id.btnSmartToggle)
                (firstToggle ?: binding.btnScanLanDevices).requestFocus()
            }

            SmartHomeMode.HEATING_ONLY -> {
                val linked = tadoStore?.isLinked() == true
                val focusTarget: View = if (!linked) {
                    binding.btnConnectTado
                } else {
                    binding.tadoZonesListContainer.getChildAt(0)
                        ?.findViewById<View>(R.id.btnTadoTempUp)
                        ?: binding.btnHotWaterToggle.takeIf { binding.tadoHotWaterSection.visibility == View.VISIBLE }
                        ?: binding.btnTadoRefresh
                }
                focusTarget.requestFocus()
            }

            SmartHomeMode.CAMERAS_ONLY -> {
                val firstFullscreen = binding.camerasListContainer.getChildAt(0)
                    ?.findViewById<View>(R.id.btnCameraFullscreen)
                (firstFullscreen ?: binding.btnAddCameraQr).requestFocus()
            }
        }
    }

    fun isQrModalVisible(): Boolean = binding.cameraQrModalOverlay.visibility == View.VISIBLE

    fun closeQrModal(restoreFocus: Boolean = true) {
        sessionGeneration += 1L
        stopSetupServer()
        binding.cameraQrModalOverlay.visibility = View.GONE
        binding.smartHomePanel.descendantFocusability = FOCUS_AFTER_DESCENDANTS
        releaseQrBitmap()
        if (restoreFocus && isOpen) {
            binding.smartHomePanel.post { requestInitialFocusForMode() }
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        CameraPipState.unregisterListener(pipListener)
        BabyWatchState.unregisterListener(watchListener)
        DoorbellWatchState.unregisterListener(doorbellListener)
        closeQrModal(restoreFocus = false)
        onCloseCallback?.invoke()
    }

    override fun onDetachedFromWindow() {
        isOpen = false
        CameraPipState.unregisterListener(pipListener)
        BabyWatchState.unregisterListener(watchListener)
        DoorbellWatchState.unregisterListener(doorbellListener)
        stopSetupServer()
        releaseQrBitmap()
        scanExecutor.shutdownNow()
        smartExecutor.shutdownNow()
        tadoExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }

    private fun renderCameras() {
        val store = cameraStore ?: return
        val cameras = store.getCameras()
        val focusedChild = binding.camerasListContainer.findFocus()
        var focusedCameraId: String? = null
        var focusedChildId = View.NO_ID
        if (focusedChild != null) {
            focusedChildId = focusedChild.id
            var cursor: View? = focusedChild
            while (cursor != null && cursor.parent !== binding.camerasListContainer) {
                cursor = cursor.parent as? View
            }
            focusedCameraId = cursor?.tag as? String
        }

        val pipSnap = CameraPipState.current
        val watchSnap = BabyWatchState.current
        val watchCfg = store.getWatchConfig()
        val doorbellSnap = DoorbellWatchState.current
        val doorbellCfg = store.getDoorbellWatchConfig()

        val pipActive = pipSnap.isRunning && !pipSnap.cameraId.isNullOrBlank()
        val babyWatchActive = watchSnap.isWatching || watchCfg.enabled
        val doorbellActive = doorbellSnap.isWatching || doorbellCfg.enabled
        val summary = formatCamerasSummary(cameras.size, pipActive, babyWatchActive, doorbellActive)
        if (summary.isEmpty()) {
            binding.camerasSummaryText.setText(R.string.smart_home_section_cameras)
            binding.camerasSummaryText.setTextColor(
                themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
            )
        } else {
            binding.camerasSummaryText.text = summary
            binding.camerasSummaryText.setTextColor(
                if (pipActive || babyWatchActive || doorbellActive) {
                    themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
                } else {
                    themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
                }
            )
        }

        binding.camerasListContainer.removeAllViews()
        updateLanSectionVisibility()

        if (cameras.isEmpty()) {
            binding.camerasEmptyGuide.visibility = View.VISIBLE
            return
        }

        binding.camerasEmptyGuide.visibility = View.GONE
        val columns = cameraGridColumns(cameras.size)
        binding.camerasListContainer.columnCount = columns
        val inflater = LayoutInflater.from(context)
        var viewToRefocus: View? = null
        for ((index, camera) in cameras.withIndex()) {
            val card = ItemCameraCardBinding.inflate(inflater, binding.camerasListContainer, false)
            card.root.tag = camera.id
            card.root.layoutParams = buildGridCardLayoutParams(index, cameras.size, columns)

            val isPipHere = pipSnap.isRunning && pipSnap.cameraId == camera.id
            val isBabyWatched = babyWatchActive && (watchSnap.cameraId ?: watchCfg.cameraId) == camera.id
            val isDoorbellArmed = doorbellActive && (doorbellSnap.cameraId ?: doorbellCfg.doorbellCameraId) == camera.id

            card.root.isSelected = isPipHere || isBabyWatched || isDoorbellArmed
            when {
                isPipHere -> {
                    card.cameraStatusBadge.text = "LIVE PiP"
                    card.cameraStatusBadge.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))
                }
                isBabyWatched -> {
                    card.cameraStatusBadge.text = "WATCHING"
                    card.cameraStatusBadge.setTextColor(themeColor(R.attr.dandroidStatusPositive, R.color.vpn_emerald_text))
                }
                isDoorbellArmed -> {
                    card.cameraStatusBadge.text = "ARMED"
                    card.cameraStatusBadge.setTextColor(themeColor(R.attr.dandroidStatusPositive, R.color.vpn_emerald_text))
                }
                else -> {
                    card.cameraStatusBadge.text = "READY"
                    card.cameraStatusBadge.setTextColor(themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light))
                }
            }

            card.cameraCardName.text = camera.name
            card.cameraTypeBadge.text = camera.formatTypeBadge()
            card.cameraSourceLabel.text = camera.formatSourceLabel()
            card.cameraCardEndpoint.text = camera.redactedEndpoint()

            card.btnCameraFullscreen.setOnClickListener { launchFullscreenCamera(camera.id) }
            card.btnCameraPip.setOnClickListener { startFloatingPip(camera) }
            card.btnCameraRemove.setOnClickListener { confirmDeleteCamera(camera) }

            binding.camerasListContainer.addView(card.root)

            if (camera.id == focusedCameraId) {
                val match = if (focusedChildId != View.NO_ID) card.root.findViewById<View>(focusedChildId) else null
                viewToRefocus = if (match != null && match.visibility == View.VISIBLE) {
                    match
                } else {
                    card.btnCameraFullscreen
                }
            }
        }
        viewToRefocus?.requestFocus()
    }

    private fun updateLanSectionVisibility() {
        binding.lanDiscoverySection.visibility = when (activeTab) {
            SmartHomeTab.HEATING -> View.GONE
            SmartHomeTab.SMART_DEVICES -> {
                if (isScanning || lastScannedDevices != null || smartDeviceStore?.getDevices().isNullOrEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
            SmartHomeTab.CAMERAS -> {
                if (isScanning || lastScannedDevices != null || cameraStore?.getCameras().isNullOrEmpty()) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        }
    }

    private fun buildGridCardLayoutParams(index: Int, totalCount: Int, columns: Int): GridLayout.LayoutParams {
        val gapH = AppTileRenderer.dpToPx(context, if (columns == 3) 9f else 10f).toInt()
        val gapV = AppTileRenderer.dpToPx(context, 8f).toInt()
        val totalRows = (totalCount + columns - 1) / columns
        val col = index % columns
        val row = index / columns
        val leftMargin = (col * gapH) / columns
        val rightMargin = ((columns - 1 - col) * gapH) / columns
        val bottomMargin = if (row < totalRows - 1) gapV else 0
        return GridLayout.LayoutParams(GridLayout.spec(row), GridLayout.spec(col, 1f)).apply {
            width = 0
            height = GridLayout.LayoutParams.WRAP_CONTENT
            setMargins(leftMargin, 0, rightMargin, bottomMargin)
        }
    }

    private fun renderSmartDevices() {
        val store = smartDeviceStore ?: return
        val devices = store.getDevices()
        val focusedChild = binding.smartDevicesListContainer.findFocus()
        var focusedDeviceId: String? = null
        var focusedChildId = View.NO_ID
        if (focusedChild != null) {
            focusedChildId = focusedChild.id
            var cursor: View? = focusedChild
            while (cursor != null && cursor.parent !== binding.smartDevicesListContainer) {
                cursor = cursor.parent as? View
            }
            focusedDeviceId = cursor?.tag as? String
        }

        val summary = formatSmartDevicesSummary(devices.size, smartDeviceStates)
        if (summary.isEmpty()) {
            binding.smartDevicesSummaryText.setText(R.string.smart_home_section_smart_devices)
            binding.smartDevicesSummaryText.setTextColor(
                themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
            )
        } else {
            binding.smartDevicesSummaryText.text = summary
            val anyOn = smartDeviceStates.values.any { it.online && it.isOn }
            binding.smartDevicesSummaryText.setTextColor(
                if (anyOn) {
                    themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
                } else {
                    themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
                }
            )
        }

        binding.smartDevicesListContainer.removeAllViews()
        updateLanSectionVisibility()

        if (devices.isEmpty()) {
            binding.smartDevicesEmptyHint.visibility = View.VISIBLE
            return
        }

        binding.smartDevicesEmptyHint.visibility = View.GONE
        val columns = smartDeviceGridColumns(devices.size)
        binding.smartDevicesListContainer.columnCount = columns
        val inflater = LayoutInflater.from(context)
        var viewToRefocus: View? = null
        for ((index, dev) in devices.withIndex()) {
            val card = ItemSmartDeviceCardBinding.inflate(inflater, binding.smartDevicesListContainer, false)
            card.root.tag = dev.id
            card.root.layoutParams = buildGridCardLayoutParams(index, devices.size, columns)

            val state = smartDeviceStates[dev.id]
            val isOn = state?.isOn == true
            val isBulb = dev.isBulb() || state?.kind == SmartDeviceKind.BULB
            val activeOnline = state != null && state.online && state.isOn

            card.root.isSelected = activeOnline
            card.smartDeviceName.text = state?.name?.ifBlank { dev.name } ?: dev.name
            card.smartDeviceKindBadge.text = state?.formatKindBadge(dev.model)
                ?: dev.model.ifBlank { if (isBulb) "LIGHT" else "PLUG" }.uppercase(Locale.US)

            if (state == null) {
                card.smartDeviceHeroState.text = "…"
                card.smartDeviceHeroState.textSize = 22f
                card.smartDeviceHeroState.setTextColor(themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light))
            } else if (!state.online) {
                card.smartDeviceHeroState.text = "OFFLINE"
                card.smartDeviceHeroState.textSize = 16f
                card.smartDeviceHeroState.setTextColor(themeColor(R.attr.dandroidStatusDanger, android.R.color.holo_red_light))
            } else {
                card.smartDeviceHeroState.text = state.formatHeroLabel()
                card.smartDeviceHeroState.textSize = 24f
                card.smartDeviceHeroState.setTextColor(
                    when {
                        isOn && isBulb -> themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
                        isOn -> themeColor(R.attr.dandroidStatusPositive, R.color.vpn_emerald_text)
                        else -> themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light)
                    }
                )
            }

            if (state != null) {
                card.smartDeviceStatus.text = state.formatPrimaryMetric()
                val drawingPower = state.online && (state.currentPowerMw ?: 0) > 0
                card.smartDeviceStatus.setTextColor(
                    if (drawingPower) {
                        themeColor(R.attr.dandroidStatusWarm, R.color.heating_amber_text)
                    } else {
                        themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
                    }
                )
                card.smartDeviceSubStatus.text = state.formatSecondaryMetric()
            } else {
                card.smartDeviceStatus.text = if (isRefreshingSmart) {
                    context.getString(R.string.smart_device_querying)
                } else {
                    dev.model.ifBlank { if (isBulb) "Smart Light" else "Smart Plug" }
                }
                card.smartDeviceStatus.setTextColor(themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light))
                card.smartDeviceSubStatus.text = dev.redactedSummary()
            }

            card.btnSmartToggle.setText(
                if (isOn) R.string.smart_device_action_turn_off else R.string.smart_device_action_turn_on
            )
            card.btnSmartToggle.setTextColor(
                if (isOn) {
                    themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light)
                } else {
                    themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
                }
            )
            card.btnSmartToggle.setOnClickListener {
                toggleSmartDevicePower(dev, !isOn)
            }

            if (isBulb) {
                card.btnSmartDimDown.visibility = View.VISIBLE
                card.btnSmartDimUp.visibility = View.VISIBLE
                val currentBright = state?.brightness ?: 100
                card.btnSmartDimDown.setOnClickListener {
                    setSmartDeviceBrightness(dev, (currentBright - 20).coerceAtLeast(1))
                }
                card.btnSmartDimUp.setOnClickListener {
                    setSmartDeviceBrightness(dev, (currentBright + 20).coerceAtMost(100))
                }
            } else {
                card.btnSmartDimDown.visibility = View.GONE
                card.btnSmartDimUp.visibility = View.GONE
            }

            card.btnSmartRemove.setOnClickListener { confirmDeleteSmartDevice(dev) }
            binding.smartDevicesListContainer.addView(card.root)

            if (dev.id == focusedDeviceId) {
                val match = if (focusedChildId != View.NO_ID) card.root.findViewById<View>(focusedChildId) else null
                viewToRefocus = if (match != null && match.visibility == View.VISIBLE) {
                    match
                } else {
                    card.btnSmartToggle
                }
            }
        }
        viewToRefocus?.requestFocus()
    }

    private fun refreshSmartDevices() {
        val store = smartDeviceStore ?: return
        val devices = store.getDevices()
        if (devices.isEmpty()) {
            isRefreshingSmart = false
            renderSmartDevices()
            return
        }
        isRefreshingSmart = true
        renderSmartDevices()

        val remaining = java.util.concurrent.atomic.AtomicInteger(devices.size)
        for (dev in devices) {
            try {
                smartExecutor.execute {
                    val result = TapoTpapClient.getState(dev)
                    mainHandler.post {
                        if (!isOpen) return@post
                        result.onSuccess { state ->
                            smartDeviceStates[dev.id] = state
                        }.onFailure {
                            smartDeviceStates[dev.id] = TapoDeviceState(
                                name = dev.name,
                                model = dev.model,
                                kind = dev.kind,
                                isOn = false,
                                online = false
                            )
                        }
                        if (remaining.decrementAndGet() <= 0) {
                            isRefreshingSmart = false
                        }
                        renderSmartDevices()
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                isRefreshingSmart = false
            }
        }
    }

    private fun toggleSmartDevicePower(device: SmartDeviceProfile, nextOn: Boolean) {
        if (!smartBusyIds.add(device.id)) return
        try {
            smartExecutor.execute {
                val result = TapoTpapClient.setPower(device, nextOn)
                mainHandler.post {
                    smartBusyIds.remove(device.id)
                    if (!isOpen) return@post
                    result.onSuccess { state ->
                        smartDeviceStates[device.id] = state
                        renderSmartDevices()
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.smart_device_command_failed_fmt, err.message ?: "error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            smartBusyIds.remove(device.id)
        }
    }

    private fun setSmartDeviceBrightness(device: SmartDeviceProfile, brightness: Int) {
        if (!smartBusyIds.add(device.id)) return
        try {
            smartExecutor.execute {
                val result = TapoTpapClient.setBrightness(device, brightness)
                mainHandler.post {
                    smartBusyIds.remove(device.id)
                    if (!isOpen) return@post
                    result.onSuccess { state ->
                        smartDeviceStates[device.id] = state
                        renderSmartDevices()
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.smart_device_command_failed_fmt, err.message ?: "error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            smartBusyIds.remove(device.id)
        }
    }

    private fun showOverlaySafeDialog(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        if (context !is Activity) {
            @Suppress("DEPRECATION")
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        dialog.show()
        return dialog
    }

    private fun confirmDeleteSmartDevice(device: SmartDeviceProfile) {
        val store = smartDeviceStore ?: return
        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(context.getString(R.string.smart_device_remove_confirm_title_fmt, device.name))
                .setMessage(R.string.smart_device_remove_confirm_message)
                .setPositiveButton(R.string.camera_action_remove) { _, _ ->
                    store.deleteDevice(device.id)
                    smartDeviceStates.remove(device.id)
                    renderSmartDevices()
                    renderLanSummary(lastScannedDevices)
                }
                .setNegativeButton(android.R.string.cancel, null)
        )
    }

    private fun maybeRefreshTadoOnTabEnter() {
        val store = tadoStore ?: return
        if (!store.isLinked()) return
        if (!store.isCacheFresh(TadoStore.OVERLAY_REFRESH_INTERVAL_MS)) {
            refreshTado(ignoreFreshness = false)
        }
    }

    private fun refreshTado(ignoreFreshness: Boolean) {
        val store = tadoStore ?: return
        if (!store.isLinked() || isRefreshingTado) return
        isRefreshingTado = true
        tadoLastError = null
        renderHeating()
        try {
            tadoExecutor.execute {
                val result = TadoClient.refreshZoneStates(store, ignoreFreshness = ignoreFreshness)
                mainHandler.post {
                    isRefreshingTado = false
                    if (!isOpen) return@post
                    result.onSuccess {
                        tadoLastError = null
                        onTadoUpdatedCallback?.invoke()
                    }.onFailure { err ->
                        tadoLastError = err.message
                        if (err !is TadoClient.RateLimitedException) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tado_command_failed_fmt, err.message ?: "error"),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    renderHeating()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            isRefreshingTado = false
        }
    }

    private fun renderHeating() {
        val store = tadoStore ?: return
        val linked = store.isLinked()
        binding.tadoNotLinkedCard.visibility = if (linked) View.GONE else View.VISIBLE
        binding.tadoLinkedContainer.visibility = if (linked) View.VISIBLE else View.GONE
        if (!linked) return

        val snap = store.getCachedSnapshot()
        val selectedRoomId = store.getSelectedRoomZoneId()
        val selectedRoom = snap?.roomById(selectedRoomId)
        binding.btnTadoSelectRoom.text = if (selectedRoom != null) {
            context.getString(R.string.tado_select_room_fmt, selectedRoom.name)
        } else {
            context.getString(R.string.tado_select_room_none)
        }

        binding.tadoHomeStatusText.setTextColor(
            when (snap?.boilerStatus) {
                TadoBoilerStatus.HEATING_ON, TadoBoilerStatus.HOT_WATER_ON ->
                    themeColor(R.attr.dandroidStatusWarm, R.color.heating_amber_text)
                else -> themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light)
            }
        )
        binding.tadoHomeStatusText.text = when {
            isRefreshingTado -> "${snap?.homeName ?: "Tado"} · ${context.getString(R.string.smart_device_querying)}"
            store.isRateLimited() -> context.getString(R.string.tado_rate_limited)
            tadoLastError != null -> tadoLastError
            snap != null -> {
                val timeStr = SimpleDateFormat("HH:mm", Locale.UK).format(Date(snap.fetchedAtMs))
                val stateLabel = when (snap.boilerStatus) {
                    TadoBoilerStatus.HEATING_ON -> context.getString(R.string.heating_on)
                    TadoBoilerStatus.HOT_WATER_ON -> context.getString(R.string.hot_water_on)
                    TadoBoilerStatus.OFF -> context.getString(R.string.heating_off)
                }
                "${snap.homeName} · $stateLabel · Updated $timeStr"
            }
            else -> store.getHomeName().ifBlank { "Tado" }
        }

        // Hot Water Card
        val hw = snap?.hotWaterZone()
        if (hw == null) {
            binding.tadoHotWaterSection.visibility = View.GONE
        } else {
            binding.tadoHotWaterSection.visibility = View.VISIBLE
            binding.tadoHotWaterTitle.text = hw.name.ifBlank { context.getString(R.string.tado_hot_water_title) }
            binding.tadoHotWaterStatus.text = hw.formatHotWaterStatus()
            binding.btnHotWaterToggle.setText(
                if (hw.powerOn) R.string.tado_hot_water_off else R.string.tado_hot_water_boost
            )
            binding.btnHotWaterToggle.setTextColor(
                if (hw.powerOn) {
                    themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light)
                } else {
                    themeColor(R.attr.dandroidStatusWarm, R.color.heating_amber_text)
                }
            )
            binding.btnHotWaterSchedule.visibility = if (hw.hasManualOverlay) View.VISIBLE else View.GONE
        }

        // 2-Column Room Grid with Focus Preservation
        val focusedChild = binding.tadoZonesListContainer.findFocus()
        var focusedZoneId: Int? = null
        var focusedChildViewId = View.NO_ID
        if (focusedChild != null) {
            focusedChildViewId = focusedChild.id
            var cursor: View? = focusedChild
            while (cursor != null && cursor.parent !== binding.tadoZonesListContainer) {
                cursor = cursor.parent as? View
            }
            focusedZoneId = cursor?.tag as? Int
        }

        binding.tadoZonesListContainer.removeAllViews()
        val rooms = snap?.heatingZones().orEmpty()
        val columns = tadoGridColumns(rooms.size)
        binding.tadoZonesListContainer.columnCount = columns
        val hotWaterActive = hw?.powerOn ?: true
        val inflater = LayoutInflater.from(context)
        var viewToRefocus: View? = null

        for ((index, zone) in rooms.withIndex()) {
            val card = ItemTadoZoneCardBinding.inflate(inflater, binding.tadoZonesListContainer, false)
            card.root.tag = zone.id
            card.root.layoutParams = buildGridCardLayoutParams(index, rooms.size, columns)

            card.tadoZoneName.text = zone.name
            card.tadoZoneBadge.visibility = if (zone.id == selectedRoomId) View.VISIBLE else View.GONE

            val activelyHeating = hotWaterActive && zone.heatingPowerPct > 0.0
            card.tadoZoneStatusBadge.text = zone.formatStatusBadge(hotWaterActive)
            card.tadoZoneStatusBadge.setTextColor(
                when {
                    activelyHeating -> themeColor(R.attr.dandroidStatusWarm, R.color.heating_amber_text)
                    zone.hasManualOverlay -> themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
                    else -> themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light)
                }
            )

            card.tadoZoneCurrentTemp.text = zone.insideTempC?.let {
                "${TadoZoneState.formatTemp(it)}°"
            } ?: "--°"
            card.tadoZoneCurrentTemp.setTextColor(
                if (activelyHeating) {
                    themeColor(R.attr.dandroidStatusWarm, R.color.heating_amber_text)
                } else {
                    themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light)
                }
            )

            card.tadoZoneTargetText.text = when {
                !zone.online -> "Offline"
                zone.powerOn && zone.targetTempC != null ->
                    context.getString(R.string.tado_target_fmt, TadoZoneState.formatTemp(zone.targetTempC))
                else -> context.getString(R.string.tado_turn_off)
            }

            val humidity = zone.humidityPct
            if (humidity != null) {
                card.tadoZoneHumidityText.visibility = View.VISIBLE
                card.tadoZoneHumidityText.text =
                    context.getString(R.string.tado_humidity_short_fmt, humidity.roundToInt())
            } else {
                card.tadoZoneHumidityText.visibility = View.GONE
            }

            val baseTarget = zone.targetTempC ?: zone.insideTempC ?: 20.0
            card.btnTadoTempDown.setOnClickListener {
                setTadoRoomTemp(zone, (baseTarget - 0.5).coerceAtLeast(5.0))
            }
            card.btnTadoTempUp.setOnClickListener {
                setTadoRoomTemp(zone, (baseTarget + 0.5).coerceAtMost(25.0))
            }
            if (zone.hasManualOverlay) {
                card.btnTadoSecondary.setText(R.string.tado_resume_schedule)
                card.btnTadoSecondary.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))
                card.btnTadoSecondary.setOnClickListener { resumeTadoSchedule(zone.id) }
            } else {
                card.btnTadoSecondary.setText(R.string.tado_turn_off)
                card.btnTadoSecondary.setTextColor(themeColor(R.attr.dandroidTextSecondary, R.color.text_secondary_light))
                card.btnTadoSecondary.setOnClickListener { setTadoRoomOff(zone.id) }
            }

            binding.tadoZonesListContainer.addView(card.root)

            if (zone.id == focusedZoneId) {
                val match = if (focusedChildViewId != View.NO_ID) card.root.findViewById<View>(focusedChildViewId) else null
                viewToRefocus = if (match != null && match.visibility == View.VISIBLE) {
                    match
                } else {
                    card.btnTadoTempUp
                }
            }
        }
        viewToRefocus?.requestFocus()
    }

    private fun setTadoRoomTemp(zone: TadoZoneState, targetTempC: Double) {
        val store = tadoStore ?: return
        if (!tadoBusyZoneIds.add(zone.id)) return
        try {
            tadoExecutor.execute {
                val result = TadoClient.setRoomTemperature(store, zone.id, targetTempC)
                mainHandler.post {
                    tadoBusyZoneIds.remove(zone.id)
                    if (!isOpen) return@post
                    handleTadoMutationResult(result)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            tadoBusyZoneIds.remove(zone.id)
        }
    }

    private fun setTadoRoomOff(zoneId: Int) {
        val store = tadoStore ?: return
        if (!tadoBusyZoneIds.add(zoneId)) return
        try {
            tadoExecutor.execute {
                val result = TadoClient.setRoomOff(store, zoneId)
                mainHandler.post {
                    tadoBusyZoneIds.remove(zoneId)
                    if (!isOpen) return@post
                    handleTadoMutationResult(result)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            tadoBusyZoneIds.remove(zoneId)
        }
    }

    private fun toggleHotWater() {
        val store = tadoStore ?: return
        val hw = store.getCachedSnapshot()?.hotWaterZone() ?: return
        if (!tadoBusyZoneIds.add(hw.id)) return
        val nextOn = !hw.powerOn
        try {
            tadoExecutor.execute {
                val result = TadoClient.setHotWaterPower(store, hw.id, powerOn = nextOn)
                mainHandler.post {
                    tadoBusyZoneIds.remove(hw.id)
                    if (!isOpen) return@post
                    handleTadoMutationResult(result)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            tadoBusyZoneIds.remove(hw.id)
        }
    }

    private fun resumeTadoSchedule(zoneId: Int) {
        val store = tadoStore ?: return
        if (!tadoBusyZoneIds.add(zoneId)) return
        try {
            tadoExecutor.execute {
                val result = TadoClient.resumeSchedule(store, zoneId)
                mainHandler.post {
                    tadoBusyZoneIds.remove(zoneId)
                    if (!isOpen) return@post
                    handleTadoMutationResult(result)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            tadoBusyZoneIds.remove(zoneId)
        }
    }

    private fun handleTadoMutationResult(result: Result<TadoHomeSnapshot>) {
        result.onSuccess {
            tadoLastError = null
            renderHeating()
            onTadoUpdatedCallback?.invoke()
        }.onFailure { err ->
            Toast.makeText(
                context,
                context.getString(R.string.tado_command_failed_fmt, err.message ?: "error"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showSelectTvRoomDialog() {
        val store = tadoStore ?: return
        val rooms = store.getCachedSnapshot()?.heatingZones().orEmpty()
        if (rooms.isEmpty()) {
            Toast.makeText(context, R.string.smart_device_querying, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = mutableListOf(context.getString(R.string.tado_room_none_option))
        val ids = mutableListOf(TadoStore.NO_ROOM_SELECTED)
        for (room in rooms) {
            labels += room.name
            ids += room.id
        }
        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(R.string.tado_room_dialog_title)
                .setItems(labels.toTypedArray()) { _, which ->
                    val chosenId = ids.getOrNull(which) ?: TadoStore.NO_ROOM_SELECTED
                    store.setSelectedRoomZoneId(chosenId)
                    renderHeating()
                    onTadoUpdatedCallback?.invoke()
                }
        )
    }

    private fun confirmUnlinkTado() {
        val store = tadoStore ?: return
        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(R.string.tado_unlink_confirm_title)
                .setMessage(R.string.tado_unlink_confirm_msg)
                .setPositiveButton(R.string.tado_unlink) { _, _ ->
                    store.clearAll()
                    tadoLastError = null
                    renderHeating()
                    onTadoUpdatedCallback?.invoke()
                }
                .setNegativeButton(android.R.string.cancel, null)
        )
    }

    private fun startTadoSignIn() {
        val store = tadoStore ?: return
        stopSetupServer()
        val generation = ++sessionGeneration

        binding.cameraQrTitleText.setText(R.string.tado_qr_title)
        binding.cameraQrInstructionsText.setText(R.string.tado_qr_instructions)
        binding.cameraQrUrlText.text = "https://login.tado.com/oauth2/device"
        binding.cameraQrStatusText.setText(R.string.tado_qr_waiting)
        releaseQrBitmap()
        binding.smartHomePanel.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        binding.cameraQrModalOverlay.visibility = View.VISIBLE
        binding.btnCloseCameraQrModal.post { binding.btnCloseCameraQrModal.requestFocus() }

        Thread({
            val startResult = TadoClient.startDeviceAuth()
            val authStart = startResult.getOrNull()
            if (authStart == null) {
                val msg = startResult.exceptionOrNull()?.message ?: "Unable to contact Tado"
                mainHandler.post {
                    if (!isOpen || generation != sessionGeneration) return@post
                    binding.cameraQrStatusText.text =
                        context.getString(R.string.tado_qr_failed_fmt, msg)
                }
                return@Thread
            }

            val qrSizePx = AppTileRenderer.dpToPx(context, 210f).toInt().coerceAtLeast(210)
            val bitmap = QrCodeRenderer.render(authStart.verificationUriComplete, sizePx = qrSizePx)
            mainHandler.post {
                if (!isOpen || generation != sessionGeneration) {
                    bitmap.recycle()
                    return@post
                }
                releaseQrBitmap()
                activeQrBitmap = bitmap
                binding.cameraQrCodeImage.setImageBitmap(bitmap)
                binding.cameraQrUrlText.text = authStart.verificationUriComplete
                binding.cameraQrStatusText.text =
                    "${context.getString(R.string.tado_qr_code_fmt, authStart.userCode)} · ${context.getString(R.string.tado_qr_waiting)}"
            }

            var intervalMs = authStart.intervalSec * 1000L
            val deadlineMs = System.currentTimeMillis() + authStart.expiresInSec * 1000L
            while (isOpen && generation == sessionGeneration && System.currentTimeMillis() < deadlineMs) {
                try {
                    Thread.sleep(intervalMs)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!isOpen || generation != sessionGeneration) return@Thread

                when (val poll = TadoClient.pollDeviceToken(authStart.deviceCode)) {
                    is TadoTokenPollResult.Authorized -> {
                        store.saveTokens(poll.tokens)
                        mainHandler.post {
                            if (!isOpen || generation != sessionGeneration) return@post
                            binding.cameraQrStatusText.setText(R.string.tado_qr_connected)
                        }
                        val discoverResult = TadoClient.discoverHomeAndZones(store)
                        mainHandler.post {
                            if (!isOpen || generation != sessionGeneration) return@post
                            closeQrModal(restoreFocus = true)
                            discoverResult.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.tado_command_failed_fmt, err.message ?: "error"),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            renderHeating()
                            onTadoUpdatedCallback?.invoke()
                        }
                        return@Thread
                    }

                    TadoTokenPollResult.Pending -> Unit
                    TadoTokenPollResult.SlowDown -> intervalMs = (intervalMs + 3000L).coerceAtMost(15_000L)
                    TadoTokenPollResult.Expired -> {
                        mainHandler.post {
                            if (!isOpen || generation != sessionGeneration) return@post
                            binding.cameraQrStatusText.text =
                                context.getString(R.string.tado_qr_failed_fmt, "Code expired — click Done and retry")
                        }
                        return@Thread
                    }

                    is TadoTokenPollResult.Error -> {
                        mainHandler.post {
                            if (!isOpen || generation != sessionGeneration) return@post
                            binding.cameraQrStatusText.text =
                                context.getString(R.string.tado_qr_failed_fmt, poll.message)
                        }
                        return@Thread
                    }
                }
            }
        }, "dandroid-tado-oauth").apply {
            isDaemon = true
            start()
        }
    }

    private fun renderActivePipBar(snapshot: CameraPipState.Snapshot) {
        if (currentMode == SmartHomeMode.SMART_DEVICES_ONLY ||
            currentMode == SmartHomeMode.HEATING_ONLY ||
            !snapshot.isRunning ||
            snapshot.cameraName.isEmpty()
        ) {
            binding.activePipBar.visibility = View.GONE
            return
        }
        binding.activePipBar.visibility = View.VISIBLE
        binding.activePipTitle.text = context.getString(R.string.camera_pip_active_fmt, snapshot.cameraName)
        val status = snapshot.statusText.ifBlank { context.getString(R.string.camera_status_live) }
        val alertSuffix = snapshot.alertBanner?.let { " · ALERT: $it" }.orEmpty()
        binding.activePipSubtitle.text = "${snapshot.corner.label} · ${snapshot.size.label} · $status$alertSuffix"
        binding.btnActivePipSize.text = context.getString(R.string.camera_action_size_fmt, snapshot.size.label)
        binding.btnActivePipMute.setText(
            if (snapshot.muted) R.string.camera_action_sound_off else R.string.camera_action_sound_on
        )
        binding.btnActivePipMute.setTextColor(
            if (snapshot.muted) {
                themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light)
            } else {
                themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright)
            }
        )
        binding.btnActivePipPin.visibility = if (snapshot.isAutoAlert) View.VISIBLE else View.GONE
    }

    private fun renderBabyWatchCard(watchSnapshot: BabyWatchState.Snapshot) {
        val store = cameraStore ?: return
        val config = store.getWatchConfig()
        val isActive = watchSnapshot.isWatching || config.enabled
        binding.babyWatchCard.isSelected = isActive

        if (isActive) {
            val camName = watchSnapshot.cameraName.ifBlank {
                config.cameraId?.let { store.getCamera(it)?.name }
                    ?: store.getCameras().firstOrNull()?.name
                    ?: "Camera"
            }
            val modes = buildList {
                if (config.motionEnabled) add("Motion")
                if (config.soundEnabled) add("Sound/Cry")
            }.joinToString(" + ").ifEmpty { "Idle" }
            binding.watchStatusTitle.text = context.getString(R.string.baby_watch_on_title_fmt, camName, modes)
            binding.watchStatusTitle.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))

            val lastAlert = watchSnapshot.lastAlertText
            binding.watchStatusSubtitle.text = if (!lastAlert.isNullOrBlank() && watchSnapshot.lastAlertTimeMs > 0L) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.UK).format(Date(watchSnapshot.lastAlertTimeMs))
                context.getString(R.string.baby_watch_last_alert_fmt, lastAlert, timeStr)
            } else {
                val linkParts = buildList {
                    if (config.soundEnabled && watchSnapshot.audioStatus.isNotBlank()) {
                        val level = if (watchSnapshot.audioStatus.startsWith("Listening")) {
                            " · ${watchSnapshot.audioLevelDbfs.roundToInt()} dB"
                        } else {
                            ""
                        }
                        add("Mic: ${watchSnapshot.audioStatus}$level")
                    }
                    if (config.motionEnabled && watchSnapshot.motionStatus.isNotBlank()) {
                        add("Motion: ${watchSnapshot.motionStatus}")
                    }
                }
                if (linkParts.isEmpty()) {
                    context.getString(R.string.baby_watch_ready_subtitle)
                } else {
                    linkParts.joinToString("   |   ")
                }
            }
            binding.btnWatchToggle.setText(R.string.baby_watch_disable)
            binding.btnWatchToggle.setTextColor(themeColor(R.attr.dandroidStatusDanger, android.R.color.holo_red_light))
        } else {
            binding.watchStatusTitle.setText(R.string.baby_watch_off_title)
            binding.watchStatusTitle.setTextColor(themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light))
            binding.watchStatusSubtitle.setText(R.string.baby_watch_off_subtitle)
            binding.btnWatchToggle.setText(R.string.baby_watch_enable)
            binding.btnWatchToggle.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))
        }

        binding.btnWatchMotion.text = context.getString(
            R.string.baby_watch_motion_fmt,
            if (config.motionEnabled) "ON" else "OFF"
        )
        binding.btnWatchSound.text = context.getString(
            R.string.baby_watch_sound_fmt,
            if (config.soundEnabled) "ON" else "OFF"
        )
        binding.btnWatchSensitivity.text = context.getString(
            R.string.baby_watch_sensitivity_fmt,
            config.sensitivity.label
        )
        binding.btnWatchAutoSound.text = context.getString(
            R.string.baby_watch_auto_sound_fmt,
            if (config.autoUnmuteOnAlert) "ON" else "OFF"
        )
    }

    private fun toggleBabyWatch() {
        val store = cameraStore ?: return
        val current = store.getWatchConfig()
        if (current.enabled) {
            store.saveWatchConfig(current.copy(enabled = false))
            BabyWatchService.stop(context)
            renderBabyWatchCard(BabyWatchState.current)
            return
        }

        val cameras = store.getCameras()
        val targetCam = current.cameraId?.let { id -> cameras.firstOrNull { it.id == id } }
            ?: cameras.firstOrNull { !it.isTapoHubDevice() }
            ?: cameras.firstOrNull()
        if (targetCam == null) {
            Toast.makeText(context, R.string.baby_watch_need_camera, Toast.LENGTH_SHORT).show()
            return
        }
        if (!ensureOverlayPermission()) return

        val next = current.copy(
            enabled = true,
            cameraId = targetCam.id,
            motionEnabled = if (!current.motionEnabled && !current.soundEnabled) true else current.motionEnabled
        )
        store.saveWatchConfig(next)
        BabyWatchService.start(context)
        renderBabyWatchCard(BabyWatchState.current)
    }

    private fun toggleWatchMotion() {
        val store = cameraStore ?: return
        val current = store.getWatchConfig()
        val nextMotion = !current.motionEnabled
        if (current.enabled && !nextMotion && !current.soundEnabled) {
            Toast.makeText(context, R.string.baby_watch_need_trigger, Toast.LENGTH_SHORT).show()
            return
        }
        val next = current.copy(motionEnabled = nextMotion)
        store.saveWatchConfig(next)
        if (next.enabled) BabyWatchService.reloadConfig(context)
        renderBabyWatchCard(BabyWatchState.current)
    }

    private fun toggleWatchSound() {
        val store = cameraStore ?: return
        val current = store.getWatchConfig()
        val nextSound = !current.soundEnabled
        if (current.enabled && !nextSound && !current.motionEnabled) {
            Toast.makeText(context, R.string.baby_watch_need_trigger, Toast.LENGTH_SHORT).show()
            return
        }
        val next = current.copy(soundEnabled = nextSound)
        store.saveWatchConfig(next)
        if (next.enabled) BabyWatchService.reloadConfig(context)
        renderBabyWatchCard(BabyWatchState.current)
    }

    private fun cycleWatchSensitivity() {
        val store = cameraStore ?: return
        val current = store.getWatchConfig()
        val next = current.copy(sensitivity = current.sensitivity.next())
        store.saveWatchConfig(next)
        if (next.enabled) BabyWatchService.reloadConfig(context)
        renderBabyWatchCard(BabyWatchState.current)
    }

    private fun toggleWatchAutoSound() {
        val store = cameraStore ?: return
        val current = store.getWatchConfig()
        val next = current.copy(autoUnmuteOnAlert = !current.autoUnmuteOnAlert)
        store.saveWatchConfig(next)
        if (next.enabled) BabyWatchService.reloadConfig(context)
        renderBabyWatchCard(BabyWatchState.current)
    }

    private fun renderDoorbellWatchCard(snapshot: DoorbellWatchState.Snapshot) {
        val store = cameraStore ?: return
        val config = store.getDoorbellWatchConfig()
        val isArmed = snapshot.isWatching || config.enabled
        val cameras = store.getCameras()
        val doorbell = config.doorbellCameraId?.let { id -> cameras.firstOrNull { it.id == id } }
            ?: cameras.firstOrNull { it.isDoorbell() }
        binding.doorbellWatchCard.isSelected = isArmed && doorbell != null

        if (isArmed && doorbell != null) {
            val label = snapshot.cameraName.ifBlank { doorbell.name }
            binding.doorbellStatusTitle.text = context.getString(R.string.doorbell_watch_on_title_fmt, label)
            binding.doorbellStatusTitle.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))
            binding.doorbellStatusSubtitle.text = if (snapshot.lastRingTimeMs > 0L) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.UK).format(Date(snapshot.lastRingTimeMs))
                context.getString(R.string.doorbell_watch_last_ring_fmt, timeStr)
            } else {
                context.getString(R.string.doorbell_watch_ready_subtitle)
            }
            binding.btnDoorbellToggle.setText(R.string.doorbell_watch_disable)
            binding.btnDoorbellToggle.setTextColor(themeColor(R.attr.dandroidStatusDanger, android.R.color.holo_red_light))
        } else {
            binding.doorbellStatusTitle.setText(R.string.doorbell_watch_off_title)
            binding.doorbellStatusTitle.setTextColor(themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light))
            binding.doorbellStatusSubtitle.setText(R.string.doorbell_watch_off_subtitle)
            binding.btnDoorbellToggle.setText(R.string.doorbell_watch_enable)
            binding.btnDoorbellToggle.setTextColor(themeColor(R.attr.dandroidAccentPrimary, R.color.accent_cyan_bright))
        }

        binding.btnDoorbellSound.text = context.getString(
            R.string.doorbell_watch_ring_sound_fmt,
            if (config.autoUnmuteOnRing) "ON" else "OFF"
        )
    }

    private fun toggleDoorbellWatch() {
        val store = cameraStore ?: return
        val current = store.getDoorbellWatchConfig()
        if (current.enabled) {
            store.saveDoorbellWatchConfig(current.copy(enabled = false))
            DoorbellWatchService.stop(context)
            renderDoorbellWatchCard(DoorbellWatchState.current)
            return
        }

        val cameras = store.getCameras()
        val doorbell = current.doorbellCameraId?.let { id -> cameras.firstOrNull { it.id == id } }
            ?: cameras.firstOrNull { it.isDoorbell() }
        if (doorbell == null) {
            Toast.makeText(context, R.string.doorbell_watch_need_doorbell, Toast.LENGTH_LONG).show()
            return
        }
        if (!ensureOverlayPermission()) return

        store.saveDoorbellWatchConfig(current.copy(enabled = true, doorbellCameraId = doorbell.id))
        DoorbellWatchService.start(context)
        renderDoorbellWatchCard(DoorbellWatchState.current)
    }

    private fun toggleDoorbellSound() {
        val store = cameraStore ?: return
        val current = store.getDoorbellWatchConfig()
        val next = current.copy(autoUnmuteOnRing = !current.autoUnmuteOnRing)
        store.saveDoorbellWatchConfig(next)
        if (next.enabled) DoorbellWatchService.reloadConfig(context)
        renderDoorbellWatchCard(DoorbellWatchState.current)
    }

    private fun testDoorbellPopup() {
        val store = cameraStore ?: return
        val config = store.getDoorbellWatchConfig()
        val cameras = store.getCameras()
        val doorbell = config.doorbellCameraId?.let { id -> cameras.firstOrNull { it.id == id } }
            ?: cameras.firstOrNull { it.isDoorbell() }
        if (doorbell == null) {
            Toast.makeText(context, R.string.doorbell_watch_need_doorbell, Toast.LENGTH_LONG).show()
            return
        }
        if (!ensureOverlayPermission()) return
        CameraPipService.startFromAlert(
            context = context,
            cameraId = doorbell.id,
            alertReason = context.getString(R.string.doorbell_alert_ringing),
            autoUnmute = config.autoUnmuteOnRing,
            autoHideSeconds = config.autoHideSeconds
        )
    }

    private fun launchFullscreenCamera(cameraId: String) {
        close()
        val intent = CameraViewerActivity.createIntent(context, cameraId)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun startFloatingPip(camera: CameraProfile) {
        if (!ensureOverlayPermission()) return
        CameraPipService.start(context, camera.id)
        Toast.makeText(
            context,
            context.getString(R.string.camera_pip_started_toast_fmt, camera.name),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun ensureOverlayPermission(): Boolean {
        if (Settings.canDrawOverlays(context)) return true
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
            Toast.makeText(context, R.string.camera_overlay_permission_prompt, Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.camera_overlay_permission_adb_hint, Toast.LENGTH_LONG).show()
        }
        return false
    }

    private fun confirmDeleteCamera(camera: CameraProfile) {
        val store = cameraStore ?: return
        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(context.getString(R.string.camera_remove_confirm_title_fmt, camera.name))
                .setMessage(R.string.camera_remove_confirm_message)
                .setPositiveButton(R.string.camera_action_remove) { _, _ ->
                    if (CameraPipState.current.cameraId == camera.id) {
                        CameraPipService.stop(context)
                    }
                    val watchConfig = store.getWatchConfig()
                    if (watchConfig.cameraId == camera.id || store.getCameras().size <= 1) {
                        store.saveWatchConfig(watchConfig.copy(enabled = false, cameraId = null))
                        BabyWatchService.stop(context)
                    }
                    val doorbellConfig = store.getDoorbellWatchConfig()
                    if (doorbellConfig.doorbellCameraId == camera.id || store.getCameras().size <= 1) {
                        store.saveDoorbellWatchConfig(doorbellConfig.copy(enabled = false, doorbellCameraId = null))
                        DoorbellWatchService.stop(context)
                    }
                    store.deleteCamera(camera.id)
                    renderCameras()
                    renderBabyWatchCard(BabyWatchState.current)
                    renderDoorbellWatchCard(DoorbellWatchState.current)
                }
                .setNegativeButton(android.R.string.cancel, null)
        )
    }

    private fun runLanScan() {
        if (isScanning) return
        val localIp = bindHostOverride ?: networkMonitor?.currentState()?.lanIpv4
        if (localIp.isNullOrBlank()) {
            Toast.makeText(context, R.string.camera_qr_no_lan_warning, Toast.LENGTH_LONG).show()
            return
        }

        isScanning = true
        updateLanSectionVisibility()
        binding.lanSummaryTitle.setText(R.string.smart_home_lan_scanning_title)
        binding.lanSummaryDetails.setText(R.string.smart_home_lan_scanning_details)

        try {
            scanExecutor.execute {
                val results = TapoLanScanner.scanSubnet(localIp)
                mainHandler.post {
                    if (!isOpen) return@post
                    isScanning = false
                    lastScannedDevices = results
                    renderLanSummary(results)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            isScanning = false
        }
    }

    private fun renderLanSummary(devices: List<DiscoveredLanDevice>?) {
        updateLanSectionVisibility()
        binding.lanDevicesListContainer.removeAllViews()
        if (devices == null) {
            binding.lanSummaryDetails.visibility = View.VISIBLE
            binding.lanSummaryTitle.setText(R.string.smart_home_lan_idle_title)
            binding.lanSummaryDetails.setText(R.string.smart_home_lan_idle_details)
            return
        }
        val rtsp = devices.filter { it.kind == DiscoveredKind.RTSP_CAMERA }
        val hubs = devices.filter { it.kind == DiscoveredKind.TAPO_HUB_OR_CAMERA }
        val smart = devices.filter { it.kind == DiscoveredKind.TAPO_SMART_DEVICE }

        binding.lanSummaryTitle.text = context.getString(
            R.string.smart_home_lan_counts_fmt,
            rtsp.size,
            hubs.size,
            smart.size
        )

        if (devices.isEmpty()) {
            binding.lanSummaryDetails.visibility = View.VISIBLE
            binding.lanSummaryDetails.setText(R.string.smart_home_lan_empty_details)
            return
        }

        binding.lanSummaryDetails.visibility = View.GONE
        val inflater = LayoutInflater.from(context)
        for (dev in devices) {
            val row = ItemLanDeviceBinding.inflate(inflater, binding.lanDevicesListContainer, false)
            row.lanDeviceTitle.text = dev.ip

            val isHub = !dev.rtspOpen && (dev.kind == DiscoveredKind.TAPO_HUB_OR_CAMERA || dev.hubPortsOpen)
            when {
                dev.rtspOpen -> {
                    row.lanDeviceSubtitle.text = dev.label
                    row.btnLanDevicePrimary.visibility = View.VISIBLE
                    row.btnLanDevicePrimary.setText(R.string.lan_action_add_camera)
                    row.btnLanDevicePrimary.setOnClickListener { openQrModal(prefillCamIp = dev.ip) }
                }

                isHub -> {
                    row.lanDeviceSubtitle.text = dev.label
                    row.btnLanDevicePrimary.visibility = View.VISIBLE
                    row.btnLanDevicePrimary.setText(R.string.lan_action_link_hub)
                    row.btnLanDevicePrimary.setOnClickListener { showLinkHubDialog(dev.ip) }

                    row.btnLanDeviceQr.visibility = View.VISIBLE
                    row.btnLanDeviceQr.setText(R.string.lan_action_phone_qr)
                    row.btnLanDeviceQr.setOnClickListener { openQrModal(prefillHubIp = dev.ip) }
                }

                else -> {
                    val linked = smartDeviceStore?.getDevices()?.any { it.host.trim() == dev.ip } == true
                    row.lanDeviceSubtitle.text = if (linked) {
                        "${dev.label} · ${context.getString(R.string.lan_device_linked_badge)}"
                    } else {
                        dev.label
                    }
                    row.btnLanDevicePrimary.visibility = View.VISIBLE
                    row.btnLanDevicePrimary.setText(R.string.lan_action_link_device)
                    row.btnLanDevicePrimary.setOnClickListener { showLinkSmartDeviceDialog(dev.ip) }

                    row.btnLanDeviceQr.visibility = View.VISIBLE
                    row.btnLanDeviceQr.setText(R.string.lan_action_phone_qr)
                    row.btnLanDeviceQr.setOnClickListener { openQrModal(prefillSmartIp = dev.ip) }
                }
            }
            binding.lanDevicesListContainer.addView(row.root)
        }
    }

    private fun showLinkSmartDeviceDialog(deviceIp: String) {
        val store = smartDeviceStore ?: return
        val savedHubPass = cameraStore?.getCameras()
            ?.firstOrNull { it.isTapoHubDevice() && it.password.isNotBlank() }
            ?.password
        val dp18 = AppTileRenderer.dpToPx(context, 18f).toInt()
        val input = EditText(context).apply {
            hint = context.getString(
                if (savedHubPass != null) R.string.smart_device_linking else R.string.hub_link_password_hint
            )
            if (savedHubPass != null) {
                setText(savedHubPass)
            }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light))
            setHintTextColor(themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light))
        }
        val wrapper = FrameLayout(context).apply {
            setPadding(dp18, dp18 / 2, dp18, 0)
            addView(input)
        }

        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(context.getString(R.string.smart_device_link_dialog_title_fmt, deviceIp))
                .setView(wrapper)
                .setPositiveButton(R.string.lan_action_link_device) { _, _ ->
                    val cloudPass = input.text?.toString().orEmpty()
                    if (cloudPass.isEmpty()) return@setPositiveButton
                    Toast.makeText(context, R.string.smart_device_linking, Toast.LENGTH_SHORT).show()
                    try {
                        smartExecutor.execute {
                            val result = TapoTpapClient.discoverDeviceInfo(deviceIp, cloudPass)
                            mainHandler.post {
                                if (!isOpen) return@post
                                result.onSuccess { state ->
                                    val id = "tapo-$deviceIp"
                                    store.saveDevice(
                                        SmartDeviceProfile(
                                            id = id,
                                            name = state.name,
                                            host = deviceIp,
                                            model = state.model,
                                            kind = state.kind,
                                            password = cloudPass,
                                            mac = state.mac
                                        )
                                    )
                                    smartDeviceStates[id] = state
                                    renderSmartDevices()
                                    renderLanSummary(lastScannedDevices)
                                    Toast.makeText(
                                        context,
                                        context.getString(
                                            R.string.smart_device_link_success_fmt,
                                            state.name,
                                            state.formatStatusLine()
                                        ),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        context.getString(
                                            R.string.smart_device_link_failed_fmt,
                                            err.message ?: "Unknown error"
                                        ),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        // Overlay closed cleanly.
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
        )
    }

    private fun showLinkHubDialog(hubIp: String) {
        val store = cameraStore ?: return
        val dp18 = AppTileRenderer.dpToPx(context, 18f).toInt()
        val input = EditText(context).apply {
            hint = context.getString(R.string.hub_link_password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setTextColor(themeColor(R.attr.dandroidTextPrimary, R.color.text_primary_light))
            setHintTextColor(themeColor(R.attr.dandroidTextMuted, R.color.text_muted_light))
        }
        val wrapper = FrameLayout(context).apply {
            setPadding(dp18, dp18 / 2, dp18, 0)
            addView(input)
        }

        showOverlaySafeDialog(
            AlertDialog.Builder(context, ThemeStore.resolveDialogTheme(context))
                .setTitle(context.getString(R.string.hub_link_dialog_title_fmt, hubIp))
                .setView(wrapper)
                .setPositiveButton(R.string.lan_action_link_hub) { _, _ ->
                    val cloudPass = input.text?.toString().orEmpty()
                    if (cloudPass.isEmpty()) return@setPositiveButton
                    Toast.makeText(context, R.string.hub_link_connecting, Toast.LENGTH_SHORT).show()
                    try {
                        scanExecutor.execute {
                            val result = TapoHubClient.discoverChildDevices(hubIp, cloudPass)
                            mainHandler.post {
                                if (!isOpen) return@post
                                result.onSuccess { children ->
                                    if (children.isEmpty()) {
                                        Toast.makeText(context, R.string.hub_link_empty, Toast.LENGTH_LONG).show()
                                        return@onSuccess
                                    }
                                    var firstDoorbellId: String? = null
                                    for (child in children) {
                                        val profileId = "hub-$hubIp-${child.deviceId}"
                                        store.saveCamera(
                                            CameraProfile(
                                                id = profileId,
                                                name = child.name,
                                                host = hubIp,
                                                port = CameraProfile.DEFAULT_HUB_STREAM_PORT,
                                                username = "admin",
                                                password = cloudPass,
                                                hdPath = "",
                                                pipPath = "",
                                                type = if (child.isDoorbell) {
                                                    CameraType.TAPO_HUB_DOORBELL
                                                } else {
                                                    CameraType.TAPO_HUB_CAMERA
                                                },
                                                defaultMuted = !child.isDoorbell,
                                                childDeviceId = child.deviceId,
                                                model = child.model
                                            )
                                        )
                                        if (child.isDoorbell && firstDoorbellId == null) {
                                            firstDoorbellId = profileId
                                        }
                                    }
                                    if (firstDoorbellId != null) {
                                        val dw = store.getDoorbellWatchConfig()
                                        if (dw.doorbellCameraId == null) {
                                            store.saveDoorbellWatchConfig(dw.copy(doorbellCameraId = firstDoorbellId))
                                        }
                                    }
                                    renderCameras()
                                    renderBabyWatchCard(BabyWatchState.current)
                                    renderDoorbellWatchCard(DoorbellWatchState.current)
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.hub_link_success_fmt, children.size),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }.onFailure { err ->
                                    val msg = err.message ?: "Unknown error"
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.hub_link_failed_fmt, msg),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        // Overlay closed cleanly.
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
        )
    }

    private fun openQrModal(
        prefillHubIp: String? = null,
        prefillCamIp: String? = null,
        prefillSmartIp: String? = null
    ) {
        val store = cameraStore ?: return
        val hostIp = bindHostOverride ?: networkMonitor?.currentState()?.lanIpv4
        if (hostIp.isNullOrBlank()) {
            Toast.makeText(context, R.string.camera_qr_no_lan_warning, Toast.LENGTH_LONG).show()
            return
        }

        stopSetupServer()
        val generation = ++sessionGeneration
        val server = CameraSetupServer(
            cameraStore = store,
            hostAddress = hostIp,
            onCamerasChanged = {
                mainHandler.post {
                    if (!isOpen || generation != sessionGeneration) return@post
                    renderCameras()
                    renderBabyWatchCard(BabyWatchState.current)
                    renderDoorbellWatchCard(DoorbellWatchState.current)
                    binding.cameraQrStatusText.setText(R.string.camera_qr_status_saved)
                }
            },
            smartDeviceStore = smartDeviceStore,
            onSmartDevicesChanged = {
                mainHandler.post {
                    if (!isOpen || generation != sessionGeneration) return@post
                    refreshSmartDevices()
                    renderLanSummary(lastScannedDevices)
                    binding.cameraQrStatusText.setText(R.string.camera_qr_status_saved)
                }
            }
        )

        val baseSetupUrl = try {
            server.startSession()
        } catch (_: IOException) {
            server.stopSession()
            Toast.makeText(context, R.string.camera_qr_start_failed, Toast.LENGTH_LONG).show()
            return
        }

        val setupUrl = buildString {
            append(baseSetupUrl)
            if (!prefillHubIp.isNullOrBlank()) {
                append("&hubIp=").append(URLEncoder.encode(prefillHubIp, StandardCharsets.UTF_8.name()))
            }
            if (!prefillCamIp.isNullOrBlank()) {
                append("&camIp=").append(URLEncoder.encode(prefillCamIp, StandardCharsets.UTF_8.name()))
            }
            if (!prefillSmartIp.isNullOrBlank()) {
                append("&smartIp=").append(URLEncoder.encode(prefillSmartIp, StandardCharsets.UTF_8.name()))
            }
        }

        activeSetupServer = server
        val qrSizePx = AppTileRenderer.dpToPx(context, 210f).toInt().coerceAtLeast(210)
        val bitmap = QrCodeRenderer.render(setupUrl, sizePx = qrSizePx)
        releaseQrBitmap()
        activeQrBitmap = bitmap
        binding.cameraQrTitleText.setText(R.string.camera_qr_title)
        binding.cameraQrInstructionsText.setText(R.string.camera_qr_instructions)
        binding.cameraQrCodeImage.setImageBitmap(bitmap)
        binding.cameraQrUrlText.text = setupUrl
        binding.cameraQrStatusText.setText(R.string.camera_qr_status_waiting)

        binding.smartHomePanel.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        binding.cameraQrModalOverlay.visibility = View.VISIBLE
        binding.btnCloseCameraQrModal.post { binding.btnCloseCameraQrModal.requestFocus() }
    }

    private fun stopSetupServer() {
        activeSetupServer?.stopSession()
        activeSetupServer = null
    }

    private fun releaseQrBitmap() {
        binding.cameraQrCodeImage.setImageDrawable(null)
        activeQrBitmap?.recycle()
        activeQrBitmap = null
    }

    companion object {
        internal fun tadoGridColumns(roomCount: Int): Int = if (roomCount >= 5) 3 else 2

        internal fun smartDeviceGridColumns(deviceCount: Int): Int = if (deviceCount >= 5) 3 else 2

        internal fun cameraGridColumns(cameraCount: Int): Int = if (cameraCount == 3 || cameraCount >= 5) 3 else 2

        internal fun formatCamerasSummary(
            totalCount: Int,
            pipActive: Boolean,
            babyWatchActive: Boolean,
            doorbellActive: Boolean
        ): String {
            if (totalCount <= 0) return ""
            val cameraLabel = if (totalCount == 1) "camera" else "cameras"
            val parts = ArrayList<String>(4)
            parts += "$totalCount $cameraLabel"
            if (pipActive) parts += "PiP live"
            if (babyWatchActive) parts += "Baby Watch ON"
            if (doorbellActive) parts += "Doorbell armed"
            if (parts.size == 1) parts += "Ready"
            return parts.joinToString(" · ")
        }

        internal fun formatSmartDevicesSummary(totalCount: Int, states: Map<String, TapoDeviceState>): String {
            if (totalCount <= 0) return ""
            val deviceLabel = if (totalCount == 1) "device" else "devices"
            val parts = ArrayList<String>(3)
            parts += "$totalCount $deviceLabel"
            if (states.isNotEmpty()) {
                val onCount = states.values.count { it.online && it.isOn }
                parts += if (onCount > 0) "$onCount ON" else "All off"
                val totalWatts = states.values
                    .filter { it.online && (it.currentPowerMw ?: 0) > 0 }
                    .sumOf { it.currentPowerMw ?: 0 } / 1000.0
                if (totalWatts >= 0.1) {
                    parts += String.format(Locale.US, "%.1f W", totalWatts)
                }
            }
            return parts.joinToString(" · ")
        }
    }
}
