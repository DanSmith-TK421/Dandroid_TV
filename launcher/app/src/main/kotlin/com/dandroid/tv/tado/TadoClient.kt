package com.dandroid.tv.tado

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

sealed class TadoTokenPollResult {
    data class Authorized(val tokens: TadoTokens) : TadoTokenPollResult()
    object Pending : TadoTokenPollResult()
    object SlowDown : TadoTokenPollResult()
    object Expired : TadoTokenPollResult()
    data class Error(val message: String) : TadoTokenPollResult()
}

/**
 * Pure-Kotlin client for Tado V3 / V3+ REST API (`my.tado.com/api/v2`) using OAuth2 Device Code
 * Grant (`login.tado.com/oauth2`) and quota-conscious single-call zone state polling.
 */
object TadoClient {

    const val CLIENT_ID = "1bb50063-6b0c-4d11-bd99-387f4a91cc46"
    private const val DEVICE_AUTH_URL = "https://login.tado.com/oauth2/device_authorize"
    private const val TOKEN_URL = "https://login.tado.com/oauth2/token"
    private const val API_BASE = "https://my.tado.com/api/v2"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val RATE_LIMIT_COOLDOWN_MS = 15 * 60 * 1000L

    private val tokenLock = Any()

    fun startDeviceAuth(): Result<TadoDeviceAuthStart> = runCatching {
        val form = formBody(
            "client_id" to CLIENT_ID,
            "scope" to "offline_access"
        )
        val resp = requestRaw(
            urlString = DEVICE_AUTH_URL,
            method = "POST",
            contentType = "application/x-www-form-urlencoded",
            body = form,
            bearerToken = null
        )
        if (resp.code !in 200..299) {
            throw IOException("HTTP ${resp.code}: ${extractErrorMessage(resp.body)}")
        }
        parseDeviceAuthJson(resp.body)
    }

    fun pollDeviceToken(deviceCode: String, nowMs: Long = System.currentTimeMillis()): TadoTokenPollResult {
        val form = formBody(
            "client_id" to CLIENT_ID,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "device_code" to deviceCode
        )
        val resp = try {
            requestRaw(
                urlString = TOKEN_URL,
                method = "POST",
                contentType = "application/x-www-form-urlencoded",
                body = form,
                bearerToken = null
            )
        } catch (e: Exception) {
            return TadoTokenPollResult.Error(e.message ?: "Network error")
        }

        if (resp.code in 200..299) {
            return runCatching {
                TadoTokenPollResult.Authorized(parseTokensJson(resp.body, nowMs))
            }.getOrElse { err ->
                TadoTokenPollResult.Error(err.message ?: "Invalid token response")
            }
        }

        val errCode = runCatching { JSONObject(resp.body).optString("error", "") }.getOrDefault("")
        return when (errCode) {
            "authorization_pending" -> TadoTokenPollResult.Pending
            "slow_down" -> TadoTokenPollResult.SlowDown
            "expired_token", "access_denied" -> TadoTokenPollResult.Expired
            else -> TadoTokenPollResult.Error(
                errCode.ifBlank { "HTTP ${resp.code}: ${extractErrorMessage(resp.body)}" }
            )
        }
    }

    fun discoverHomeAndZones(store: TadoStore): Result<TadoHomeSnapshot> = runCatching {
        val meResp = executeApi(store, "GET", "$API_BASE/me")
        val (homeId, homeName) = parseMePrimaryHome(meResp)
        store.saveHomeInfo(homeId, homeName)

        val zonesResp = executeApi(store, "GET", "$API_BASE/homes/$homeId/zones")
        val summaries = parseZonesJson(zonesResp)
        store.saveZoneSummaries(summaries)

        refreshZoneStates(store, ignoreFreshness = true).getOrThrow()
    }

    fun refreshZoneStates(
        store: TadoStore,
        ignoreFreshness: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Result<TadoHomeSnapshot> = runCatching {
        if (!store.isLinked()) throw IllegalStateException("Tado account not linked")
        if (!ignoreFreshness && store.isCacheFresh(TadoStore.OVERLAY_REFRESH_INTERVAL_MS, nowMs)) {
            store.getCachedSnapshot()?.let { return@runCatching it }
        }
        if (store.isRateLimited(nowMs)) {
            throw RateLimitedException("Tado daily limit cooldown active")
        }

        var homeId = store.getHomeId()
        var homeName = store.getHomeName()
        var summaries = store.getZoneSummaries()
        if (homeId <= 0L || summaries.isEmpty()) {
            val meResp = executeApi(store, "GET", "$API_BASE/me")
            val (id, name) = parseMePrimaryHome(meResp)
            homeId = id
            homeName = name
            store.saveHomeInfo(homeId, homeName)
            val zonesResp = executeApi(store, "GET", "$API_BASE/homes/$homeId/zones")
            summaries = parseZonesJson(zonesResp)
            store.saveZoneSummaries(summaries)
        }

        val statesBody = try {
            executeApi(store, "GET", "$API_BASE/homes/$homeId/zoneStates")
        } catch (e: HttpStatusException) {
            if (e.statusCode == 429) {
                store.setRateLimitedUntilMs(nowMs + RATE_LIMIT_COOLDOWN_MS)
                throw RateLimitedException("Tado daily request limit reached")
            }
            throw e
        }

        val zones = parseZoneStatesJson(statesBody, summaries)
        val snapshot = TadoHomeSnapshot(
            homeId = homeId,
            homeName = homeName.ifBlank { "Home" },
            zones = zones,
            fetchedAtMs = nowMs
        )
        store.saveSnapshot(snapshot)
        snapshot
    }

    fun setRoomTemperature(store: TadoStore, zoneId: Int, tempC: Double): Result<TadoHomeSnapshot> =
        runCatching {
            val homeId = requireHomeId(store)
            val rounded = clampAndRoundHalfDegree(tempC)
            val payload = buildHeatingOverlayJson(powerOn = true, celsius = rounded)
            executeOverlayPut(store, homeId, zoneId, payload)
            updateCachedZone(store, zoneId) { existing ->
                existing.copy(
                    powerOn = true,
                    targetTempC = rounded,
                    hasManualOverlay = true,
                    overlayTermination = "NEXT_TIME_BLOCK"
                )
            }
        }

    fun setRoomOff(store: TadoStore, zoneId: Int): Result<TadoHomeSnapshot> = runCatching {
        val homeId = requireHomeId(store)
        val payload = buildHeatingOverlayJson(powerOn = false, celsius = null)
        executeOverlayPut(store, homeId, zoneId, payload)
        updateCachedZone(store, zoneId) { existing ->
            existing.copy(
                powerOn = false,
                heatingPowerPct = 0.0,
                hasManualOverlay = true,
                overlayTermination = "NEXT_TIME_BLOCK"
            )
        }
    }

    fun setHotWaterPower(
        store: TadoStore,
        zoneId: Int,
        powerOn: Boolean,
        durationSeconds: Int = 1800
    ): Result<TadoHomeSnapshot> = runCatching {
        val homeId = requireHomeId(store)
        val payload = buildHotWaterOverlayJson(powerOn = powerOn, durationSeconds = durationSeconds)
        executeOverlayPut(store, homeId, zoneId, payload)
        updateCachedZone(store, zoneId) { existing ->
            existing.copy(
                powerOn = powerOn,
                hasManualOverlay = true,
                overlayTermination = if (powerOn) "TIMER" else "NEXT_TIME_BLOCK"
            )
        }
    }

    fun resumeSchedule(store: TadoStore, zoneId: Int): Result<TadoHomeSnapshot> = runCatching {
        val homeId = requireHomeId(store)
        try {
            executeApi(store, "DELETE", "$API_BASE/homes/$homeId/zones/$zoneId/overlay")
        } catch (e: HttpStatusException) {
            if (e.statusCode == 429) {
                store.setRateLimitedUntilMs(System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS)
                throw RateLimitedException("Tado daily request limit reached")
            }
            if (e.statusCode != 404) throw e
        }
        val localUpdated = updateCachedZone(store, zoneId) { existing ->
            existing.copy(hasManualOverlay = false, overlayTermination = null)
        }
        refreshZoneStates(store, ignoreFreshness = true).getOrNull() ?: localUpdated
    }

    private fun executeOverlayPut(store: TadoStore, homeId: Long, zoneId: Int, payload: String) {
        try {
            executeApi(
                store = store,
                method = "PUT",
                url = "$API_BASE/homes/$homeId/zones/$zoneId/overlay",
                jsonBody = payload
            )
        } catch (e: HttpStatusException) {
            if (e.statusCode == 429) {
                store.setRateLimitedUntilMs(System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS)
                throw RateLimitedException("Tado daily request limit reached")
            }
            throw e
        }
    }

    private fun requireHomeId(store: TadoStore): Long {
        val id = store.getHomeId()
        if (id <= 0L) throw IllegalStateException("No Tado home configured")
        return id
    }

    private fun updateCachedZone(
        store: TadoStore,
        zoneId: Int,
        transform: (TadoZoneState) -> TadoZoneState
    ): TadoHomeSnapshot {
        val current = store.getCachedSnapshot()
            ?: TadoHomeSnapshot(
                homeId = store.getHomeId().coerceAtLeast(1L),
                homeName = store.getHomeName().ifBlank { "Home" },
                zones = store.getZoneSummaries().map {
                    TadoZoneState(id = it.id, name = it.name, type = it.type, powerOn = false)
                },
                fetchedAtMs = System.currentTimeMillis()
            )
        val nextZones = current.zones.map { z -> if (z.id == zoneId) transform(z) else z }
        val nextSnapshot = current.copy(zones = nextZones)
        store.saveSnapshot(nextSnapshot)
        return nextSnapshot
    }

    internal fun ensureValidAccessToken(
        store: TadoStore,
        nowMs: Long = System.currentTimeMillis(),
        forceRefresh: Boolean = false
    ): String {
        synchronized(tokenLock) {
            val tokens = store.getTokens() ?: throw IllegalStateException("Tado account not linked")
            if (!forceRefresh &&
                tokens.accessToken.isNotBlank() &&
                tokens.expiresAtMs > nowMs + 60_000L
            ) {
                return tokens.accessToken
            }
            val form = formBody(
                "client_id" to CLIENT_ID,
                "grant_type" to "refresh_token",
                "refresh_token" to tokens.refreshToken
            )
            val resp = requestRaw(
                urlString = TOKEN_URL,
                method = "POST",
                contentType = "application/x-www-form-urlencoded",
                body = form,
                bearerToken = null
            )
            if (resp.code !in 200..299) {
                val err = runCatching { JSONObject(resp.body).optString("error", "") }.getOrDefault("")
                if (resp.code == 400 && (err == "invalid_grant" || err == "invalid_token")) {
                    store.clearAll()
                    throw IllegalStateException("Tado session expired — please sign in again")
                }
                throw HttpStatusException(resp.code, "Token refresh failed (${resp.code})")
            }
            val nextTokens = parseTokensJson(resp.body, nowMs)
            store.saveTokens(nextTokens)
            return nextTokens.accessToken
        }
    }

    private fun executeApi(
        store: TadoStore,
        method: String,
        url: String,
        jsonBody: String? = null
    ): String {
        var token = ensureValidAccessToken(store)
        var resp = requestRaw(
            urlString = url,
            method = method,
            contentType = if (jsonBody != null) "application/json; charset=utf-8" else null,
            body = jsonBody,
            bearerToken = token
        )
        if (resp.code == 401) {
            token = ensureValidAccessToken(store, forceRefresh = true)
            resp = requestRaw(
                urlString = url,
                method = method,
                contentType = if (jsonBody != null) "application/json; charset=utf-8" else null,
                body = jsonBody,
                bearerToken = token
            )
        }
        if (resp.code !in 200..299) {
            throw HttpStatusException(resp.code, "HTTP ${resp.code}: ${extractErrorMessage(resp.body)}")
        }
        return resp.body
    }

    private data class RawResponse(val code: Int, val body: String)

    private fun requestRaw(
        urlString: String,
        method: String,
        contentType: String?,
        body: String?,
        bearerToken: String?
    ): RawResponse {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            if (bearerToken != null) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (contentType != null) {
                setRequestProperty("Content-Type", contentType)
            }
            if (body != null || method == "PUT" || method == "POST") {
                doOutput = true
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            return RawResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun formBody(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    private fun extractErrorMessage(body: String): String {
        val parsed = runCatching {
            val obj = JSONObject(body)
            obj.optJSONArray("errors")?.optJSONObject(0)?.optString("title")
                ?: obj.optString("error_description")
                ?: obj.optString("error")
        }.getOrNull().orEmpty()
        return parsed.ifBlank { body.take(120).ifBlank { "Request error" } }
    }

    class HttpStatusException(val statusCode: Int, message: String) : IOException(message)
    class RateLimitedException(message: String) : IOException(message)

    internal fun clampAndRoundHalfDegree(tempC: Double): Double =
        (tempC.coerceIn(5.0, 25.0) * 2.0).roundToInt() / 2.0

    internal fun parseDeviceAuthJson(json: String): TadoDeviceAuthStart {
        val obj = JSONObject(json)
        val deviceCode = obj.getString("device_code")
        val userCode = obj.getString("user_code")
        val verificationUri = obj.getString("verification_uri")
        val complete = obj.optString("verification_uri_complete").ifBlank {
            "$verificationUri?user_code=$userCode"
        }
        return TadoDeviceAuthStart(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verificationUri,
            verificationUriComplete = complete,
            expiresInSec = obj.optInt("expires_in", 300).coerceAtLeast(30),
            intervalSec = obj.optInt("interval", 5).coerceAtLeast(2)
        )
    }

    internal fun parseTokensJson(json: String, nowMs: Long = System.currentTimeMillis()): TadoTokens {
        val obj = JSONObject(json)
        val access = obj.getString("access_token")
        val refresh = obj.getString("refresh_token")
        val expiresInSec = obj.optLong("expires_in", 600L).coerceAtLeast(60L)
        return TadoTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = nowMs + expiresInSec * 1000L
        )
    }

    internal fun parseMePrimaryHome(json: String): Pair<Long, String> {
        val obj = JSONObject(json)
        val homes = obj.getJSONArray("homes")
        if (homes.length() == 0) throw IllegalStateException("No Tado homes found on account")
        val first = homes.getJSONObject(0)
        return first.getLong("id") to first.optString("name", "Home").ifBlank { "Home" }
    }

    internal fun parseZonesJson(json: String): List<TadoZoneSummary> {
        val arr = JSONArray(json)
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optInt("id", -1)
                val name = obj.optString("name", "").trim()
                if (id < 0 || name.isEmpty()) continue
                add(
                    TadoZoneSummary(
                        id = id,
                        name = name,
                        type = TadoZoneType.fromRaw(obj.optString("type"))
                    )
                )
            }
        }
    }

    internal fun parseZoneStatesJson(
        json: String,
        zoneSummaries: List<TadoZoneSummary>
    ): List<TadoZoneState> {
        val root = JSONObject(json)
        val statesObj = root.optJSONObject("zoneStates") ?: JSONObject()
        val summaryById = zoneSummaries.associateBy { it.id }

        val orderedIds = if (zoneSummaries.isNotEmpty()) {
            zoneSummaries.map { it.id }
        } else {
            buildList {
                val keys = statesObj.keys()
                while (keys.hasNext()) {
                    keys.next().toIntOrNull()?.let { add(it) }
                }
                sort()
            }
        }

        return orderedIds.mapNotNull { id ->
            val stateObj = statesObj.optJSONObject(id.toString()) ?: return@mapNotNull null
            val summary = summaryById[id]
            val setting = stateObj.optJSONObject("setting")
            val resolvedType = summary?.type
                ?.takeIf { it != TadoZoneType.UNKNOWN }
                ?: TadoZoneType.fromRaw(
                    stateObj.optString("zoneType").ifBlank { setting?.optString("type").orEmpty() }
                )
            val resolvedName = summary?.name?.ifBlank { null } ?: "Zone $id"
            val powerOn = setting?.optString("power", "OFF")?.equals("ON", ignoreCase = true) == true
            val targetTempC = setting?.optJSONObject("temperature")
                ?.takeIf { it.has("celsius") }
                ?.optDouble("celsius")

            val sensorData = stateObj.optJSONObject("sensorDataPoints")
            val insideTempC = sensorData?.optJSONObject("insideTemperature")
                ?.takeIf { it.has("celsius") }
                ?.optDouble("celsius")
            val humidityPct = sensorData?.optJSONObject("humidity")
                ?.takeIf { it.has("percentage") }
                ?.optDouble("percentage")

            val activityData = stateObj.optJSONObject("activityDataPoints")
            val heatingPowerPct = activityData?.optJSONObject("heatingPower")
                ?.takeIf { it.has("percentage") }
                ?.optDouble("percentage")
                ?: 0.0

            val overlay = stateObj.optJSONObject("overlay")
            val overlayType = stateObj.optString("overlayType", "").ifBlank { null }
            val hasOverlay = overlay != null || overlayType != null
            val overlayTermination = overlay?.optJSONObject("termination")?.optString("type")?.ifBlank { null }

            val linkState = stateObj.optJSONObject("link")?.optString("state", "ONLINE").orEmpty()
            val online = !linkState.equals("OFFLINE", ignoreCase = true)

            TadoZoneState(
                id = id,
                name = resolvedName,
                type = resolvedType,
                powerOn = powerOn,
                insideTempC = insideTempC,
                targetTempC = targetTempC,
                humidityPct = humidityPct,
                heatingPowerPct = heatingPowerPct,
                hasManualOverlay = hasOverlay,
                overlayTermination = overlayTermination,
                online = online
            )
        }
    }

    internal fun buildHeatingOverlayJson(powerOn: Boolean, celsius: Double?): String {
        val setting = JSONObject().apply {
            put("type", "HEATING")
            put("power", if (powerOn) "ON" else "OFF")
            if (powerOn && celsius != null) {
                put("temperature", JSONObject().put("celsius", celsius))
            }
        }
        val termination = JSONObject().put("type", "NEXT_TIME_BLOCK")
        return JSONObject()
            .put("setting", setting)
            .put("termination", termination)
            .toString()
    }

    internal fun buildHotWaterOverlayJson(powerOn: Boolean, durationSeconds: Int = 1800): String {
        val setting = JSONObject().apply {
            put("type", "HOT_WATER")
            put("power", if (powerOn) "ON" else "OFF")
        }
        val termination = if (powerOn) {
            JSONObject()
                .put("type", "TIMER")
                .put("durationInSeconds", durationSeconds.coerceIn(60, 14_400))
        } else {
            JSONObject().put("type", "NEXT_TIME_BLOCK")
        }
        return JSONObject()
            .put("setting", setting)
            .put("termination", termination)
            .toString()
    }
}
