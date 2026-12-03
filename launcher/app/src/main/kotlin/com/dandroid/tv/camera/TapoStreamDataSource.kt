package com.dandroid.tv.camera

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.dandroid.tv.model.CameraProfile
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class TapoStreamCipherParams(
    val aesKey: ByteArray,
    val aesIv: ByteArray,
    val encrypted: Boolean
)

/**
 * Media3 [DataSource] streaming MPEG-TS (`video/mp2t`) directly from a Tapo H200 hub (or Tapo
 * camera) on TCP port 8800 using HTTP Digest auth, `Key-Exchange` AES-128-CBC decryption, and
 * `--device-stream-boundary--` multipart framing.
 */
@OptIn(UnstableApi::class)
class TapoStreamDataSource(
    private val camera: CameraProfile,
    private val forPip: Boolean
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val camera: CameraProfile,
        private val forPip: Boolean
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = TapoStreamDataSource(camera, forPip)
    }

    private var activeUri: Uri? = null
    private var socket: Socket? = null
    private var input: BufferedInputStream? = null
    private var cipherParams: TapoStreamCipherParams? = null
    private var responseEncrypted: Boolean = true

    private var currentPartBuffer: ByteArray = ByteArray(0)
    private var currentPartOffset: Int = 0
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        activeUri = dataSpec.uri
        transferInitializing(dataSpec)

        val host = camera.host.trim()
        val port = camera.port.takeIf { it in 1..65535 } ?: CameraProfile.DEFAULT_HUB_STREAM_PORT
        val pathAndQuery = buildStreamRequestUri(camera.childDeviceId)

        val tcpSocket = Socket()
        socket = tcpSocket
        tcpSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        tcpSocket.soTimeout = READ_TIMEOUT_MS

        // Reuse ONE BufferedInputStream across both HTTP responses and the multipart TS stream.
        val bufferedIn = BufferedInputStream(tcpSocket.getInputStream(), 32768)
        input = bufferedIn
        val output = tcpSocket.getOutputStream()

        // Step 1: Initial unauthenticated POST -> expects 401 Digest challenge
        writeHttpPost(output, host, port, pathAndQuery, authHeader = null)
        val challengeResp = readHttpResponse(bufferedIn)
        if (challengeResp.statusCode != 401) {
            throw IOException("Expected 401 Digest challenge from Tapo stream, got ${challengeResp.statusCode}")
        }
        val wwwAuth = challengeResp.headers["www-authenticate"].orEmpty()
        val passwordHash = selectDigestPasswordHash(camera.password, wwwAuth)
        val authHeader = buildDigestAuth(
            username = "admin",
            passwordHash = passwordHash,
            method = "POST",
            requestUri = pathAndQuery,
            wwwAuthenticate = wwwAuth
        ) ?: throw IOException("Unsupported Digest challenge from Tapo hub")

        // Step 2: Authenticated POST -> expects 200 OK with Key-Exchange header
        writeHttpPost(output, host, port, pathAndQuery, authHeader = authHeader)
        val authResp = readHttpResponseHeadersOnly(bufferedIn)
        if (authResp.statusCode != 200) {
            throw IOException("Tapo stream authentication failed: HTTP ${authResp.statusCode}")
        }

        val keyExchange = authResp.headers["key-exchange"].orEmpty()
        val xIfEncrypt = authResp.headers["x-if-encrypt"].orEmpty()
        responseEncrypted = xIfEncrypt != "0"
        cipherParams = deriveStreamCipherParams(
            keyExchangeHeader = keyExchange,
            wwwAuthenticateHeader = wwwAuth,
            cloudPassword = camera.password,
            encryptedByDefault = responseEncrypted
        )

        // Step 3: Send preview stream request JSON inside multipart client boundary
        val resolution = if (forPip) "VGA" else "HD"
        val previewJson =
            """{"params":{"preview":{"audio":["default"],"channels":[0],"resolutions":["$resolution"]},"method":"get"},"seq":1,"type":"request"}"""
        val previewBytes = previewJson.toByteArray(StandardCharsets.UTF_8)
        val partFrame = buildString {
            append("----client-stream-boundary--\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ").append(previewBytes.size).append("\r\n\r\n")
            append(previewJson)
            append("\r\n")
        }
        output.write(partFrame.toByteArray(StandardCharsets.UTF_8))
        output.flush()

        currentPartBuffer = ByteArray(0)
        currentPartOffset = 0
        opened = true
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (currentPartOffset >= currentPartBuffer.size) {
            val nextChunk = readNextMediaTsChunk() ?: return C.RESULT_END_OF_INPUT
            currentPartBuffer = nextChunk
            currentPartOffset = 0
        }
        val available = currentPartBuffer.size - currentPartOffset
        val toCopy = length.coerceAtMost(available)
        System.arraycopy(currentPartBuffer, currentPartOffset, buffer, offset, toCopy)
        currentPartOffset += toCopy
        bytesTransferred(toCopy)
        return toCopy
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        activeUri = null
        currentPartBuffer = ByteArray(0)
        currentPartOffset = 0
        runCatching { input?.close() }
        input = null
        runCatching { socket?.close() }
        socket = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun readNextMediaTsChunk(): ByteArray? {
        val stream = input ?: return null
        while (true) {
            val line = readAsciiLineOrNull(stream) ?: return null
            if (!isStreamBoundaryLine(line)) {
                continue
            }
            if (isStreamEndBoundaryLine(line)) {
                return null
            }

            // Parse part headers until blank line
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val hLine = readAsciiLineOrNull(stream) ?: return null
                if (hLine.isEmpty()) break
                val colon = hLine.indexOf(':')
                if (colon > 0) {
                    headers[hLine.substring(0, colon).trim().lowercase(Locale.US)] =
                        hLine.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: continue
            if (contentLength <= 0 || contentLength > MAX_PART_BYTES) continue
            val rawBody = readExactBytes(stream, contentLength)
            val contentType = headers["content-type"].orEmpty().lowercase(Locale.US)
            if (!contentType.contains("video/mp2t")) {
                continue
            }

            val partEncryptFlag = headers["x-if-encrypt"]
            val shouldDecrypt = when (partEncryptFlag) {
                "0" -> false
                "1" -> true
                else -> cipherParams?.encrypted == true
            }
            val params = cipherParams
            return if (shouldDecrypt && params != null) {
                decryptTsChunk(rawBody, params.aesKey, params.aesIv)
            } else {
                rawBody
            }
        }
    }

    private fun writeHttpPost(
        output: java.io.OutputStream,
        host: String,
        port: Int,
        requestUri: String,
        authHeader: String?
    ) {
        val sb = StringBuilder()
        sb.append("POST $requestUri HTTP/1.1\r\n")
        sb.append("Host: $host:$port\r\n")
        sb.append("Content-Type: multipart/mixed; boundary=--client-stream-boundary--\r\n")
        sb.append("Connection: keep-alive\r\n")
        if (authHeader != null) {
            sb.append("Authorization: $authHeader\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private data class HttpMetaResponse(val statusCode: Int, val headers: Map<String, String>)

    private fun readHttpResponse(stream: InputStream): HttpMetaResponse {
        val meta = readHttpResponseHeadersOnly(stream)
        val contentLen = meta.headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
        if (contentLen > 0) {
            readExactBytes(stream, contentLen)
        }
        return meta
    }

    private fun readHttpResponseHeadersOnly(stream: InputStream): HttpMetaResponse {
        val statusLine = readAsciiLineOrNull(stream) ?: throw EOFException("Unexpected EOF reading HTTP status")
        val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readAsciiLineOrNull(stream) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                    line.substring(colon + 1).trim()
            }
        }
        return HttpMetaResponse(statusCode, headers)
    }

    private fun readAsciiLineOrNull(stream: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = stream.read()
            if (b < 0) return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
            if (b == '\n'.code) break
            if (b != '\r'.code && buf.size() < 8192) buf.write(b)
        }
        return String(buf.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExactBytes(stream: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = stream.read(buf, offset, length - offset)
            if (n < 0) throw EOFException("Unexpected EOF reading $length Tapo stream bytes")
            offset += n
        }
        return buf
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 12_000
        private const val MAX_PART_BYTES = 16 * 1024 * 1024
        private val random = SecureRandom()

        internal fun isStreamBoundaryLine(line: String): Boolean =
            line.contains("device-stream-boundary--")

        internal fun isStreamEndBoundaryLine(line: String): Boolean =
            line.endsWith("device-stream-boundary----")

        internal fun buildStreamRequestUri(childDeviceId: String): String {
            val cleanId = childDeviceId.trim()
            return if (cleanId.isNotEmpty()) "/stream?deviceId=$cleanId" else "/stream"
        }

        internal fun selectDigestPasswordHash(cloudPassword: String, wwwAuthenticate: String): String {
            return if (wwwAuthenticate.contains("""encrypt_type="3"""")) {
                sha256HexUpper(cloudPassword)
            } else {
                md5HexUpper(cloudPassword)
            }
        }

        internal fun buildDigestAuth(
            username: String,
            passwordHash: String,
            method: String,
            requestUri: String,
            wwwAuthenticate: String,
            cnonceOverride: String? = null
        ): String? {
            if (!wwwAuthenticate.contains("Digest", ignoreCase = true)) return null
            val realm = extractQuotedParam(wwwAuthenticate, "realm") ?: return null
            val nonce = extractQuotedParam(wwwAuthenticate, "nonce") ?: return null
            val qopRaw = extractQuotedParam(wwwAuthenticate, "qop").orEmpty()
            val qop = qopRaw.split(',').map { it.trim() }.firstOrNull { it.equals("auth", ignoreCase = true) }
            val opaque = extractQuotedParam(wwwAuthenticate, "opaque")

            val ha1 = md5HexLower("$username:$realm:$passwordHash")
            val ha2 = md5HexLower("$method:$requestUri")
            val nc = "00000001"
            val cnonce = cnonceOverride ?: generateHexCnonce()

            val response = if (qop != null) {
                md5HexLower("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
            } else {
                md5HexLower("$ha1:$nonce:$ha2")
            }

            return buildString {
                append("""Digest username="$username", realm="$realm", nonce="$nonce", uri="$requestUri"""")
                if (qop != null) {
                    append(""", qop=$qop, nc=$nc, cnonce="$cnonce"""")
                }
                append(""", response="$response"""")
                if (!opaque.isNullOrEmpty()) {
                    append(""", opaque="$opaque", algorithm=MD5""")
                }
            }
        }

        internal fun deriveStreamCipherParams(
            keyExchangeHeader: String,
            wwwAuthenticateHeader: String,
            cloudPassword: String,
            encryptedByDefault: Boolean = true
        ): TapoStreamCipherParams? {
            val nonce = extractQuotedParam(keyExchangeHeader, "nonce") ?: return null
            val isUsernameNone = keyExchangeHeader.contains("""username="none"""")
            val keyUser = if (isUsernameNone) "none" else "admin"
            val keyPass = if (isUsernameNone) {
                "TPL075526460603"
            } else if (keyExchangeHeader.contains("""encrypt_type="3"""") ||
                wwwAuthenticateHeader.contains("""encrypt_type="3"""")
            ) {
                sha256HexUpper(cloudPassword)
            } else {
                md5HexUpper(cloudPassword)
            }

            val md5 = MessageDigest.getInstance("MD5")
            val key = md5.digest("$nonce:$keyPass".toByteArray(StandardCharsets.UTF_8))
            val iv = md5.digest("$keyUser:$nonce".toByteArray(StandardCharsets.UTF_8))
            return TapoStreamCipherParams(aesKey = key, aesIv = iv, encrypted = encryptedByDefault)
        }

        internal fun decryptTsChunk(encrypted: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
            if (encrypted.isEmpty() || encrypted.size % 16 != 0) return encrypted
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            return cipher.doFinal(encrypted)
        }

        private fun extractQuotedParam(header: String, name: String): String? =
            Regex("""$name="([^"]+)"""").find(header)?.groupValues?.getOrNull(1)

        private fun generateHexCnonce(): String {
            val bytes = ByteArray(16).also { random.nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(Locale.US, it) }
        }

        private fun sha256HexUpper(text: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02X".format(Locale.US, it) }

        private fun md5HexUpper(text: String): String =
            md5HexLower(text).uppercase(Locale.US)

        private fun md5HexLower(text: String): String =
            MessageDigest.getInstance("MD5")
                .digest(text.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(Locale.US, it) }
    }
}
