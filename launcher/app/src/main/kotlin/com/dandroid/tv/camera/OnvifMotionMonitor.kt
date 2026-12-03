package com.dandroid.tv.camera

import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure-Kotlin ONVIF port 2020 PullPoint event monitor that subscribes to Tapo camera motion
 * events (`CellMotionDetector/Motion`) using WS-Security UsernameToken SHA-1 Digest auth.
 */
class OnvifMotionMonitor(
    rawHost: String,
    private val username: String,
    private val password: String,
    private val onMotionDetected: (reason: String) -> Unit,
    private val onStatus: ((status: String) -> Unit)? = null
) {

    private val cameraHost: String = extractHost(rawHost)

    @Volatile
    private var running: Boolean = false
    private var workerThread: Thread? = null
    private var lastTriggerMs: Long = 0L
    private val lock = Any()

    fun start() {
        synchronized(lock) {
            if (running || cameraHost.isEmpty()) return
            running = true
            workerThread = Thread(::runLoop, "dandroid-onvif-motion").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            running = false
            workerThread?.interrupt()
            workerThread = null
        }
    }

    private fun runLoop() {
        var backoffMs = 3000L
        while (running) {
            var subscriptionUrl: String? = null
            try {
                onStatus?.invoke("Connecting")
                subscriptionUrl = subscribePullPoint()
                if (subscriptionUrl == null) {
                    onStatus?.invoke("Camera events unavailable (retrying)")
                    Thread.sleep(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                    continue
                }
                backoffMs = 3000L
                onStatus?.invoke("Listening")
                val subscribedAtMs = System.currentTimeMillis()

                while (running) {
                    // Tapo pull-point subscriptions expire quickly; renew proactively.
                    if (System.currentTimeMillis() - subscribedAtMs > RESUBSCRIBE_MS) break
                    val pullStartMs = System.currentTimeMillis()
                    val xml = postSoap(subscriptionUrl, buildPullMessagesSoap(username, password), readTimeoutMs = 9000)
                    if (System.currentTimeMillis() - pullStartMs < 400L) Thread.sleep(400L)
                    val trigger = detectTriggerReason(xml)
                    if (trigger != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastTriggerMs >= COOLDOWN_MS) {
                            lastTriggerMs = now
                            onMotionDetected(trigger)
                        }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                if (!running) break
                onStatus?.invoke("Error: ${e.message ?: e.javaClass.simpleName}")
                try {
                    Thread.sleep(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                } catch (_: InterruptedException) {
                    break
                }
            } finally {
                if (subscriptionUrl != null) {
                    runCatching {
                        postSoap(subscriptionUrl, buildUnsubscribeSoap(username, password), readTimeoutMs = 2000)
                    }
                }
            }
        }
    }

    private fun subscribePullPoint(): String? {
        val body = buildCreatePullPointSoap(username, password)
        val candidates = listOf(
            "http://$cameraHost:$ONVIF_PORT/onvif/service",
            "http://$cameraHost:$ONVIF_PORT/onvif/device_service"
        )
        for (endpoint in candidates) {
            val xml = runCatching { postSoap(endpoint, body, readTimeoutMs = 5000) }.getOrNull() ?: continue
            val extracted = extractSubscriptionAddress(xml)
            if (extracted != null) return normalizeSubscriptionUrl(extracted, cameraHost)
        }
        return null
    }

    private fun postSoap(urlString: String, soapXml: String, readTimeoutMs: Int): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
        }
        try {
            conn.outputStream.use { it.write(soapXml.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("ONVIF HTTP $code")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val ONVIF_PORT = 2020
        private const val COOLDOWN_MS = 12_000L
        private const val RESUBSCRIBE_MS = 45_000L
        private val random = SecureRandom()

        private val ADDRESS_REGEX = Regex(
            """<(?:\w+:)?Address[^>]*>\s*([^<\s]+)\s*</(?:\w+:)?Address>""",
            RegexOption.IGNORE_CASE
        )
        private val MOTION_TRUE_REGEX = Regex(
            """Name="IsMotion"\s+Value="true"|Value="true"\s+Name="IsMotion"""",
            RegexOption.IGNORE_CASE
        )
        private val SOUND_TRUE_REGEX = Regex(
            """Name="(?:IsSound|BabyCry|IsCry|AudioDetected)"\s+Value="true"|Value="true"\s+Name="(?:IsSound|BabyCry|IsCry|AudioDetected)"""",
            RegexOption.IGNORE_CASE
        )

        internal fun extractHost(rawHost: String): String {
            val trimmed = rawHost.trim()
            if (trimmed.startsWith("rtsp://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
            ) {
                return runCatching { URI(trimmed).host }.getOrNull()?.trim().orEmpty()
            }
            return trimmed
        }

        internal fun extractSubscriptionAddress(xml: String): String? =
            ADDRESS_REGEX.find(xml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

        internal fun normalizeSubscriptionUrl(rawAddress: String, cameraHost: String): String {
            return if (rawAddress.startsWith("/")) {
                "http://$cameraHost:$ONVIF_PORT$rawAddress"
            } else {
                rawAddress
            }
        }

        internal fun parseMotionTriggered(xml: String): Boolean =
            detectTriggerReason(xml) != null

        internal fun detectTriggerReason(xml: String): String? {
            if (SOUND_TRUE_REGEX.containsMatchIn(xml)) return "Sound / Cry Detected"
            if (MOTION_TRUE_REGEX.containsMatchIn(xml)) return "Motion Detected"
            return null
        }

        internal fun buildCreatePullPointSoap(username: String, password: String): String {
            val header = buildWsSecurityHeader(username, password)
            return """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
            xmlns:a="http://www.w3.org/2005/08/addressing"
            xmlns:tev="http://www.onvif.org/ver10/events/wsdl">
  <s:Header>$header<a:Action s:mustUnderstand="1">http://www.onvif.org/ver10/events/wsdl/EventPortType/CreatePullPointSubscriptionRequest</a:Action></s:Header>
  <s:Body>
    <tev:CreatePullPointSubscription>
      <tev:InitialTerminationTime>PT60S</tev:InitialTerminationTime>
    </tev:CreatePullPointSubscription>
  </s:Body>
</s:Envelope>"""
        }

        internal fun buildPullMessagesSoap(username: String, password: String): String {
            val header = buildWsSecurityHeader(username, password)
            return """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
            xmlns:a="http://www.w3.org/2005/08/addressing"
            xmlns:tev="http://www.onvif.org/ver10/events/wsdl">
  <s:Header>$header<a:Action s:mustUnderstand="1">http://www.onvif.org/ver10/events/wsdl/PullPointSubscription/PullMessagesRequest</a:Action></s:Header>
  <s:Body>
    <tev:PullMessages>
      <tev:Timeout>PT5S</tev:Timeout>
      <tev:MessageLimit>20</tev:MessageLimit>
    </tev:PullMessages>
  </s:Body>
</s:Envelope>"""
        }

        internal fun buildUnsubscribeSoap(username: String, password: String): String {
            val header = buildWsSecurityHeader(username, password)
            return """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
            xmlns:wsnt="http://docs.oasis-open.org/wsn/b-2">
  <s:Header>$header</s:Header>
  <s:Body><wsnt:Unsubscribe /></s:Body>
</s:Envelope>"""
        }

        private fun buildWsSecurityHeader(username: String, password: String): String {
            if (username.isBlank()) return ""
            val nonceBytes = ByteArray(16).also { random.nextBytes(it) }
            val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())
            val digestInput = nonceBytes +
                created.toByteArray(StandardCharsets.UTF_8) +
                password.toByteArray(StandardCharsets.UTF_8)
            val digestBytes = MessageDigest.getInstance("SHA-1").digest(digestInput)
            val digestB64 = Base64.encodeToString(digestBytes, Base64.NO_WRAP)
            val nonceB64 = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)

            return """<Security s:mustUnderstand="1" xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd">
      <UsernameToken>
        <Username>${escapeXml(username)}</Username>
        <Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$digestB64</Password>
        <Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">$nonceB64</Nonce>
        <Created xmlns="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">$created</Created>
      </UsernameToken>
    </Security>"""
        }

        private fun escapeXml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
