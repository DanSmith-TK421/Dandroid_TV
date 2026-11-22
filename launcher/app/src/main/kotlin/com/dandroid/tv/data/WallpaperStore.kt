package com.dandroid.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.dandroid.tv.model.BuiltinPreset
import com.dandroid.tv.model.RotationInterval
import com.dandroid.tv.model.UploadedPhoto
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Persists wallpaper settings and manages validated user-uploaded photos with a strict
 * `<= 1920x1080` sampled decoding budget to protect 2 GB RAM hardware.
 */
class WallpaperStore(
    private val context: Context,
    private val photosDir: File = File(context.filesDir, "wallpapers")
) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Loads persisted wallpaper configuration or returns the Milestone 1 default. */
    fun getConfig(): WallpaperConfig {
        if (!prefs.getBoolean(KEY_HAS_CONFIG, false)) {
            return WallpaperConfig()
        }

        val mode = parseEnum(prefs.getString(KEY_MODE, null), WallpaperMode.STATIC)
        val interval = parseEnum(prefs.getString(KEY_INTERVAL, null), RotationInterval.FIVE_MIN)
        val presetName = prefs.getString(KEY_SELECTED_PRESET, null)
        val selectedPreset = if (presetName == null) {
            null
        } else {
            enumValues<BuiltinPreset>().firstOrNull { it.name == presetName }
        }
        val selectedPhotoId = prefs.getString(KEY_SELECTED_PHOTO_ID, null)

        return WallpaperConfig(
            mode = mode,
            interval = interval,
            selectedPreset = selectedPreset,
            selectedPhotoId = selectedPhotoId
        )
    }

    /** Saves wallpaper configuration atomically in SharedPreferences. */
    fun saveConfig(config: WallpaperConfig) {
        prefs.edit()
            .putBoolean(KEY_HAS_CONFIG, true)
            .putString(KEY_MODE, config.mode.name)
            .putString(KEY_INTERVAL, config.interval.name)
            .putString(KEY_SELECTED_PRESET, config.selectedPreset?.name)
            .putString(KEY_SELECTED_PHOTO_ID, config.selectedPhotoId)
            .apply()
    }

    /** Lists valid uploaded photos stored inside [photosDir], newest first. */
    fun listUploadedPhotos(): List<UploadedPhoto> {
        if (!photosDir.exists() || !photosDir.isDirectory) return emptyList()
        val files = photosDir.listFiles { file ->
            file.isFile && file.name.endsWith(PHOTO_EXTENSION)
        } ?: return emptyList()

        return files.map { file ->
            UploadedPhoto(
                id = file.name.removeSuffix(PHOTO_EXTENSION),
                file = file,
                addedAtEpochMs = file.lastModified()
            )
        }.sortedWith(
            compareByDescending<UploadedPhoto> { it.addedAtEpochMs }
                .thenBy { it.id }
        )
    }

    /**
     * Validates JPEG/PNG magic bytes and decodable dimensions, then writes bytes under a safe
     * random UUID filename inside [photosDir].
     */
    fun importPhoto(bytes: ByteArray): Result<UploadedPhoto> {
        if (bytes.isEmpty() || !hasSupportedImageMagic(bytes)) {
            return Result.failure(IllegalArgumentException("Unsupported image header"))
        }

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (e: RuntimeException) {
            return Result.failure(IllegalArgumentException("Corrupt or undecodable image payload", e))
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return Result.failure(IllegalArgumentException("Corrupt or undecodable image payload"))
        }

        var target: File? = null
        return try {
            if (!photosDir.exists() && !photosDir.mkdirs()) {
                return Result.failure(IOException("Unable to create wallpaper directory"))
            }
            val id = UUID.randomUUID().toString()
            val file = File(photosDir, "$id$PHOTO_EXTENSION")
            target = file
            file.writeBytes(bytes)
            val timestamp = System.currentTimeMillis()
            file.setLastModified(timestamp)
            Result.success(UploadedPhoto(id = id, file = file, addedAtEpochMs = timestamp))
        } catch (e: IOException) {
            target?.delete()
            Result.failure(e)
        }
    }

    /** Safely deletes an uploaded photo inside [photosDir], rejecting traversal IDs. */
    fun deletePhoto(photoId: String): Boolean {
        if (!SAFE_ID_REGEX.matches(photoId)) return false
        val target = File(photosDir, "$photoId$PHOTO_EXTENSION")
        val isInsidePhotosDir = try {
            target.canonicalFile.parentFile == photosDir.canonicalFile
        } catch (_: IOException) {
            false
        }
        if (!isInsidePhotosDir || !target.exists() || !target.isFile) {
            return false
        }
        return target.delete()
    }

    /**
     * Decodes [file] using `inJustDecodeBounds` + power-of-two `inSampleSize` so the returned
     * bitmap never exceeds [maxWidth] x [maxHeight] (default 1920x1080).
     */
    fun decodeSampledBitmap(
        file: File,
        maxWidth: Int = MAX_DECODE_WIDTH,
        maxHeight: Int = MAX_DECODE_HEIGHT
    ): Bitmap? {
        if (!file.exists() || !file.isFile || maxWidth <= 0 || maxHeight <= 0) {
            return null
        }

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeFile(file.absolutePath, bounds)
        } catch (_: RuntimeException) {
            return null
        }
        val rawWidth = bounds.outWidth
        val rawHeight = bounds.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) {
            return null
        }

        val sampleSize = computeInSampleSize(rawWidth, rawHeight, maxWidth, maxHeight)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = try {
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: RuntimeException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null

        if (decoded.width <= maxWidth && decoded.height <= maxHeight) {
            return decoded
        }

        val scale = minOf(
            maxWidth.toFloat() / decoded.width.toFloat(),
            maxHeight.toFloat() / decoded.height.toFloat()
        )
        val targetWidth = (decoded.width * scale).toInt().coerceIn(1, maxWidth)
        val targetHeight = (decoded.height * scale).toInt().coerceIn(1, maxHeight)
        val scaled = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
    }

    private fun computeInSampleSize(
        rawWidth: Int,
        rawHeight: Int,
        maxWidth: Int,
        maxHeight: Int
    ): Int {
        var sampleSize = 1
        // Use ceiling division so non-multiple dimensions also stay strictly <= max bounds.
        while (((rawWidth + sampleSize - 1) / sampleSize) > maxWidth ||
            ((rawHeight + sampleSize - 1) / sampleSize) > maxHeight
        ) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun hasSupportedImageMagic(bytes: ByteArray): Boolean {
        val isPng = bytes.size >= PNG_MAGIC.size &&
            PNG_MAGIC.indices.all { idx -> bytes[idx] == PNG_MAGIC[idx] }
        if (isPng) return true

        return bytes.size >= JPEG_MAGIC.size &&
            JPEG_MAGIC.indices.all { idx -> bytes[idx] == JPEG_MAGIC[idx] }
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, default: T): T {
        if (raw == null) return default
        return enumValues<T>().firstOrNull { it.name == raw } ?: default
    }

    companion object {
        private const val PREFS_NAME = "dandroid_wallpaper_prefs"
        private const val KEY_HAS_CONFIG = "has_config"
        private const val KEY_MODE = "mode"
        private const val KEY_INTERVAL = "interval"
        private const val KEY_SELECTED_PRESET = "selected_preset"
        private const val KEY_SELECTED_PHOTO_ID = "selected_photo_id"

        private const val PHOTO_EXTENSION = ".img"
        private const val MAX_DECODE_WIDTH = 1920
        private const val MAX_DECODE_HEIGHT = 1080

        private val SAFE_ID_REGEX = Regex("^[a-zA-Z0-9-]+$")
        private val PNG_MAGIC = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        )
        private val JPEG_MAGIC = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()
        )
    }
}
