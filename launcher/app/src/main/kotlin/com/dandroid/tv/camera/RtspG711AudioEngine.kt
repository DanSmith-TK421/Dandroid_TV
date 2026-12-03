package com.dandroid.tv.camera

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal enum class G711Codec {
    PCMU,
    PCMA
}

internal data class AudioSdpInfo(
    val codec: G711Codec?,
    val payloadType: Int,
    val sampleRate: Int,
    val controlUrl: String,
    val unsupportedCodecName: String? = null
)

internal data class DigestChallenge(
    val realm: String,
    val nonce: String,
    val qopAuth: Boolean = false
)

/**
 * Pure-Kotlin RTSP-over-TCP client that extracts G.711 (PCMU/PCMA) audio frames directly from
 * cameras such as the Tapo C211, enabling both live AudioTrack playback and local Baby Watch
 * sound/cry level analysis without any native `.so` dependencies.
 */
class RtspG711AudioEngine(
    private val rtspUri: String,
    initialPlaybackEnabled: Boolean = false,
    private val onAudioLevel: ((dbfs: Double, nowMs: Long) -> Unit)? = null,
    private val onUnsupportedCodec: ((codecName: String) -> Unit)? = null,
    private val onStatus: ((status: String) -> Unit)? = null
) {

    @Volatile
    var playbackEnabled: Boolean = initialPlaybackEnabled
        set(value) {
            field = value
            if (!value) {
                runCatching { activeAudioTrack?.pause() }
            }
        }

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    private var workerThread: Thread? = null
    private val lock = Any()

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            workerThread = Thread(::runLoop, "dandroid-rtsp-audio").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            runCatching { activeSocket?.close() }
            activeSocket = null
            workerThread?.interrupt()
            workerThread = null
        }
        releaseAudioTrack()
    }

    private fun runLoop() {
        var attempt = 0
        while (running) {
            try {
                streamOnce()
                attempt = 0
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!running) break
                onStatus?.invoke("Retrying: ${e.message ?: e.javaClass.simpleName}")
                val delayMs = BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)]
                attempt += 1
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    break
                }
            } finally {
                runCatching { activeSocket?.close() }
                activeSocket = null
                releaseAudioTrack()
            }
        }
    }

    private fun streamOnce() {
        val parsed = parseRtspTarget(rtspUri)
        val socket = Socket()
        activeSocket = socket
        socket.connect(InetSocketAddress(parsed.host, parsed.port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = READ_TIMEOUT_MS

        val input = BufferedInputStream(socket.getInputStream(), 16384)
        val output = socket.getOutputStream()

        var cseq = 1
        var challenge: DigestChallenge? = null
        var useBasic = false

        var describeResp = sendRtspRequest(
            output = output,
            input = input,
            method = "DESCRIBE",
            url = parsed.cleanUri,
            cseq = cseq++,
            extraHeaders = listOf("Accept: application/sdp"),
            authHeader = null
        )

        if (describeResp.statusCode == 401 && parsed.username.isNotEmpty()) {
            val wwwAuth = describeResp.headers["www-authenticate"].orEmpty()
            challenge = parseDigestChallenge(wwwAuth)
            useBasic = challenge == null && wwwAuth.contains("Basic", ignoreCase = true)
            val auth = buildAuthHeader("DESCRIBE", parsed.cleanUri, parsed, challenge, useBasic)
            describeResp = sendRtspRequest(
                output = output,
                input = input,
                method = "DESCRIBE",
                url = parsed.cleanUri,
                cseq = cseq++,
                extraHeaders = listOf("Accept: application/sdp"),
                authHeader = auth
            )
        }

        if (describeResp.statusCode != 200) {
            throw IOException("RTSP DESCRIBE failed: HTTP ${describeResp.statusCode}")
        }

        val contentBase = describeResp.headers["content-base"] ?: parsed.cleanUri
        val audioInfo = parseAudioSdp(describeResp.body, contentBase) ?: run {
            onStatus?.invoke("No audio track on stream (enable mic in Tapo app)")
            running = false
            return
        }
        if (audioInfo.codec == null) {
            onUnsupportedCodec?.invoke(audioInfo.unsupportedCodecName ?: "unknown")
            onStatus?.invoke("Unsupported audio codec ${audioInfo.unsupportedCodecName ?: "unknown"}")
            running = false
            return
        }

        val setupUrl = audioInfo.controlUrl
        val setupAuth = buildAuthHeader("SETUP", setupUrl, parsed, challenge, useBasic)
        val setupResp = sendRtspRequest(
            output = output,
            input = input,
            method = "SETUP",
            url = setupUrl,
            cseq = cseq++,
            extraHeaders = listOf("Transport: RTP/AVP/TCP;unicast;interleaved=0-1"),
            authHeader = setupAuth
        )
        if (setupResp.statusCode != 200) {
            throw IOException("RTSP SETUP failed: ${setupResp.statusCode}")
        }

        val sessionId = setupResp.headers["session"]?.substringBefore(';')?.trim().orEmpty()
        val playAuth = buildAuthHeader("PLAY", parsed.cleanUri, parsed, challenge, useBasic)
        val playHeaders = buildList {
            if (sessionId.isNotEmpty()) add("Session: $sessionId")
            add("Range: npt=0.000-")
        }
        val playResp = sendRtspRequest(
            output = output,
            input = input,
            method = "PLAY",
            url = parsed.cleanUri,
            cseq = cseq++,
            extraHeaders = playHeaders,
            authHeader = playAuth
        )
        if (playResp.statusCode != 200) {
            throw IOException("RTSP PLAY failed: ${playResp.statusCode}")
        }

        var lastKeepaliveMs = System.currentTimeMillis()
        onStatus?.invoke("Listening (${audioInfo.codec.name} ${audioInfo.sampleRate / 1000} kHz)")
        val pcmBuffer = ShortArray(2048)

        while (running) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastKeepaliveMs >= KEEPALIVE_INTERVAL_MS && sessionId.isNotEmpty()) {
                lastKeepaliveMs = nowMs
                val kaAuth = buildAuthHeader("GET_PARAMETER", parsed.cleanUri, parsed, challenge, useBasic)
                writeRtspRequestOnly(
                    output = output,
                    method = "GET_PARAMETER",
                    url = parsed.cleanUri,
                    cseq = cseq++,
                    extraHeaders = listOf("Session: $sessionId"),
                    authHeader = kaAuth
                )
            }

            val b = input.read()
            if (b < 0) throw EOFException("RTSP stream closed")

            if (b != 0x24) { // Not '$' -> handle inline RTSP/1.0 keepalive response
                consumeInlineRtspMessage(b, input)
                continue
            }

            val channel = input.read()
            val lenHi = input.read()
            val lenLo = input.read()
            if (channel < 0 || lenHi < 0 || lenLo < 0) throw EOFException("Truncated interleaved header")
            val frameLen = ((lenHi and 0xFF) shl 8) or (lenLo and 0xFF)
            val frame = readExact(input, frameLen)

            if (channel != 0 || frameLen < 12) continue // Skip RTCP channel 1 or short packets

            val decodedSamples = decodeRtpG711Payload(frame, audioInfo.codec, pcmBuffer)
            if (decodedSamples <= 0) continue

            if (playbackEnabled) {
                val track = ensureAudioTrack(audioInfo.sampleRate)
                if (track != null) {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { track.play() }
                    }
                    track.write(pcmBuffer, 0, decodedSamples)
                }
            }

            onAudioLevel?.let { cb ->
                val dbfs = G711Decoder.computeRmsDbfs(pcmBuffer, decodedSamples)
                cb(dbfs, System.currentTimeMillis())
            }
        }
    }

    private fun ensureAudioTrack(sampleRate: Int): AudioTrack? {
        val existing = activeAudioTrack
        if (existing != null) return existing
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(1024)
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setSampleRate(sampleRate)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        activeAudioTrack = created
        return created
    }

    private fun releaseAudioTrack() {
        val track = activeAudioTrack ?: return
        activeAudioTrack = null
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }

    private data class RtspTarget(
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
        val cleanUri: String
    )

    private fun parseRtspTarget(rawUri: String): RtspTarget {
        val uri = URI(rawUri)
        val host = uri.host ?: throw IllegalArgumentException("Missing RTSP host")
        val port = if (uri.port > 0) uri.port else 554
        val userInfo = uri.rawUserInfo.orEmpty()
        val colonIdx = userInfo.indexOf(':')
        val username = if (colonIdx >= 0) decodeUri(userInfo.substring(0, colonIdx)) else decodeUri(userInfo)
        val password = if (colonIdx >= 0) decodeUri(userInfo.substring(colonIdx + 1)) else ""
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return RtspTarget(
            host = host,
            port = port,
            username = username,
            password = password,
            cleanUri = "rtsp://$host:$port$path$query"
        )
    }

    private fun decodeUri(value: String): String =
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())

    private fun buildAuthHeader(
        method: String,
        url: String,
        target: RtspTarget,
        challenge: DigestChallenge?,
        useBasic: Boolean
    ): String? {
        if (target.username.isEmpty()) return null
        if (challenge != null) {
            return buildDigestAuthHeader(target.username, target.password, method, url, challenge)
        }
        if (useBasic) {
            val token = Base64.encodeToString(
                "${target.username}:${target.password}".toByteArray(StandardCharsets.UTF_8),
                Base64.NO_WRAP
            )
            return "Basic $token"
        }
        return null
    }

    private data class RtspResponse(
        val statusCode: Int,
        val headers: Map<String, String>,
        val body: String
    )

    private fun writeRtspRequestOnly(
        output: java.io.OutputStream,
        method: String,
        url: String,
        cseq: Int,
        extraHeaders: List<String>,
        authHeader: String?
    ) {
        val sb = StringBuilder()
        sb.append("$method $url RTSP/1.0\r\n")
        sb.append("CSeq: $cseq\r\n")
        sb.append("User-Agent: DandroidTV/1.0\r\n")
        if (authHeader != null) sb.append("Authorization: $authHeader\r\n")
        for (h in extraHeaders) sb.append("$h\r\n")
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun sendRtspRequest(
        output: java.io.OutputStream,
        input: InputStream,
        method: String,
        url: String,
        cseq: Int,
        extraHeaders: List<String>,
        authHeader: String?
    ): RtspResponse {
        writeRtspRequestOnly(output, method, url, cseq, extraHeaders, authHeader)
        val lines = mutableListOf<String>()
        while (true) {
            val line = readAsciiLine(input)
            if (line.isEmpty()) break
            lines += line
        }
        val statusCode = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: 0
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase(Locale.US)] =
                    lines[i].substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65536) ?: 0
        val body = if (contentLength > 0) {
            String(readExact(input, contentLength), StandardCharsets.UTF_8)
        } else {
            ""
        }
        return RtspResponse(statusCode, headers, body)
    }

    private fun consumeInlineRtspMessage(firstByte: Int, input: InputStream) {
        val firstLine = ByteArrayOutputStream().apply { write(firstByte) }
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code && firstLine.size() < 2048) firstLine.write(c)
        }
        var contentLen = 0
        while (true) {
            val line = readAsciiLine(input)
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals("content-length", ignoreCase = true)) {
                contentLen = line.substring(idx + 1).trim().toIntOrNull()?.coerceIn(0, 65536) ?: 0
            }
        }
        if (contentLen > 0) {
            readExact(input, contentLen)
        }
    }

    private fun readAsciiLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) throw EOFException("Unexpected EOF reading RTSP line")
            if (c == '\n'.code) break
            if (c != '\r'.code && out.size() < 4096) out.write(c)
        }
        return String(out.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n < 0) throw EOFException("Unexpected EOF reading $length bytes")
            offset += n
        }
        return buf
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 12000
        private const val KEEPALIVE_INTERVAL_MS = 25_000L
        private val BACKOFF_MS = longArrayOf(3000L, 6000L, 10_000L)

        internal fun decodeRtpG711Payload(
            rtpPacket: ByteArray,
            codec: G711Codec,
            dst: ShortArray
        ): Int {
            if (rtpPacket.size < 12) return 0
            val b0 = rtpPacket[0].toInt() and 0xFF
            val hasPadding = (b0 and 0x20) != 0
            val hasExtension = (b0 and 0x10) != 0
            val csrcCount = b0 and 0x0F

            var headerLen = 12 + csrcCount * 4
            if (headerLen > rtpPacket.size) return 0

            if (hasExtension) {
                if (headerLen + 4 > rtpPacket.size) return 0
                val extWords = ((rtpPacket[headerLen + 2].toInt() and 0xFF) shl 8) or
                    (rtpPacket[headerLen + 3].toInt() and 0xFF)
                headerLen += 4 + extWords * 4
                if (headerLen > rtpPacket.size) return 0
            }

            var payloadEnd = rtpPacket.size
            if (hasPadding) {
                val padLen = rtpPacket[rtpPacket.lastIndex].toInt() and 0xFF
                if (padLen in 1..(payloadEnd - headerLen)) {
                    payloadEnd -= padLen
                }
            }
            val payloadLen = payloadEnd - headerLen
            if (payloadLen <= 0) return 0

            return when (codec) {
                G711Codec.PCMU -> G711Decoder.decodeMuLaw(rtpPacket, headerLen, payloadLen, dst)
                G711Codec.PCMA -> G711Decoder.decodeALaw(rtpPacket, headerLen, payloadLen, dst)
            }
        }

        internal fun parseAudioSdp(sdp: String, baseUri: String): AudioSdpInfo? {
            var inAudio = false
            var payloadType = -1
            var sampleRate = 8000
            var codec: G711Codec? = null
            var unsupportedName: String? = null
            var control = ""

            for (rawLine in sdp.lineSequence()) {
                val line = rawLine.trim()
                if (line.startsWith("m=")) {
                    if (inAudio) break
                    if (line.startsWith("m=audio ")) {
                        inAudio = true
                        val parts = line.split(Regex("\\s+"))
                        val pt = parts.getOrNull(3)?.toIntOrNull() ?: -1
                        payloadType = pt
                        if (pt == 0) codec = G711Codec.PCMU
                        if (pt == 8) codec = G711Codec.PCMA
                    }
                    continue
                }
                if (!inAudio) continue

                if (line.startsWith("a=rtpmap:")) {
                    val after = line.removePrefix("a=rtpmap:").trim()
                    val spaceIdx = after.indexOf(' ')
                    if (spaceIdx > 0) {
                        val encoding = after.substring(spaceIdx + 1).trim()
                        val slashParts = encoding.split('/')
                        val codecName = slashParts[0].uppercase(Locale.US)
                        val rate = slashParts.getOrNull(1)?.toIntOrNull()
                        if (rate != null && rate > 0) sampleRate = rate
                        when (codecName) {
                            "PCMU" -> codec = G711Codec.PCMU
                            "PCMA" -> codec = G711Codec.PCMA
                            else -> {
                                codec = null
                                unsupportedName = codecName
                            }
                        }
                    }
                } else if (line.startsWith("a=control:")) {
                    control = line.removePrefix("a=control:").trim()
                }
            }

            if (!inAudio) return null
            val resolvedControl = resolveControlUrl(control, baseUri)
            return AudioSdpInfo(
                codec = codec,
                payloadType = payloadType,
                sampleRate = sampleRate,
                controlUrl = resolvedControl,
                unsupportedCodecName = unsupportedName
            )
        }

        internal fun resolveControlUrl(control: String, baseUri: String): String {
            if (control.isEmpty() || control == "*") return baseUri.trimEnd('/')
            if (control.startsWith("rtsp://", ignoreCase = true)) return control
            val base = baseUri.trimEnd('/')
            val rel = control.trimStart('/')
            return "$base/$rel"
        }

        internal fun parseDigestChallenge(wwwAuthenticate: String): DigestChallenge? {
            if (!wwwAuthenticate.contains("Digest", ignoreCase = true)) return null
            val realm = Regex("""realm="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1)
                ?: return null
            val nonce = Regex("""nonce="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1)
                ?: return null
            val qopRaw = Regex("""qop="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1).orEmpty()
            val qopAuth = qopRaw.split(',').any { it.trim().equals("auth", ignoreCase = true) }
            return DigestChallenge(realm = realm, nonce = nonce, qopAuth = qopAuth)
        }

        internal fun buildDigestAuthHeader(
            username: String,
            password: String,
            method: String,
            uri: String,
            challenge: DigestChallenge
        ): String {
            val ha1 = md5Hex("$username:${challenge.realm}:$password")
            val ha2 = md5Hex("$method:$uri")
            return if (challenge.qopAuth) {
                val nc = "00000001"
                val cnonce = "dandroidtv01"
                val response = md5Hex("$ha1:${challenge.nonce}:$nc:$cnonce:auth:$ha2")
                """Digest username="$username", realm="${challenge.realm}", nonce="${challenge.nonce}", uri="$uri", qop=auth, nc=$nc, cnonce="$cnonce", response="$response""""
            } else {
                val response = md5Hex("$ha1:${challenge.nonce}:$ha2")
                """Digest username="$username", realm="${challenge.realm}", nonce="${challenge.nonce}", uri="$uri", response="$response""""
            }
        }

        private fun md5Hex(input: String): String {
            val digest = MessageDigest.getInstance("MD5")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(Locale.US, it) }
        }
    }
}
