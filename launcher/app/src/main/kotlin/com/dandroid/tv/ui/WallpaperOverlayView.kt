package com.dandroid.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import com.dandroid.tv.R
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.databinding.ItemWallpaperThumbBinding
import com.dandroid.tv.databinding.OverlayWallpapersBinding
import com.dandroid.tv.model.BuiltinPreset
import com.dandroid.tv.model.RotationInterval
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode
import com.dandroid.tv.upload.PhotoUploadServer
import com.dandroid.tv.upload.QrCodeRenderer
import java.io.IOException

/**
 * Full-screen frosted D-pad wallpaper picker & on-demand QR phone upload modal.
 * Guarantees [PhotoUploadServer] is stopped immediately on modal close, overlay close, or detach.
 */
class WallpaperOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(ThemeStore.ensureThemedContext(context), attrs) {

    private val binding = OverlayWallpapersBinding.inflate(LayoutInflater.from(getContext()), this, true)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var wallpaperStore: WallpaperStore? = null
    private var networkMonitor: NetworkStatusMonitor? = null
    private var onConfigChangedCallback: ((WallpaperConfig) -> Unit)? = null
    private var onCloseCallback: (() -> Unit)? = null
    private var bindHostOverride: String? = null

    private var currentConfig: WallpaperConfig = WallpaperConfig()
    private var isOpen: Boolean = false
    private var sessionGeneration: Long = 0L
    private var importedCountInSession: Int = 0

    internal var activeUploadServer: PhotoUploadServer? = null
        private set
    private var activeQrBitmap: Bitmap? = null
    private val activeThumbBitmaps = mutableListOf<Bitmap>()

    private val intervalChips = listOf(
        binding.chipInterval1m to RotationInterval.ONE_MIN,
        binding.chipInterval5m to RotationInterval.FIVE_MIN,
        binding.chipInterval15m to RotationInterval.FIFTEEN_MIN,
        binding.chipInterval30m to RotationInterval.THIRTY_MIN
    )

    private val presetCards = listOf(
        binding.presetDarkAurora to BuiltinPreset.DARK_AURORA,
        binding.presetWarmSunset to BuiltinPreset.WARM_SUNSET,
        binding.presetDeepHorizon to BuiltinPreset.DEEP_HORIZON
    )

    init {
        binding.chipModeStatic.setOnClickListener {
            updateConfig(currentConfig.copy(mode = WallpaperMode.STATIC))
        }
        binding.chipModeRotation.setOnClickListener {
            updateConfig(currentConfig.copy(mode = WallpaperMode.ROTATION))
        }

        for ((chip, interval) in intervalChips) {
            chip.setOnClickListener {
                updateConfig(currentConfig.copy(interval = interval))
            }
        }

        for ((card, preset) in presetCards) {
            card.setOnClickListener {
                val nextPhotoId = if (currentConfig.mode == WallpaperMode.STATIC) {
                    null
                } else {
                    currentConfig.selectedPhotoId
                }
                updateConfig(
                    currentConfig.copy(
                        selectedPreset = preset,
                        selectedPhotoId = nextPhotoId
                    )
                )
            }
        }

        binding.btnAddPhotosPhone.setOnClickListener { openQrModal() }
        binding.btnCloseQrModal.setOnClickListener { closeQrModal() }
        binding.btnCloseWallpapers.setOnClickListener { close() }
    }

    /** Mounts wallpaper state into the picker and moves initial D-pad focus inside the overlay. */
    @JvmOverloads
    fun open(
        store: WallpaperStore,
        networkMonitor: NetworkStatusMonitor,
        onConfigChanged: (WallpaperConfig) -> Unit,
        onClose: () -> Unit,
        bindHostOverride: String? = null
    ) {
        stopUploadServer()
        clearQrModalState(restoreFocus = false)
        clearUploadedPhotoThumbnails()

        this.wallpaperStore = store
        this.networkMonitor = networkMonitor
        this.onConfigChangedCallback = onConfigChanged
        this.onCloseCallback = onClose
        this.bindHostOverride = bindHostOverride
        this.currentConfig = store.getConfig()
        this.isOpen = true
        this.sessionGeneration++

        renderModeAndIntervalChips()
        renderPresetCards()
        refreshUploadedPhotos()
        binding.chipModeStatic.requestFocus()
    }

    /** Closes the QR modal, stops any running upload server, recycles thumbnails cleanly, and notifies [onClose]. */
    fun close() {
        sessionGeneration++
        mainHandler.removeCallbacksAndMessages(null)
        stopUploadServer()
        clearQrModalState(restoreFocus = false)
        clearUploadedPhotoThumbnails()
        isOpen = false

        val callback = onCloseCallback
        onCloseCallback = null
        onConfigChangedCallback = null
        wallpaperStore = null
        networkMonitor = null
        callback?.invoke()
    }

    fun isQrModalVisible(): Boolean = binding.qrModalOverlay.visibility == View.VISIBLE

    fun isUploadServerRunning(): Boolean = activeUploadServer?.isRunning() == true

    /** Starts the on-demand [PhotoUploadServer], renders its session QR code, and shows the modal. */
    fun openQrModal() {
        val store = wallpaperStore ?: return
        val monitor = networkMonitor ?: return
        if (!isOpen) return

        stopUploadServer()
        importedCountInSession = 0

        val detectedLanIp = bindHostOverride ?: monitor.getLocalIpv4()
        val bindHost = detectedLanIp ?: FALLBACK_BIND_HOST
        val gen = sessionGeneration
        val server = PhotoUploadServer(
            wallpaperStore = store,
            hostAddress = bindHost,
            preferredPort = DEFAULT_UPLOAD_PORT,
            onPhotoImported = { _ ->
                mainHandler.post {
                    if (isOpen && sessionGeneration == gen) {
                        importedCountInSession++
                        binding.qrUploadStatusText.text = context.getString(
                            R.string.wp_qr_status_imported_fmt,
                            importedCountInSession
                        )
                        refreshUploadedPhotos()
                    }
                }
            }
        )

        try {
            val uploadUrl = server.startSession()
            activeUploadServer = server

            val qrBitmap = QrCodeRenderer.render(uploadUrl, QR_SIZE_PX)
            clearQrImageAndBitmap()
            activeQrBitmap = qrBitmap
            binding.qrCodeImage.setImageBitmap(qrBitmap)
            binding.qrUrlText.text = uploadUrl
            binding.qrUploadStatusText.setText(
                if (detectedLanIp == null && bindHostOverride == null) {
                    R.string.wp_qr_no_lan_warning
                } else {
                    R.string.wp_qr_status_waiting
                }
            )
            binding.qrModalOverlay.visibility = View.VISIBLE
            binding.btnCloseQrModal.requestFocus()
        } catch (_: IOException) {
            server.stopSession()
            activeUploadServer = null
            Toast.makeText(context, R.string.wp_qr_start_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Stops the upload server immediately, hides the QR modal, and returns D-pad focus to the picker. */
    fun closeQrModal() {
        stopUploadServer()
        clearQrModalState(restoreFocus = isOpen)
    }

    override fun onDetachedFromWindow() {
        sessionGeneration++
        mainHandler.removeCallbacksAndMessages(null)
        stopUploadServer()
        clearQrModalState(restoreFocus = false)
        clearUploadedPhotoThumbnails()
        super.onDetachedFromWindow()
    }

    private fun updateConfig(nextConfig: WallpaperConfig) {
        val store = wallpaperStore ?: return
        currentConfig = nextConfig
        store.saveConfig(nextConfig)
        renderModeAndIntervalChips()
        renderPresetCards()
        refreshUploadedPhotoSelectionBadges()
        onConfigChangedCallback?.invoke(nextConfig)
    }

    private fun renderModeAndIntervalChips() {
        val isRotation = currentConfig.mode == WallpaperMode.ROTATION
        binding.chipModeStatic.isSelected = !isRotation
        binding.chipModeRotation.isSelected = isRotation

        for ((chip, interval) in intervalChips) {
            chip.isEnabled = isRotation
            chip.isFocusable = isRotation
            chip.isFocusableInTouchMode = isRotation
            chip.alpha = if (isRotation) 1.0f else DISABLED_CHIP_ALPHA
            chip.isSelected = isRotation && currentConfig.interval == interval
        }
    }

    private fun renderPresetCards() {
        val activePreset = currentConfig.selectedPreset ?: BuiltinPreset.DARK_AURORA
        val showingUploadedStatic =
            currentConfig.mode == WallpaperMode.STATIC && currentConfig.selectedPhotoId != null

        for ((card, preset) in presetCards) {
            card.isSelected = !showingUploadedStatic && activePreset == preset
        }
    }

    private fun refreshUploadedPhotos() {
        val store = wallpaperStore ?: return
        clearUploadedPhotoThumbnails()

        val photos = store.listUploadedPhotos()
        if (photos.isEmpty()) {
            binding.uploadedPhotosEmptyText.visibility = View.VISIBLE
            binding.uploadedPhotosScroll.visibility = View.GONE
            return
        }

        binding.uploadedPhotosEmptyText.visibility = View.GONE
        binding.uploadedPhotosScroll.visibility = View.VISIBLE

        val inflater = LayoutInflater.from(context)
        for ((index, photo) in photos.withIndex()) {
            val itemBinding = ItemWallpaperThumbBinding.inflate(
                inflater,
                binding.uploadedPhotosContainer,
                false
            )
            val thumb = store.decodeSampledBitmap(photo.file, THUMB_MAX_WIDTH, THUMB_MAX_HEIGHT)
            if (thumb != null) {
                activeThumbBitmaps += thumb
                itemBinding.thumbImage.setImageBitmap(thumb)
            }

            val isSelectedPhoto = currentConfig.selectedPhotoId == photo.id
            itemBinding.root.tag = photo.id
            itemBinding.root.isSelected = isSelectedPhoto
            itemBinding.thumbActiveBadge.visibility = if (isSelectedPhoto) View.VISIBLE else View.GONE

            itemBinding.btnUsePhoto.setOnClickListener {
                updateConfig(currentConfig.copy(selectedPhotoId = photo.id))
            }
            itemBinding.btnDeletePhoto.setOnClickListener {
                deleteUploadedPhoto(photo.id, index)
            }
            binding.uploadedPhotosContainer.addView(itemBinding.root)
        }
    }

    private fun refreshUploadedPhotoSelectionBadges() {
        val container = binding.uploadedPhotosContainer
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val photoId = child.tag as? String ?: continue
            val isSelected = currentConfig.selectedPhotoId == photoId
            child.isSelected = isSelected
            child.findViewById<View>(R.id.thumbActiveBadge)?.visibility =
                if (isSelected) View.VISIBLE else View.GONE
        }
    }

    private fun deleteUploadedPhoto(photoId: String, deletedIndex: Int) {
        val store = wallpaperStore ?: return
        if (!store.deletePhoto(photoId)) return

        if (currentConfig.selectedPhotoId == photoId) {
            val nextConfig = currentConfig.copy(
                selectedPhotoId = null,
                selectedPreset = currentConfig.selectedPreset ?: BuiltinPreset.DARK_AURORA
            )
            currentConfig = nextConfig
            store.saveConfig(nextConfig)
            renderPresetCards()
            onConfigChangedCallback?.invoke(nextConfig)
        }

        refreshUploadedPhotos()

        if (isOpen && findFocus() == null) {
            val count = binding.uploadedPhotosContainer.childCount
            if (count > 0) {
                val targetCard = binding.uploadedPhotosContainer.getChildAt(deletedIndex.coerceAtMost(count - 1))
                targetCard.findViewById<View>(R.id.btnDeletePhoto)?.requestFocus()
                    ?: targetCard.findViewById<View>(R.id.btnUsePhoto)?.requestFocus()
            } else {
                binding.btnAddPhotosPhone.requestFocus()
            }
        }
    }

    private fun stopUploadServer() {
        val server = activeUploadServer
        activeUploadServer = null
        server?.stopSession()
    }

    private fun clearQrModalState(restoreFocus: Boolean) {
        binding.qrModalOverlay.visibility = View.GONE
        clearQrImageAndBitmap()
        binding.qrUrlText.text = ""
        if (restoreFocus && isOpen) {
            binding.btnAddPhotosPhone.requestFocus()
        }
    }

    private fun clearQrImageAndBitmap() {
        binding.qrCodeImage.setImageDrawable(null)
        val old = activeQrBitmap
        activeQrBitmap = null
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
    }

    private fun clearUploadedPhotoThumbnails() {
        val container = binding.uploadedPhotosContainer
        for (i in 0 until container.childCount) {
            container.getChildAt(i)
                .findViewById<ImageView>(R.id.thumbImage)
                ?.setImageDrawable(null)
        }
        container.removeAllViews()
        for (bitmap in activeThumbBitmaps) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        activeThumbBitmaps.clear()
    }

    companion object {
        private const val FALLBACK_BIND_HOST = "0.0.0.0"
        private const val DEFAULT_UPLOAD_PORT = 8080
        private const val QR_SIZE_PX = 420
        private const val THUMB_MAX_WIDTH = 320
        private const val THUMB_MAX_HEIGHT = 180
        private const val DISABLED_CHIP_ALPHA = 0.45f
    }
}
