package com.dandroid.tv.camera

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class TapoHubChildDevice(
    val deviceId: String,
    val name: String,
    val model: String,
    val deviceType: String,
    val isDoorbell: Boolean,
    val batteryPercent: Int? = null
)

/**
 * Pure-Kotlin client for TP-Link Tapo H200 Smart Hubs on HTTPS port 443 (`encrypt_type: "3"`).
 * Uses per-connection local TLS trust without mutating global HttpsURLConnection defaults.
 */
object TapoHubClient {

    private const val HUB_PORT = 443
    private const val CONNECT_TIMEOUT_MS = 5000
    private const val READ_TIMEOUT_MS = 8000
    private val random = SecureRandom()

    private enum class HashMethod {
        SHA256,
        MD5
    }

    private data class HubSession(
        val host: String,
        val cnonce: String,
        val stok: String,
        val lsk: ByteArray,
        val ivb: ByteArray,
        val hashedPassword: String,
        var seq: Int,
        val cookie: String?
    )

    fun discoverChildDevices(hubIp: String, cloudPassword: String): Result<List<TapoHubChildDevice>> {
        val cleanHost = hubIp.trim()
        if (cleanHost.isEmpty() || cloudPassword.isEmpty()) {
            return Result.failure(IllegalArgumentException("Hub IP and Tapo cloud password are required"))
        }
        return runCatching {
            val session = loginEncryptType3(cleanHost, cloudPassword)
            val listJson = executeSecureMethod(
                session = session,
                method = "getChildDeviceList",
                params = JSONObject().put("childControl", JSONObject().put("start_index", 0))
            )
            var devices = parseChildDevicesJson(listJson)
            if (devices.isEmpty()) {
                val generalJson = runCatching {
                    executeSecureMethod(
                        session = session,
                        method = "getGeneralDeviceList",
                        params = JSONObject().put("childControl", JSONObject().put("start_index", 0))
                    )
                }.getOrNull()
                if (generalJson != null) {
                    devices = parseChildDevicesJson(generalJson)
                }
            }
            devices
        }
    }

    private fun loginEncryptType3(host: String, cloudPassword: String): HubSession {
        val baseUrl = "https://$host:$HUB_PORT"
        val cnonce = generateCnonce()
        val step1Req = JSONObject()
            .put("method", "login")
            .put(
                "params",
                JSONObject()
                    .put("cnonce", cnonce)
                    .put("encrypt_type", "3")
                    .put("username", "admin")
            )
        val step1Resp = postLocalJson(baseUrl, step1Req.toString(), extraHeaders = emptyMap(), cookie = null)
        val step1Json = JSONObject(step1Resp.body)
        val dataObj = step1Json.optJSONObject("result")?.optJSONObject("data")
            ?: throw IOException("Hub rejected login challenge (error=${step1Json.optInt("error_code", -1)})")

        val secLeft = dataObj.optInt("sec_left", 0)
        if (secLeft > 0) {
            throw IOException("Hub rate-limited login temporarily; retry in ${secLeft}s")
        }

        val serverNonce = dataObj.optString("nonce").trim()
        val deviceConfirm = dataObj.optString("device_confirm").trim()
        if (serverNonce.isEmpty() || deviceConfirm.isEmpty()) {
            throw IOException("Hub did not return nonce / device_confirm")
        }

        val sha256Pass = sha256HexUpper(cloudPassword)
        val md5Pass = md5HexUpper(cloudPassword)
        val method = when {
            validateDeviceConfirm(cnonce, serverNonce, sha256Pass, deviceConfirm) -> HashMethod.SHA256
            validateDeviceConfirm(cnonce, serverNonce, md5Pass, deviceConfirm) -> HashMethod.MD5
            else -> throw IOException("Hub authentication failed: check Tapo cloud password and Third-Party Compatibility")
        }
        val chosenHash = if (method == HashMethod.SHA256) sha256Pass else md5Pass
        val digestPasswd = buildDigestPasswd(chosenHash, cnonce, serverNonce)

        val step2Req = JSONObject()
            .put("method", "login")
            .put(
                "params",
                JSONObject()
                    .put("cnonce", cnonce)
                    .put("encrypt_type", "3")
                    .put("digest_passwd", digestPasswd)
                    .put("username", "admin")
            )
        val step2Resp = postLocalJson(baseUrl, step2Req.toString(), emptyMap(), step1Resp.cookie)
        val step2Json = JSONObject(step2Resp.body)
        val resultObj = step2Json.optJSONObject("result")
        val errorCode = step2Json.optInt("error_code", -1)
        if (errorCode != 0 || resultObj == null || !resultObj.has("stok")) {
            throw IOException("Hub login failed (error_code=$errorCode)")
        }

        val stok = resultObj.getString("stok")
        val startSeq = resultObj.optInt("start_seq", 0)
        val (lsk, ivb) = deriveSessionKeys(cnonce, serverNonce, chosenHash)
        return HubSession(
            host = host,
            cnonce = cnonce,
            stok = stok,
            lsk = lsk,
            ivb = ivb,
            hashedPassword = chosenHash,
            seq = startSeq,
            cookie = step2Resp.cookie ?: step1Resp.cookie
        )
    }

    private fun executeSecureMethod(session: HubSession, method: String, params: JSONObject?): JSONObject {
        val innerRequest = JSONObject()
            .put("method", "multipleRequest")
            .put(
                "params",
                JSONObject().put(
                    "requests",
                    JSONArray().put(
                        JSONObject().apply {
                            put("method", method)
                            if (params != null) put("params", params)
                        }
                    )
                )
            )
        val encryptedB64 = Base64.encodeToString(
            encryptPayload(innerRequest.toString().toByteArray(StandardCharsets.UTF_8), session.lsk, session.ivb),
            Base64.NO_WRAP
        )
        val passthrough = JSONObject()
            .put("method", "securePassthrough")
            .put("params", JSONObject().put("request", encryptedB64))
        val bodyStr = passthrough.toString()
        val seq = session.seq
        session.seq = seq + 1

        val tapoTag = computeTapoTag(session.hashedPassword, session.cnonce, bodyStr, seq)
        val headers = mapOf(
            "Seq" to seq.toString(),
            "Tapo_tag" to tapoTag,
            "Host" to "${session.host}:$HUB_PORT",
            "Referer" to "https://${session.host}:$HUB_PORT",
            "User-Agent" to "Tapo CameraClient Android",
            "requestByApp" to "true"
        )
        val url = "https://${session.host}:$HUB_PORT/stok=${session.stok}/ds"
        val resp = postLocalJson(url, bodyStr, headers, session.cookie)
        val respJson = JSONObject(resp.body)
        val encRespB64 = respJson.optJSONObject("result")?.optString("response").orEmpty()
        if (encRespB64.isEmpty()) {
            throw IOException("Hub passthrough failed (error_code=${respJson.optInt("error_code", -1)})")
        }
        val plainBytes = decryptPayload(Base64.decode(encRespB64, Base64.DEFAULT), session.lsk, session.ivb)
        val decryptedRoot = JSONObject(String(plainBytes, StandardCharsets.UTF_8))
        val responses = decryptedRoot.optJSONObject("result")?.optJSONArray("responses")
        if (responses != null && responses.length() > 0) {
            val first = responses.optJSONObject(0) ?: decryptedRoot
            val err = first.optInt("error_code", 0)
            if (err != 0) throw IOException("Hub $method failed (error_code=$err)")
            return first.optJSONObject("result") ?: first
        }
        return decryptedRoot.optJSONObject("result") ?: decryptedRoot
    }

    internal fun validateDeviceConfirm(
        cnonce: String,
        serverNonce: String,
        hashedPassword: String,
        deviceConfirm: String
    ): Boolean {
        val expected = sha256HexUpper("$cnonce$hashedPassword$serverNonce") + serverNonce + cnonce
        return expected.equals(deviceConfirm, ignoreCase = true)
    }

    internal fun buildDigestPasswd(hashedPassword: String, cnonce: String, serverNonce: String): String =
        sha256HexUpper("$hashedPassword$cnonce$serverNonce") + cnonce + serverNonce

    internal fun deriveSessionKeys(
        cnonce: String,
        serverNonce: String,
        hashedPassword: String
    ): Pair<ByteArray, ByteArray> {
        val hashedKey = sha256HexUpper("$cnonce$hashedPassword$serverNonce")
        val md = MessageDigest.getInstance("SHA-256")
        val lsk = md.digest("lsk$cnonce$serverNonce$hashedKey".toByteArray(StandardCharsets.UTF_8))
            .copyOfRange(0, 16)
        val ivb = md.digest("ivb$cnonce$serverNonce$hashedKey".toByteArray(StandardCharsets.UTF_8))
            .copyOfRange(0, 16)
        return lsk to ivb
    }

    internal fun computeTapoTag(
        hashedPassword: String,
        cnonce: String,
        serializedPassthroughJson: String,
        seq: Int
    ): String {
        val inner = sha256HexUpper("$hashedPassword$cnonce")
        return sha256HexUpper("$inner$serializedPassthroughJson$seq")
    }

    internal fun encryptPayload(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    internal fun decryptPayload(encrypted: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }

    internal fun parseChildDevicesJson(resultJson: JSONObject): List<TapoHubChildDevice> {
        val arr = resultJson.optJSONArray("child_device_list")
            ?: resultJson.optJSONObject("childControl")?.optJSONArray("child_device_list")
            ?: resultJson.optJSONArray("device_list")
            ?: return emptyList()

        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("device_id").trim().ifEmpty { item.optString("child_id").trim() }
                if (id.isEmpty()) continue
                val model = item.optString("device_model").trim().ifEmpty { item.optString("model").trim() }
                val deviceType = item.optString("device_type").trim()
                val category = item.optString("category").trim()
                val isCameraOrDoorbell = isCameraOrDoorbellDevice(model, deviceType, category)
                if (!isCameraOrDoorbell) continue

                val rawName = decodeAliasSafe(item.optString("alias").trim())
                    .ifEmpty { item.optString("nickname").trim() }
                    .ifEmpty { item.optString("device_name").trim() }
                val cleanName = rawName.ifBlank { model.ifBlank { "Tapo Camera" } }
                val isDoorbell = model.uppercase(Locale.US).startsWith("D") ||
                    deviceType.equals("SMART.TAPODOORBELL", ignoreCase = true) ||
                    category.contains("doorbell", ignoreCase = true)
                val battery = when {
                    item.has("battery_percent") -> item.optInt("battery_percent", -1)
                    item.has("battery_percentage") -> item.optInt("battery_percentage", -1)
                    else -> -1
                }

                add(
                    TapoHubChildDevice(
                        deviceId = id,
                        name = cleanName,
                        model = model,
                        deviceType = deviceType,
                        isDoorbell = isDoorbell,
                        batteryPercent = battery.takeIf { it in 0..100 }
                    )
                )
            }
        }
    }

    private fun isCameraOrDoorbellDevice(model: String, deviceType: String, category: String): Boolean {
        val m = model.uppercase(Locale.US)
        val t = deviceType.uppercase(Locale.US)
        val c = category.lowercase(Locale.US)
        return t.contains("CAMERA") ||
            t.contains("DOORBELL") ||
            c.contains("camera") ||
            c.contains("doorbell") ||
            m.startsWith("C4") ||
            m.startsWith("C3") ||
            m.startsWith("C2") ||
            m.startsWith("D2") ||
            m.startsWith("D1")
    }

    internal fun decodeAliasSafe(rawAlias: String): String {
        if (rawAlias.isEmpty() || rawAlias.length < 4 || rawAlias.length % 4 != 0) return rawAlias
        if (!rawAlias.endsWith("=")) return rawAlias
        if (!rawAlias.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }) return rawAlias
        return try {
            val bytes = Base64.decode(rawAlias, Base64.DEFAULT)
            val decoded = String(bytes, StandardCharsets.UTF_8).trim()
            if (decoded.isNotEmpty() && decoded.all { !it.isISOControl() }) decoded else rawAlias
        } catch (_: IllegalArgumentException) {
            rawAlias
        }
    }

    private data class HttpResponseBox(val statusCode: Int, val body: String, val cookie: String?)

    private fun postLocalJson(
        urlString: String,
        bodyJson: String,
        extraHeaders: Map<String, String>,
        cookie: String?
    ): HttpResponseBox {
        val conn = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = localHubSslSocketFactory
            hostnameVerifier = HostnameVerifier { _, _ -> true }
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
            if (!cookie.isNullOrBlank()) {
                setRequestProperty("Cookie", cookie)
            }
            for ((k, v) in extraHeaders) {
                setRequestProperty(k, v)
            }
        }
        try {
            conn.outputStream.use { it.write(bodyJson.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            val setCookie = conn.headerFields["Set-Cookie"]?.firstOrNull()?.substringBefore(';')?.trim()
            return HttpResponseBox(code, body, setCookie)
        } finally {
            conn.disconnect()
        }
    }

    private val localHubSslSocketFactory: SSLSocketFactory by lazy {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), random)
        }.socketFactory
    }

    private fun generateCnonce(): String {
        val bytes = ByteArray(8).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02X".format(Locale.US, it) }
    }

    internal fun sha256HexUpper(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02X".format(Locale.US, it) }

    internal fun md5HexUpper(text: String): String =
        MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02X".format(Locale.US, it) }
}
