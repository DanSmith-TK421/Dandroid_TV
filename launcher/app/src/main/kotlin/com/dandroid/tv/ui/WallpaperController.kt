package com.dandroid.tv.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import com.dandroid.tv.R
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.model.BuiltinPreset
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode

/**
 * Manages the double-buffered home wallpaper canvas with 350 ms alpha crossfades,
 * automatic rotation timers, and a strict maximum of two live decoded bitmaps.
 */
class WallpaperController(
    private val primaryView: ImageView,
    private val secondaryView: ImageView,
    private val wallpaperStore: WallpaperStore
) {

    private val handler = Handler(Looper.getMainLooper())
    private val layerBitmaps = HashMap<ImageView, Bitmap?>(2)

    private var activeLayer: ImageView = primaryView
    private var inactiveLayer: ImageView = secondaryView
    private var currentConfig: WallpaperConfig = WallpaperConfig()
    private var rotationIndex: Int = 0
    private var hasRenderedInitial: Boolean = false
    private var lastRenderedPhotoId: String? = null
    private var transitionGeneration: Long = 0L

    var isRotating: Boolean = false
        private set

    private val rotationRunnable = object : Runnable {
        override fun run() {
            if (!isRotating || currentConfig.mode != WallpaperMode.ROTATION) return
            advanceRotation()
            if (isRotating) {
                handler.postDelayed(this, currentConfig.interval.millis)
            }
        }
    }

    /** Applies [config] immediately and starts rotation if [WallpaperMode.ROTATION] is active. */
    fun applyConfig(config: WallpaperConfig) {
        stopRotation()
        currentConfig = config
        rotationIndex = 0

        val fallbackPreset = config.selectedPreset ?: BuiltinPreset.DARK_AURORA
        when (config.mode) {
            WallpaperMode.STATIC -> {
                val photoId = config.selectedPhotoId
                val decoded = photoId?.let { id ->
                    wallpaperStore.listUploadedPhotos()
                        .firstOrNull { it.id == id }
                        ?.let { wallpaperStore.decodeSampledBitmap(it.file) }
                }
                if (decoded != null) {
                    showBitmap(decoded, photoId)
                } else {
                    showPreset(fallbackPreset)
                }
            }

            WallpaperMode.ROTATION -> {
                val photos = wallpaperStore.listUploadedPhotos()
                if (photos.isNotEmpty()) {
                    val startIndex = config.selectedPhotoId?.let { targetId ->
                        photos.indexOfFirst { it.id == targetId }.takeIf { it >= 0 }
                    } ?: 0
                    rotationIndex = startIndex
                    val selectedPhoto = photos[startIndex]
                    val decoded = wallpaperStore.decodeSampledBitmap(selectedPhoto.file)
                    if (decoded != null) {
                        showBitmap(decoded, selectedPhoto.id)
                    } else {
                        showPreset(fallbackPreset)
                    }
                } else {
                    showPreset(fallbackPreset)
                }
                startRotation()
            }
        }
    }

    /** Starts the periodic rotation timer when configured for [WallpaperMode.ROTATION]. */
    fun startRotation() {
        if (currentConfig.mode != WallpaperMode.ROTATION || isRotating) return
        isRotating = true
        handler.removeCallbacks(rotationRunnable)
        handler.postDelayed(rotationRunnable, currentConfig.interval.millis)
    }

    /** Cancels any scheduled rotation callbacks while leaving the current wallpaper visible. */
    fun stopRotation() {
        isRotating = false
        handler.removeCallbacks(rotationRunnable)
    }

    /** Stops timers, cancels active animations, and recycles any held wallpaper bitmaps. */
    fun release() {
        ++transitionGeneration
        stopRotation()
        primaryView.animate().cancel()
        secondaryView.animate().cancel()
        releaseLayer(primaryView, resetAlpha = false)
        releaseLayer(secondaryView, resetAlpha = true)
    }

    private fun advanceRotation() {
        val photos = wallpaperStore.listUploadedPhotos()
        if (photos.isEmpty()) {
            showPreset(currentConfig.selectedPreset ?: BuiltinPreset.DARK_AURORA)
            return
        }

        rotationIndex = (rotationIndex + 1) % photos.size
        val nextPhoto = photos[rotationIndex]
        if (photos.size == 1 && nextPhoto.id == lastRenderedPhotoId && hasRenderedInitial) {
            return
        }
        val decoded = wallpaperStore.decodeSampledBitmap(nextPhoto.file)
        if (decoded != null) {
            showBitmap(decoded, nextPhoto.id)
        } else {
            showPreset(currentConfig.selectedPreset ?: BuiltinPreset.DARK_AURORA)
        }
    }

    private fun showBitmap(bitmap: Bitmap, photoId: String) {
        lastRenderedPhotoId = photoId
        transitionToLayer { target ->
            target.setImageBitmap(bitmap)
            layerBitmaps[target] = bitmap
        }
    }

    private fun showPreset(preset: BuiltinPreset) {
        lastRenderedPhotoId = null
        val resId = presetDrawableRes(preset)
        transitionToLayer { target ->
            target.setImageResource(resId)
        }
    }

    private inline fun transitionToLayer(assignContent: (ImageView) -> Unit) {
        if (!hasRenderedInitial) {
            releaseLayer(activeLayer, resetAlpha = false)
            assignContent(activeLayer)
            activeLayer.alpha = 1f
            inactiveLayer.alpha = 0f
            hasRenderedInitial = true
            return
        }

        primaryView.animate().cancel()
        secondaryView.animate().cancel()

        val incoming = inactiveLayer
        val outgoing = activeLayer
        releaseLayer(incoming, resetAlpha = false)
        assignContent(incoming)

        incoming.alpha = 0f
        incoming.bringToFront()
        activeLayer = incoming
        inactiveLayer = outgoing

        val generation = ++transitionGeneration
        incoming.animate()
            .alpha(1f)
            .setDuration(CROSSFADE_DURATION_MS)
            .withEndAction {
                if (generation == transitionGeneration) {
                    releaseLayer(outgoing, resetAlpha = true)
                }
            }
            .start()
    }

    private fun releaseLayer(layer: ImageView, resetAlpha: Boolean) {
        if (resetAlpha) {
            layer.alpha = 0f
        }
        layer.setImageDrawable(null)
        val oldBitmap = layerBitmaps.remove(layer)
        val retainedBitmap = layerBitmaps.values.firstOrNull()
        if (oldBitmap != null && oldBitmap !== retainedBitmap && !oldBitmap.isRecycled) {
            oldBitmap.recycle()
        }
    }

    private fun presetDrawableRes(preset: BuiltinPreset): Int = when (preset) {
        BuiltinPreset.DARK_AURORA -> R.drawable.wp_aurora
        BuiltinPreset.WARM_SUNSET -> R.drawable.wp_sunset
        BuiltinPreset.DEEP_HORIZON -> R.drawable.wp_horizon
    }

    companion object {
        private const val CROSSFADE_DURATION_MS = 350L
    }
}
