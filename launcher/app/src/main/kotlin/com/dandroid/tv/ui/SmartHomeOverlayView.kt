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
import com.dandroid.tv.R
import com.dandroid.tv.camera.CameraPipService
import com.dandroid.tv.camera.CameraPipState
import com.dandroid.tv.camera.DiscoveredKind
import com.dandroid.tv.camera.DiscoveredLanDevice
import com.dandroid.tv.camera.TapoLanScanner
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.databinding.ItemCameraCardBinding
import com.dandroid.tv.databinding.OverlaySmartHomeBinding
import com.dandroid.tv.model.CameraProfile
import com.dandroid.tv.upload.CameraSetupServer
import com.dandroid.tv.upload.QrCodeRenderer
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Full-screen frosted Smart Home & Cameras overlay supporting phone QR setup, read-only LAN
 * Tapo/RTSP discovery, fullscreen live RTSP launch, and floating Picture-in-Picture controls.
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
        binding.btnActivePipMute.setOnClickListener { CameraPipService.toggleMute(context) }
        binding.btnActivePipStop.setOnClickListener { CameraPipService.stop(context) }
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
        renderCameras()
        renderActivePipBar(CameraPipState.current)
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
        closeQrModal(restoreFocus = false)
        onCloseCallback?.invoke()
    }

    override fun onDetachedFromWindow() {
        isOpen = false
        CameraPipState.unregisterListener(pipListener)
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
        binding.activePipSubtitle.text = "${snapshot.corner.label} · $status"
        binding.btnActivePipMute.setText(
            if (snapshot.muted) R.string.camera_action_unmute else R.string.camera_action_mute
        )
    }

    private fun launchFullscreenCamera(cameraId: String) {
        close()
        context.startActivity(CameraViewerActivity.createIntent(context, cameraId))
    }

    private fun startFloatingPip(camera: CameraProfile) {
        if (!Settings.canDrawOverlays(context)) {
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
            return
        }
        CameraPipService.start(context, camera.id)
        Toast.makeText(
            context,
            context.getString(R.string.camera_pip_started_toast_fmt, camera.name),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun confirmDeleteCamera(camera: CameraProfile) {
        AlertDialog.Builder(context, R.style.Theme_DandroidTv_Dialog)
            .setTitle(context.getString(R.string.camera_remove_confirm_title_fmt, camera.name))
            .setMessage(R.string.camera_remove_confirm_message)
            .setPositiveButton(R.string.camera_action_remove) { _, _ ->
                if (CameraPipState.current.cameraId == camera.id) {
                    CameraPipService.stop(context)
                }
                cameraStore?.deleteCamera(camera.id)
                renderCameras()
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
