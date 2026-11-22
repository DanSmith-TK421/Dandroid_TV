package com.dandroid.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.dandroid.tv.model.BuiltinPreset
import com.dandroid.tv.model.RotationInterval
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WallpaperStoreTest {

    private lateinit var context: Context
    private lateinit var photosDir: File
    private lateinit var store: WallpaperStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        photosDir = Files.createTempDirectory("dandroid-wp-test").toFile()
        store = WallpaperStore(context, photosDir)
    }

    @After
    fun tearDown() {
        photosDir.deleteRecursively()
    }

    @Test
    fun importPhoto_rejectsNonImageBytesAndGeneratesUuidFilename() {
        val textResult = store.importPhoto("hello world".toByteArray())
        assertTrue(textResult.isFailure)
        assertTrue(photosDir.listFiles().isNullOrEmpty())

        val truncatedPngHeader = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        )
        val corruptResult = store.importPhoto(truncatedPngHeader)
        assertTrue(corruptResult.isFailure)
        assertTrue(photosDir.listFiles().isNullOrEmpty())

        val validPng = createSolidPngBytes(120, 80)
        val okResult = store.importPhoto(validPng)
        assertTrue("Expected importPhoto success, got ${okResult.exceptionOrNull()}", okResult.isSuccess)

        val uploaded = okResult.getOrThrow()
        assertEquals(photosDir.canonicalFile, uploaded.file.parentFile?.canonicalFile)
        assertTrue(
            "Filename '${uploaded.file.name}' must be <uuid>.img",
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.img$")
                .matches(uploaded.file.name)
        )
        assertTrue(uploaded.file.exists())
        assertEquals(listOf(uploaded.id), store.listUploadedPhotos().map { it.id })

        val validJpeg = createSolidImageBytes(120, 80, Bitmap.CompressFormat.JPEG)
        val jpegResult = store.importPhoto(validJpeg)
        assertTrue("Expected JPEG importPhoto success, got ${jpegResult.exceptionOrNull()}", jpegResult.isSuccess)
        val uploadedJpeg = jpegResult.getOrThrow()
        assertTrue(uploadedJpeg.file.exists())
        assertEquals(setOf(uploaded.id, uploadedJpeg.id), store.listUploadedPhotos().map { it.id }.toSet())
    }

    @Test
    fun decodeSampledBitmap_downsamplesOversizedImageBelow1920x1080() {
        val uhdPng = createSolidPngBytes(3840, 2160)
        val importedUhd = store.importPhoto(uhdPng).getOrThrow()

        val decodedUhd = store.decodeSampledBitmap(importedUhd.file, maxWidth = 1920, maxHeight = 1080)
        assertNotNull(decodedUhd)
        assertTrue("width ${decodedUhd!!.width} must be <= 1920", decodedUhd.width in 1..1920)
        assertTrue("height ${decodedUhd.height} must be <= 1080", decodedUhd.height in 1..1080)

        // Also guard non-16:9 oversized dimensions (3000x2000) where naive Android sampleSize leaves > 1080
        val nonStandardPng = createSolidPngBytes(3000, 2000)
        val importedNonStd = store.importPhoto(nonStandardPng).getOrThrow()

        val decodedNonStd = store.decodeSampledBitmap(importedNonStd.file, maxWidth = 1920, maxHeight = 1080)
        assertNotNull(decodedNonStd)
        assertTrue("width ${decodedNonStd!!.width} must be <= 1920", decodedNonStd.width in 1..1920)
        assertTrue("height ${decodedNonStd.height} must be <= 1080", decodedNonStd.height in 1..1080)
    }

    @Test
    fun configRoundTrip_persistsModeIntervalAndPreset() {
        val defaultConfig = store.getConfig()
        assertEquals(WallpaperMode.STATIC, defaultConfig.mode)
        assertEquals(RotationInterval.FIVE_MIN, defaultConfig.interval)
        assertEquals(BuiltinPreset.DARK_AURORA, defaultConfig.selectedPreset)
        assertNull(defaultConfig.selectedPhotoId)

        val rotationPresetConfig = WallpaperConfig(
            mode = WallpaperMode.ROTATION,
            interval = RotationInterval.FIFTEEN_MIN,
            selectedPreset = BuiltinPreset.WARM_SUNSET,
            selectedPhotoId = null
        )
        store.saveConfig(rotationPresetConfig)
        assertEquals(rotationPresetConfig, store.getConfig())

        val customPhotoConfig = WallpaperConfig(
            mode = WallpaperMode.STATIC,
            interval = RotationInterval.ONE_MIN,
            selectedPreset = null,
            selectedPhotoId = "custom-photo-uuid"
        )
        store.saveConfig(customPhotoConfig)
        assertEquals(customPhotoConfig, store.getConfig())
    }

    @Test
    fun deletePhoto_removesFileFromDisk() {
        val uploaded = store.importPhoto(createSolidPngBytes(64, 64)).getOrThrow()
        assertTrue(uploaded.file.exists())

        assertFalse(store.deletePhoto("../evil"))
        assertFalse(store.deletePhoto("non-existent-id"))
        assertTrue(store.deletePhoto(uploaded.id))
        assertFalse(uploaded.file.exists())
        assertTrue(store.listUploadedPhotos().isEmpty())
    }

    private fun createSolidPngBytes(width: Int, height: Int): ByteArray =
        createSolidImageBytes(width, height, Bitmap.CompressFormat.PNG)

    private fun createSolidImageBytes(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(16, 32, 64))
        return ByteArrayOutputStream().use { out ->
            bmp.compress(format, 95, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
