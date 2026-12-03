package com.dandroid.tv.smarthome

import android.util.Base64
import com.dandroid.tv.model.SmartDeviceKind
import com.dandroid.tv.model.SmartDeviceProfile
import com.dandroid.tv.model.TapoDeviceState
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-Kotlin local client for TP-Link Tapo smart plugs and bulbs (P100, P110, L510B, etc.)
 * running newer TPAP (SPAKE2+ / AES-128-CCM) firmware on HTTP port 80.
 */
object TapoTpapClient {

    private const val DEFAULT_PORT = 80
    private const val CONNECT_TIMEOUT_MS = 4000
    private const val READ_TIMEOUT_MS = 6000
    private const val CIPHER_SUITE_P256_SHA256 = 1
    private const val ENCRYPTION_AES_128_CCM = "aes_128_ccm"
    private const val MAX_PBKDF2_ITERATIONS = 100_000
    private val ADMIN_USERNAME_MD5 = TpapCrypto.md5HexLower("admin")

    private class TpapSession(
        val urlWithToken: String,
        val cipher: TpapCipher,
        val mac: String
    ) {
        val lock = Any()
    }

    private val sessionCache = ConcurrentHashMap<String, TpapSession>()

    fun discoverDeviceInfo(
        host: String,
        cloudPassword: String,
        portOverride: Int? = null
    ): Result<TapoDeviceState> {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || cloudPassword.isEmpty()) {
            return Result.failure(IllegalArgumentException("Device IP and Tapo cloud password are required"))
        }
        return runCatching {
            sessionCache.remove(cleanHost)
            val session = handshake(cleanHost, cloudPassword, portOverride)
            sessionCache[cleanHost] = session
            queryDeviceState(session)
        }
    }

    fun getState(device: SmartDeviceProfile): Result<TapoDeviceState> {
        if (device.host.isBlank() || device.password.isBlank()) {
            return Result.failure(IllegalArgumentException("Missing device host or password"))
        }
        return runCatching {
            withSession(device.host.trim(), device.password) { session ->
                queryDeviceState(session)
            }
        }
    }

    fun setPower(device: SmartDeviceProfile, on: Boolean): Result<TapoDeviceState> {
        if (device.host.isBlank() || device.password.isBlank()) {
            return Result.failure(IllegalArgumentException("Missing device host or password"))
        }
        return runCatching {
            withSession(device.host.trim(), device.password) { session ->
                val req = JSONObject()
                    .put("method", "set_device_info")
                    .put("params", JSONObject().put("device_on", on))
                val resp = executeEncrypted(session, req)
                val code = resp.optInt("error_code", 0)
                if (code != 0) {
                    throw IOException("Tapo set_device_info failed (error $code)")
                }
                queryDeviceState(session)
            }
        }
    }

    fun setBrightness(device: SmartDeviceProfile, brightness: Int): Result<TapoDeviceState> {
        if (device.host.isBlank() || device.password.isBlank()) {
            return Result.failure(IllegalArgumentException("Missing device host or password"))
        }
        val clamped = brightness.coerceIn(1, 100)
        return runCatching {
            withSession(device.host.trim(), device.password) { session ->
                val req = JSONObject()
                    .put("method", "set_device_info")
                    .put(
                        "params",
                        JSONObject()
                            .put("device_on", true)
                            .put("brightness", clamped)
                    )
                val resp = executeEncrypted(session, req)
                val code = resp.optInt("error_code", 0)
                if (code != 0) {
                    throw IOException("Tapo brightness update failed (error $code)")
                }
                queryDeviceState(session)
            }
        }
    }

    private fun <T> withSession(host: String, password: String, block: (TpapSession) -> T): T {
        val existing = sessionCache[host] ?: handshake(host, password, null).also {
            sessionCache[host] = it
        }
        return try {
            block(existing)
        } catch (err: Exception) {
            sessionCache.remove(host, existing)
            val refreshed = handshake(host, password, null).also { sessionCache[host] = it }
            block(refreshed)
        }
    }

    private fun queryDeviceState(session: TpapSession): TapoDeviceState {
        val infoResp = executeEncrypted(session, JSONObject().put("method", "get_device_info"))
        val code = infoResp.optInt("error_code", 0)
        if (code != 0) {
            throw IOException("Tapo get_device_info failed (error $code)")
        }
        val result = infoResp.optJSONObject("result")
            ?: throw IOException("Empty get_device_info result")

        val state = parseDeviceInfoResult(result, session.mac)
        if (state.kind == SmartDeviceKind.ENERGY_PLUG) {
            val energyResp = runCatching {
                executeEncrypted(session, JSONObject().put("method", "get_energy_usage"))
            }.getOrNull()
            val energyRes = if (energyResp?.optInt("error_code", -1) == 0) {
                energyResp.optJSONObject("result")
            } else {
                null
            }
            if (energyRes != null) {
                val powerMw = if (energyRes.has("current_power")) energyRes.optInt("current_power", -1) else -1
                val todayWh = if (energyRes.has("today_energy")) energyRes.optInt("today_energy", -1) else -1
                return state.copy(
                    currentPowerMw = powerMw.takeIf { it >= 0 },
                    todayEnergyWh = todayWh.takeIf { it >= 0 }
                )
            }
        }
        return state
    }

    internal fun parseDeviceInfoResult(result: JSONObject, fallbackMac: String = ""): TapoDeviceState {
        val rawNickname = result.optString("nickname").trim()
        val decodedName = decodeNickname(rawNickname)
        val model = result.optString("model").trim()
            .ifEmpty { result.optString("device_model").trim() }
        val type = result.optString("type").trim()
            .ifEmpty { result.optString("device_type").trim() }
        val kind = classifyKind(model = model, type = type, hasBrightness = result.has("brightness"))
        val isOn = result.optBoolean("device_on", false)
        val brightness = if (result.has("brightness") && !result.isNull("brightness")) {
            result.optInt("brightness", -1).takeIf { it in 0..100 }
        } else {
            null
        }
        val mac = result.optString("mac").trim().ifEmpty { fallbackMac }
        return TapoDeviceState(
            name = decodedName.ifEmpty { model.ifEmpty { "Tapo Device" } },
            model = model,
            kind = kind,
            isOn = isOn,
            brightness = brightness,
            mac = mac,
            online = true
        )
    }

    internal fun classifyKind(model: String, type: String, hasBrightness: Boolean): SmartDeviceKind {
        val upperModel = model.uppercase(Locale.US)
        val upperType = type.uppercase(Locale.US)
        return when {
            upperType.contains("BULB") || upperType.contains("LIGHT") || upperModel.startsWith("L") || hasBrightness ->
                SmartDeviceKind.BULB
            upperModel.startsWith("P11") ->
                SmartDeviceKind.ENERGY_PLUG
            else ->
                SmartDeviceKind.PLUG
        }
    }

    internal fun decodeNickname(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            val decoded = Base64.decode(raw, Base64.DEFAULT)
            val text = String(decoded, StandardCharsets.UTF_8).trim()
            if (text.isNotEmpty() && text.all { ch -> ch == ' ' || !ch.isISOControl() }) {
                text
            } else {
                raw
            }
        }.getOrDefault(raw)
    }

    private fun handshake(host: String, cloudPassword: String, portOverride: Int?): TpapSession {
        val discoverUrl = "http://$host:${portOverride ?: DEFAULT_PORT}/"
        val discoverReq = JSONObject()
            .put("method", "login")
            .put("params", JSONObject().put("sub_method", "discover"))
        val discoverJson = postJson(discoverUrl, discoverReq)
        val discoverErr = discoverJson.optInt("error_code", 0)
        if (discoverErr != 0) {
            throw IOException("TPAP discover failed (error $discoverErr)")
        }
        val discoverResult = discoverJson.optJSONObject("result")
            ?: throw IOException("Device did not return a TPAP discovery result")
        val tpapObj = discoverResult.optJSONObject("tpap")
            ?: throw IOException("Device does not advertise TPAP support")
        val tlsMode = tpapObj.optInt("tls", 0)
        if (tlsMode != 0) {
            throw IOException("Unsupported TPAP TLS mode: $tlsMode")
        }
        val pakeArray = tpapObj.optJSONArray("pake")
        var supportsAccountPw = false
        if (pakeArray != null) {
            for (i in 0 until pakeArray.length()) {
                if (pakeArray.optInt(i) == 2) supportsAccountPw = true
            }
        }
        if (!supportsAccountPw) {
            throw IOException("Device does not accept Tapo account PAKE authentication")
        }

        val port = portOverride ?: tpapObj.optInt("port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT
        val mac = discoverResult.optString("mac").trim()
        val baseUrl = "http://$host:$port"

        // Step 1: pake_register
        val userRandom = TpapCrypto.randomBytes(32)
        val regReq = JSONObject()
            .put("method", "login")
            .put(
                "params",
                JSONObject()
                    .put("sub_method", "pake_register")
                    .put("username", ADMIN_USERNAME_MD5)
                    .put("user_random", Base64.encodeToString(userRandom, Base64.NO_WRAP))
                    .put("cipher_suites", JSONArray().put(CIPHER_SUITE_P256_SHA256))
                    .put("encryption", JSONArray().put(ENCRYPTION_AES_128_CCM))
                    .put("passcode_type", "userpw")
            )
        val regJson = postJson("$baseUrl/", regReq)
        val regErr = regJson.optInt("error_code", 0)
        if (regErr != 0) {
            throw IOException("TPAP register rejected (error $regErr)")
        }
        val regRes = regJson.optJSONObject("result") ?: throw IOException("Empty pake_register result")
        val suite = regRes.optInt("cipher_suites", -1)
        if (suite != CIPHER_SUITE_P256_SHA256) {
            throw IOException("Unsupported TPAP cipher suite: $suite")
        }
        val encAlg = regRes.optString("encryption")
        if (encAlg != ENCRYPTION_AES_128_CCM) {
            throw IOException("Unsupported TPAP encryption: $encAlg")
        }
        val iterations = regRes.optInt("iterations", -1)
        if (iterations !in 1..MAX_PBKDF2_ITERATIONS) {
            throw IOException("Invalid TPAP iteration count: $iterations")
        }

        val devRandom = Base64.decode(regRes.getString("dev_random"), Base64.DEFAULT)
        if (devRandom.size != 32) {
            throw IOException("Unexpected TPAP dev_random length: ${devRandom.size}")
        }
        val devSalt = Base64.decode(regRes.getString("dev_salt"), Base64.DEFAULT)
        val devShare = Base64.decode(regRes.getString("dev_share"), Base64.DEFAULT)
        val extraCrypt = regRes.optJSONObject("extra_crypt")

        val credential = Spake2Plus.deriveCredential(cloudPassword, extraCrypt)
        val proof = Spake2Plus.prove(
            credential = credential,
            salt = devSalt,
            iterations = iterations,
            userRandom = userRandom,
            deviceRandom = devRandom,
            deviceShare = devShare
        )

        // Step 2: pake_share
        val shareReq = JSONObject()
            .put("method", "login")
            .put(
                "params",
                JSONObject()
                    .put("sub_method", "pake_share")
                    .put("user_share", Base64.encodeToString(proof.share, Base64.NO_WRAP))
                    .put("user_confirm", Base64.encodeToString(proof.confirm, Base64.NO_WRAP))
            )
        val shareJson = postJson("$baseUrl/", shareReq)
        val shareErr = shareJson.optInt("error_code", 0)
        if (shareErr != 0) {
            throw IOException("TPAP authentication failed (error $shareErr) · Check Tapo password")
        }
        val shareRes = shareJson.optJSONObject("result") ?: throw IOException("Empty pake_share result")
        val devConfirm = Base64.decode(shareRes.getString("dev_confirm"), Base64.DEFAULT)
        if (!proof.verifyDeviceConfirm(devConfirm)) {
            throw SecurityException("TPAP device confirmation verification failed")
        }
        val stok = shareRes.getString("stok")
        val startSeq = shareRes.getInt("start_seq")

        return TpapSession(
            urlWithToken = "$baseUrl/stok=$stok/ds",
            cipher = TpapCipher(proof.sharedKey, startSeq),
            mac = mac
        )
    }

    private fun executeEncrypted(session: TpapSession, request: JSONObject): JSONObject = synchronized(session.lock) {
        val (wirePayload, seq) = session.cipher.encrypt(request.toString())
        val responseBytes = postBinary(session.urlWithToken, wirePayload)
        val decrypted = session.cipher.decrypt(seq, responseBytes)
        JSONObject(decrypted)
    }

    private fun postJson(urlStr: String, body: JSONObject): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("TPAP HTTP $code")
            }
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun postBinary(urlStr: String, payload: ByteArray): ByteArray {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        return try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                throw IOException("TPAP RPC HTTP $code")
            }
            bytes
        } finally {
            conn.disconnect()
        }
    }
}
