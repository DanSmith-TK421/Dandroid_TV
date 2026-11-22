package com.dandroid.tv.upload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.model.UploadedPhoto
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PhotoUploadServerTest {

    private lateinit var context: Context
    private lateinit var photosDir: File
    private lateinit var store: WallpaperStore
    private var activeServer: PhotoUploadServer? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        photosDir = Files.createTempDirectory("dandroid-upload-test").toFile()
        store = WallpaperStore(context, photosDir)
    }

    @After
    fun tearDown() {
        activeServer?.stopSession()
        activeServer = null
        photosDir.deleteRecursively()
    }

    @Test
    fun qrCodeRenderer_producesSquareBitmapForUploadUrl() {
        val bitmap = QrCodeRenderer.render("http://192.168.86.41:8080/?token=abc", sizePx = 256)

        assertEquals(256, bitmap.width)
        assertEquals(256, bitmap.height)

        var sawDark = false
        var sawLight = false
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                if (r < 32 && g < 32 && b < 32) sawDark = true
                if (r > 220 && g > 220 && b > 220) sawLight = true
                if (sawDark && sawLight) break
            }
            if (sawDark && sawLight) break
        }

        assertTrue("QR bitmap must contain dark pixels", sawDark)
        assertTrue("QR bitmap must contain light pixels", sawLight)
    }

    @Test
    fun getRoot_rejectsMissingOrWrongTokenWith401() {
        val server = createServer()
        server.startSession()

        assertEquals(401, getResponse("http://127.0.0.1:${server.boundPort}/").first)
        assertEquals(401, getResponse("http://127.0.0.1:${server.boundPort}/?token=wrong").first)
        assertEquals(401, getResponse("http://127.0.0.1:${server.boundPort}/?token=").first)
    }

    @Test
    fun getRoot_servesUploadFormWithValidToken() {
        val server = createServer()
        val url = server.startSession()
        val token = server.activeToken
        assertNotNull(token)
        assertTrue(Regex("^[0-9a-f]{32}$").matches(token!!))
        assertEquals("http://127.0.0.1:${server.boundPort}/?token=$token", url)

        val (status, body) = getResponse(url)
        assertEquals(200, status)
        assertTrue("Expected <form in HTML", body.contains("<form", ignoreCase = true))
        assertTrue(
            "Expected multipart/form-data in HTML",
            body.contains("multipart/form-data", ignoreCase = true)
        )
        assertTrue(
            "Expected action=\"/upload?token=$token\" in HTML",
            body.contains("action=\"/upload?token=$token\"")
        )
        assertTrue(
            "Expected <input type=\"file\" in HTML",
            body.contains("<input", ignoreCase = true) && body.contains("type=\"file\"", ignoreCase = true)
        )
        assertTrue("Expected multi-file input in HTML", body.contains("multiple", ignoreCase = true))
        assertFalse("Must not reference external HTTP URLs", body.contains("http://"))
        assertFalse("Must not reference external HTTPS URLs", body.contains("https://"))
    }

    @Test
    fun postUpload_rejectsBadToken401_rejectsTraversalAndNonImage400_rejectsOver20Mb413() {
        val imported = mutableListOf<UploadedPhoto>()
        val server = createServer(onPhotoImported = { imported += it })
        server.startSession()
        val token = server.activeToken!!
        val validPng = createSolidPngBytes(48, 32)

        // 1) Bad token -> 401
        val badTokenCode = postMultipart(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=bad",
            fieldName = "photos",
            fileName = "ok.png",
            partContentType = "image/png",
            payload = validPng
        )
        assertEquals(401, badTokenCode)

        // 2) Non-image text payload in multipart upload -> 400
        val nonImageMultipartCode = postMultipart(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=$token",
            fieldName = "photos",
            fileName = "../../evil.txt",
            partContentType = "text/plain",
            payload = "definitely not a png".toByteArray(Charsets.UTF_8)
        )
        assertEquals(400, nonImageMultipartCode)

        // 3) Raw non-multipart text POST -> 400
        val rawTextCode = postRawBytes(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=$token",
            contentType = "text/plain",
            payload = "plain text body".toByteArray(Charsets.UTF_8)
        )
        assertEquals(400, rawTextCode)

        // 4) Declared Content-Length > 20 MiB (20_971_520) -> 413 immediately from headers
        val overLimitLength = 20_971_521L
        val declaredOversizeCode = sendOversizedHeaderPost(
            port = server.boundPort,
            token = token,
            declaredContentLength = overLimitLength
        )
        assertEquals(413, declaredOversizeCode)

        assertTrue("No invalid uploads should trigger callback", imported.isEmpty())
        assertTrue("No invalid uploads should be written to disk", store.listUploadedPhotos().isEmpty())
    }

    @Test
    fun postUpload_validPngStoresUuidFileInWallpaperStoreAndTriggersCallback() {
        val imported = mutableListOf<UploadedPhoto>()
        val server = createServer(onPhotoImported = { imported += it })
        server.startSession()
        val token = server.activeToken!!
        val validPng = createSolidPngBytes(120, 80)

        val code = postMultipart(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=$token",
            fieldName = "photos",
            fileName = "../../evil.png",
            partContentType = "image/png",
            payload = validPng
        )

        assertEquals(200, code)
        assertEquals(1, imported.size)
        val photo = imported.single()
        assertEquals(photosDir.canonicalFile, photo.file.parentFile?.canonicalFile)
        assertTrue(
            "Filename '${photo.file.name}' must be <uuid>.img",
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.img$")
                .matches(photo.file.name)
        )
        assertFalse(File(photosDir.parentFile, "evil.png").exists())
        assertFalse(File(photosDir, "evil.png").exists())
        assertTrue(photo.file.exists())
        assertEquals(listOf(photo.id), store.listUploadedPhotos().map { it.id })
    }

    @Test
    fun postUpload_multipleValidImagesImportAllAndCleanUpTempFiles() {
        val tmpDir = File(System.getProperty("java.io.tmpdir") ?: ".")
        val beforeTempFiles = tmpDir.listFiles { _, name ->
            name.startsWith("dandroid-upload-")
        }?.map { it.name }?.toSet().orEmpty()

        val imported = mutableListOf<UploadedPhoto>()
        val server = createServer(onPhotoImported = { imported += it })
        server.startSession()
        val token = server.activeToken!!

        val pngBytes1 = createMinimal1x1PngBytes(16, 32, 64)
        val pngBytes2 = createMinimal1x1PngBytes(120, 40, 200)
        val code = postMultipartMultiple(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=$token",
            parts = listOf(
                MultipartPart("photos", "first.png", "image/png", pngBytes1),
                MultipartPart("photos", "second.png", "image/png", pngBytes2)
            )
        )

        assertEquals(200, code)
        assertEquals(2, imported.size)
        assertEquals(imported.map { it.id }.toSet(), store.listUploadedPhotos().map { it.id }.toSet())

        val afterTempFiles = tmpDir.listFiles { _, name ->
            name.startsWith("dandroid-upload-")
        }?.map { it.name }?.toSet().orEmpty()
        assertEquals("Temp upload files must be cleaned up", emptySet<String>(), afterTempFiles - beforeTempFiles)

        // Also exercise NanoHTTPD's disk-backed >= 1024-byte body bucket path with JPEG
        val largeJpegBytes = createPatternedImageBytes(256, 256, Bitmap.CompressFormat.JPEG)
        assertTrue("Expected payload >= 1024 bytes", largeJpegBytes.size >= 1024)
        val largeCode = postMultipart(
            url = "http://127.0.0.1:${server.boundPort}/upload?token=$token",
            fieldName = "photos",
            fileName = "wallpaper.jpg",
            partContentType = "image/jpeg",
            payload = largeJpegBytes
        )
        assertEquals(200, largeCode)
        assertEquals(3, imported.size)
    }

    @Test
    fun startSession_fallsBackToEphemeralPortWhenPreferredPortOccupied() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            val occupiedPort = occupied.localPort
            val server = createServer(preferredPort = occupiedPort)
            val url = server.startSession()

            assertTrue(server.isRunning())
            assertTrue(server.boundPort > 0)
            assertTrue("Expected fallback off occupied port $occupiedPort", server.boundPort != occupiedPort)
            assertEquals("http://127.0.0.1:${server.boundPort}/?token=${server.activeToken}", url)
            assertEquals(200, getResponse(url).first)
        }
    }

    @Test
    fun stopSession_closesSocketImmediatelyAndMarksNotRunning() {
        val server = createServer()
        server.startSession()
        val boundPort = server.boundPort

        assertTrue(server.isRunning())
        assertNotNull(server.activeToken)
        assertTrue(boundPort > 0)

        server.stopSession()

        assertFalse(server.isRunning())
        assertNull(server.activeToken)

        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", boundPort), 1_000)
            }
            fail("Expected ConnectException when connecting to stopped server port $boundPort")
        } catch (_: ConnectException) {
            // Expected immediate TCP refusal
        } catch (_: IOException) {
            // Also acceptable immediate socket failure
        }
    }

    private fun createServer(
        preferredPort: Int = 0,
        onPhotoImported: (UploadedPhoto) -> Unit = {}
    ): PhotoUploadServer {
        val server = PhotoUploadServer(
            wallpaperStore = store,
            hostAddress = "127.0.0.1",
            preferredPort = preferredPort,
            onPhotoImported = onPhotoImported
        )
        activeServer = server
        return server
    }

    private fun getResponse(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 3_000
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private data class MultipartPart(
        val fieldName: String,
        val fileName: String,
        val contentType: String,
        val payload: ByteArray
    )

    private fun postMultipart(
        url: String,
        fieldName: String,
        fileName: String,
        partContentType: String,
        payload: ByteArray
    ): Int = postMultipartMultiple(
        url = url,
        parts = listOf(MultipartPart(fieldName, fileName, partContentType, payload))
    )

    private fun postMultipartMultiple(
        url: String,
        parts: List<MultipartPart>
    ): Int {
        val boundary = "----DandroidTestBoundary7d9e"
        val bodyBytes = ByteArrayOutputStream().apply {
            for (part in parts) {
                write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                write(
                    "Content-Disposition: form-data; name=\"${part.fieldName}\"; filename=\"${part.fileName}\"\r\n"
                        .toByteArray(Charsets.UTF_8)
                )
                write("Content-Type: ${part.contentType}\r\n\r\n".toByteArray(Charsets.UTF_8))
                write(part.payload)
                write("\r\n".toByteArray(Charsets.UTF_8))
            }
            write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        return postRawBytes(
            url = url,
            contentType = "multipart/form-data; boundary=$boundary",
            payload = bodyBytes
        )
    }

    private fun postRawBytes(url: String, contentType: String, payload: ByteArray): Int {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3_000
            readTimeout = 3_000
            setFixedLengthStreamingMode(payload.size)
            setRequestProperty("Content-Type", contentType)
        }
        return try {
            conn.outputStream.use { it.write(payload) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    private fun sendOversizedHeaderPost(
        port: Int,
        token: String,
        declaredContentLength: Long
    ): Int {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            val requestHeader = buildString {
                append("POST /upload?token=$token HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                append("Content-Type: multipart/form-data; boundary=----DandroidOversize\r\n")
                append("Content-Length: $declaredContentLength\r\n")
                append("Connection: close\r\n\r\n")
            }
            socket.getOutputStream().apply {
                write(requestHeader.toByteArray(Charsets.US_ASCII))
                flush()
            }
            val statusLine = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                ?: throw AssertionError("Expected HTTP 413 status line, got EOF")
            val parts = statusLine.split(' ')
            assertTrue("Unexpected HTTP status line: $statusLine", parts.size >= 2)
            return parts[1].toInt()
        }
    }

    private fun createMinimal1x1PngBytes(r: Int, g: Int, b: Int): ByteArray {
        fun writeChunk(out: DataOutputStream, type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply {
                update(typeBytes)
                update(data)
            }
            out.writeInt(data.size)
            out.write(typeBytes)
            out.write(data)
            out.writeInt(crc.value.toInt())
        }

        val ihdr = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { d ->
                d.writeInt(1) // width
                d.writeInt(1) // height
                d.writeByte(8) // bit depth
                d.writeByte(2) // RGB
                d.writeByte(0) // compression
                d.writeByte(0) // filter
                d.writeByte(0) // interlace
            }
        }.toByteArray()

        val idat = ByteArrayOutputStream().apply {
            DeflaterOutputStream(this).use { deflater ->
                deflater.write(byteArrayOf(0, r.toByte(), g.toByte(), b.toByte()))
            }
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
                writeChunk(out, "IHDR", ihdr)
                writeChunk(out, "IDAT", idat)
                writeChunk(out, "IEND", ByteArray(0))
            }
        }.toByteArray()
    }

    private fun createPatternedImageBytes(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            Color.rgb((x * 7 + y) and 0xFF, (x xor y) and 0xFF, (y * 11) and 0xFF)
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(format, 95, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    private fun createSolidPngBytes(width: Int, height: Int): ByteArray =
        createSolidImageBytes(width, height, Bitmap.CompressFormat.PNG)

    private fun createSolidImageBytes(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(24, 64, 128))
        return ByteArrayOutputStream().use { out ->
            bmp.compress(format, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
