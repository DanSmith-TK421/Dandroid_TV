package com.dandroid.tv.ui

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.dandroid.tv.R
import com.dandroid.tv.camera.BabyWatchService
import com.dandroid.tv.camera.BabyWatchState
import com.dandroid.tv.camera.CameraPipService
import com.dandroid.tv.camera.CameraPipState
import com.dandroid.tv.camera.DiscoveredKind
import com.dandroid.tv.camera.DiscoveredLanDevice
import com.dandroid.tv.camera.DoorbellWatchService
import com.dandroid.tv.camera.DoorbellWatchState
import com.dandroid.tv.camera.TapoLanScanner
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.databinding.ItemCameraCardBinding
import com.dandroid.tv.databinding.OverlaySmartHomeBinding
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.upload.CameraSetupServer
import com.dandroid.tv.upload.QrCodeRenderer
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Full-screen frosted Smart Home & Cameras overlay supporting phone QR setup, read-only LAN
 * Tapo/RTSP discovery, fullscreen live RTSP launch, floating Picture-in-Picture controls
 * (corner, size, sound), and background Baby Watch Mode (motion + cry/sound auto-PiP).
 */
class SmartHomeOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val binding = OverlaySmartHomeBinding.inflate(LayoutInflater.from(context), this, true)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dandroid-smart-home-scan").apply { isDaemon = true }
    }

    private var cameraStore: CameraStore? = null
    private var networkMonitor: NetworkStatusMonitor? = null
    private var onCloseCallback: (() -> Unit)? = null
    private var bindHostOverride: String? = null

    private var isOpen: Boolean = false
    private var isScanning: Boolean = false
    private var sessionGeneration: Long = 0L
    private var lastScannedDevices: List<DiscoveredLanDevice>? = null

    internal var activeSetupServer: CameraSetupServer? = null
        private set
    private var activeQrBitmap: Bitmap? = null

    private val pipListener: (CameraPipState.Snapshot) -> Unit = { snapshot ->
        renderActivePipBar(snapshot)
    }

    private val watchListener: (BabyWatchState.Snapshot) -> Unit = { snapshot ->
        renderBabyWatchCard(snapshot)
    }

    private val doorbellListener: (DoorbellWatchState.Snapshot) -> Unit = { snapshot ->
        renderDoorbellWatchCard(snapshot)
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
    }

    fun open(
        store: CameraStore,
        monitor: NetworkStatusMonitor,
        onClose: () -> Unit,
        bindHostOverride: String? = null
    ) {
        this.cameraStore = store
        this.networkMonitor = monitor
        this.onCloseCallback = onClose
        this.bindHostOverride = bindHostOverride
        this.isOpen = true

        CameraPipState.registerListener(pipListener)
        BabyWatchState.registerListener(watchListener)
        DoorbellWatchState.registerListener(doorbellListener)
        renderCameras()
        renderActivePipBar(CameraPipState.current)
        renderBabyWatchCard(BabyWatchState.current)
        renderDoorbellWatchCard(DoorbellWatchState.current)
        renderLanSummary(lastScannedDevices)
        closeQrModal(restoreFocus = false)

        binding.btnAddCameraQr.post { binding.btnAddCameraQr.requestFocus() }
    }

    fun isQrModalVisible(): Boolean = binding.cameraQrModalOverlay.visibility == View.VISIBLE

    fun closeQrModal(restoreFocus: Boolean = true) {
        sessionGeneration += 1L
        stopSetupServer()
        binding.cameraQrModalOverlay.visibility = View.GONE
        binding.smartHomePanel.descendantFocusability = FOCUS_AFTER_DESCENDANTS
        releaseQrBitmap()
        if (restoreFocus && isOpen) {
            binding.btnAddCameraQr.post { binding.btnAddCameraQr.requestFocus() }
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
        super.onDetachedFromWindow()
    }

    private fun renderCameras() {
        val store = cameraStore ?: return
        val cameras = store.getCameras()
        binding.camerasListContainer.removeAllViews()

        if (cameras.isEmpty()) {
            binding.camerasEmptyGuide.visibility = View.VISIBLE
            return
        }

        binding.camerasEmptyGuide.visibility = View.GONE
        val inflater = LayoutInflater.from(context)
        for (camera in cameras) {
            val card = ItemCameraCardBinding.inflate(inflater, binding.camerasListContainer, false)
            card.cameraCardName.text = camera.name
            card.cameraCardEndpoint.text = camera.redactedEndpoint()

            card.btnCameraFullscreen.setOnClickListener { launchFullscreenCamera(camera.id) }
            card.btnCameraPip.setOnClickListener { startFloatingPip(camera) }
            card.btnCameraRemove.setOnClickListener { confirmDeleteCamera(camera) }

            binding.camerasListContainer.addView(card.root)
        }
    }

    private fun renderActivePipBar(snapshot: CameraPipState.Snapshot) {
        if (!snapshot.isRunning || snapshot.cameraName.isEmpty()) {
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
            ContextCompat.getColor(
                context,
                if (snapshot.muted) R.color.text_primary_light else R.color.accent_cyan_bright
            )
        )
        binding.btnActivePipPin.visibility = if (snapshot.isAutoAlert) View.VISIBLE else View.GONE
    }

    private fun renderBabyWatchCard(watchSnapshot: BabyWatchState.Snapshot) {
        val store = cameraStore ?: return
        val config = store.getWatchConfig()
        val isActive = watchSnapshot.isWatching || config.enabled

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
            binding.watchStatusTitle.setTextColor(ContextCompat.getColor(context, R.color.accent_cyan_bright))

            val lastAlert = watchSnapshot.lastAlertText
            binding.watchStatusSubtitle.text = if (!lastAlert.isNullOrBlank() && watchSnapshot.lastAlertTimeMs > 0L) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.UK).format(Date(watchSnapshot.lastAlertTimeMs))
                context.getString(R.string.baby_watch_last_alert_fmt, lastAlert, timeStr)
            } else {
                context.getString(R.string.baby_watch_ready_subtitle)
            }
            binding.btnWatchToggle.setText(R.string.baby_watch_disable)
            binding.btnWatchToggle.setTextColor(ContextCompat.getColor(context, android.R.color.holo_red_light))
        } else {
            binding.watchStatusTitle.setText(R.string.baby_watch_off_title)
            binding.watchStatusTitle.setTextColor(ContextCompat.getColor(context, R.color.text_primary_light))
            binding.watchStatusSubtitle.setText(R.string.baby_watch_off_subtitle)
            binding.btnWatchToggle.setText(R.string.baby_watch_enable)
            binding.btnWatchToggle.setTextColor(ContextCompat.getColor(context, R.color.accent_cyan_bright))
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

        if (isArmed && doorbell != null) {
            val label = snapshot.cameraName.ifBlank { doorbell.name }
            binding.doorbellStatusTitle.text = context.getString(R.string.doorbell_watch_on_title_fmt, label)
            binding.doorbellStatusTitle.setTextColor(ContextCompat.getColor(context, R.color.accent_cyan_bright))
            binding.doorbellStatusSubtitle.text = if (snapshot.lastRingTimeMs > 0L) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.UK).format(Date(snapshot.lastRingTimeMs))
                context.getString(R.string.doorbell_watch_last_ring_fmt, timeStr)
            } else {
                context.getString(R.string.doorbell_watch_ready_subtitle)
            }
            binding.btnDoorbellToggle.setText(R.string.doorbell_watch_disable)
            binding.btnDoorbellToggle.setTextColor(ContextCompat.getColor(context, android.R.color.holo_red_light))
        } else {
            binding.doorbellStatusTitle.setText(R.string.doorbell_watch_off_title)
            binding.doorbellStatusTitle.setTextColor(ContextCompat.getColor(context, R.color.text_primary_light))
            binding.doorbellStatusSubtitle.setText(R.string.doorbell_watch_off_subtitle)
            binding.btnDoorbellToggle.setText(R.string.doorbell_watch_enable)
            binding.btnDoorbellToggle.setTextColor(ContextCompat.getColor(context, R.color.accent_cyan_bright))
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
        context.startActivity(CameraViewerActivity.createIntent(context, cameraId))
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
        AlertDialog.Builder(context, R.style.Theme_DandroidTv_Dialog)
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
            .show()
    }

    private fun runLanScan() {
        if (isScanning) return
        val localIp = bindHostOverride ?: networkMonitor?.currentState()?.lanIpv4
        if (localIp.isNullOrBlank()) {
            Toast.makeText(context, R.string.camera_qr_no_lan_warning, Toast.LENGTH_LONG).show()
            return
        }

        isScanning = true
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
        if (devices == null) {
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
            binding.lanSummaryDetails.setText(R.string.smart_home_lan_empty_details)
            return
        }

        binding.lanSummaryDetails.text = buildString {
            for ((idx, dev) in devices.take(8).withIndex()) {
                if (idx > 0) append('\n')
                append(dev.ip).append(" · ").append(dev.label)
            }
            if (devices.size > 8) {
                append("\n+").append(devices.size - 8).append(" more")
            }
        }
    }

    private fun openQrModal() {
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
            }
        )

        val setupUrl = try {
            server.startSession()
        } catch (_: IOException) {
            server.stopSession()
            Toast.makeText(context, R.string.camera_qr_start_failed, Toast.LENGTH_LONG).show()
            return
        }

        activeSetupServer = server
        val qrSizePx = AppTileRenderer.dpToPx(context, 210f).toInt().coerceAtLeast(210)
        val bitmap = QrCodeRenderer.render(setupUrl, sizePx = qrSizePx)
        releaseQrBitmap()
        activeQrBitmap = bitmap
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
}
