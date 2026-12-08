package com.dandroid.tv.tado

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local private store for Tado OAuth2 tokens, zone directory, cached states, rate-limit backoff,
 * and per-TV selected room ID (`selectedRoomZoneId`).
 */
class TadoStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isLinked(): Boolean =
        !prefs.getString(KEY_REFRESH_TOKEN, null).isNullOrBlank()

    fun getTokens(): TadoTokens? {
        val refresh = prefs.getString(KEY_REFRESH_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        val access = prefs.getString(KEY_ACCESS_TOKEN, null).orEmpty()
        val expiresAt = prefs.getLong(KEY_TOKEN_EXPIRES_AT_MS, 0L)
        return TadoTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = expiresAt
        )
    }

    /** Synchronous `commit()` guarantees single-use rotating refresh tokens survive process kills. */
    fun saveTokens(tokens: TadoTokens) {
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, tokens.accessToken)
            .putString(KEY_REFRESH_TOKEN, tokens.refreshToken)
            .putLong(KEY_TOKEN_EXPIRES_AT_MS, tokens.expiresAtMs)
            .commit()
    }

    fun getHomeId(): Long = prefs.getLong(KEY_HOME_ID, -1L)

    fun getHomeName(): String = prefs.getString(KEY_HOME_NAME, null).orEmpty()

    fun saveHomeInfo(homeId: Long, homeName: String) {
        prefs.edit()
            .putLong(KEY_HOME_ID, homeId)
            .putString(KEY_HOME_NAME, homeName)
            .apply()
    }

    fun getZoneSummaries(): List<TadoZoneSummary> {
        val raw = prefs.getString(KEY_ZONES_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optInt("id", -1)
                    val name = obj.optString("name", "").trim()
                    if (id < 0 || name.isEmpty()) continue
                    val type = TadoZoneType.fromRaw(obj.optString("type"))
                    add(TadoZoneSummary(id = id, name = name, type = type))
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }

    fun saveZoneSummaries(zones: List<TadoZoneSummary>) {
        val arr = JSONArray()
        for (z in zones) {
            arr.put(
                JSONObject().apply {
                    put("id", z.id)
                    put("name", z.name)
                    put("type", z.type.name)
                }
            )
        }
        prefs.edit().putString(KEY_ZONES_JSON, arr.toString()).apply()
    }

    fun getSelectedRoomZoneId(): Int = prefs.getInt(KEY_SELECTED_ROOM_ZONE_ID, NO_ROOM_SELECTED)

    fun setSelectedRoomZoneId(zoneId: Int) {
        prefs.edit().putInt(KEY_SELECTED_ROOM_ZONE_ID, zoneId).apply()
    }

    fun getRateLimitedUntilMs(): Long = prefs.getLong(KEY_RATE_LIMITED_UNTIL_MS, 0L)

    fun setRateLimitedUntilMs(untilMs: Long) {
        prefs.edit().putLong(KEY_RATE_LIMITED_UNTIL_MS, untilMs).apply()
    }

    fun isRateLimited(nowMs: Long = System.currentTimeMillis()): Boolean =
        getRateLimitedUntilMs() > nowMs

    fun getCachedSnapshot(): TadoHomeSnapshot? {
        val raw = prefs.getString(KEY_SNAPSHOT_JSON, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val homeId = obj.optLong("homeId", -1L)
            if (homeId <= 0L) return null
            val homeName = obj.optString("homeName", "Home")
            val fetchedAtMs = obj.optLong("fetchedAtMs", 0L)
            val zonesArr = obj.optJSONArray("zones") ?: JSONArray()
            val zones = buildList {
                for (i in 0 until zonesArr.length()) {
                    val z = zonesArr.optJSONObject(i) ?: continue
                    val id = z.optInt("id", -1)
                    val name = z.optString("name", "").trim()
                    if (id < 0 || name.isEmpty()) continue
                    add(
                        TadoZoneState(
                            id = id,
                            name = name,
                            type = TadoZoneType.fromRaw(z.optString("type")),
                            powerOn = z.optBoolean("powerOn", false),
                            insideTempC = if (z.has("insideTempC")) z.optDouble("insideTempC") else null,
                            targetTempC = if (z.has("targetTempC")) z.optDouble("targetTempC") else null,
                            humidityPct = if (z.has("humidityPct")) z.optDouble("humidityPct") else null,
                            heatingPowerPct = z.optDouble("heatingPowerPct", 0.0),
                            hasManualOverlay = z.optBoolean("hasManualOverlay", false),
                            overlayTermination = z.optString("overlayTermination", "").ifBlank { null },
                            online = z.optBoolean("online", true)
                        )
                    )
                }
            }
            TadoHomeSnapshot(
                homeId = homeId,
                homeName = homeName,
                zones = zones,
                fetchedAtMs = fetchedAtMs
            )
        } catch (_: JSONException) {
            null
        }
    }

    fun saveSnapshot(snapshot: TadoHomeSnapshot) {
        val zonesArr = JSONArray()
        for (z in snapshot.zones) {
            zonesArr.put(
                JSONObject().apply {
                    put("id", z.id)
                    put("name", z.name)
                    put("type", z.type.name)
                    put("powerOn", z.powerOn)
                    z.insideTempC?.let { put("insideTempC", it) }
                    z.targetTempC?.let { put("targetTempC", it) }
                    z.humidityPct?.let { put("humidityPct", it) }
                    put("heatingPowerPct", z.heatingPowerPct)
                    put("hasManualOverlay", z.hasManualOverlay)
                    z.overlayTermination?.let { put("overlayTermination", it) }
                    put("online", z.online)
                }
            )
        }
        val root = JSONObject().apply {
            put("homeId", snapshot.homeId)
            put("homeName", snapshot.homeName)
            put("fetchedAtMs", snapshot.fetchedAtMs)
            put("zones", zonesArr)
        }
        prefs.edit().putString(KEY_SNAPSHOT_JSON, root.toString()).apply()
    }

    fun isCacheFresh(
        maxAgeMs: Long = AUTO_REFRESH_INTERVAL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val snap = getCachedSnapshot() ?: return false
        return nowMs >= snap.fetchedAtMs && (nowMs - snap.fetchedAtMs) <= maxAgeMs
    }

    fun clearAll() {
        prefs.edit().clear().commit()
    }

    companion object {
        internal const val PREFS_NAME = "dandroid_tado_prefs"
        const val NO_ROOM_SELECTED = -1
        /** Free Tado accounts are capped at 100 API requests/day (~30 min background cadence). */
        const val AUTO_REFRESH_INTERVAL_MS = 30 * 60 * 1000L
        const val OVERLAY_REFRESH_INTERVAL_MS = 2 * 60 * 1000L

        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_TOKEN_EXPIRES_AT_MS = "token_expires_at_ms"
        private const val KEY_HOME_ID = "home_id"
        private const val KEY_HOME_NAME = "home_name"
        private const val KEY_ZONES_JSON = "zones_json"
        private const val KEY_SNAPSHOT_JSON = "snapshot_json"
        private const val KEY_SELECTED_ROOM_ZONE_ID = "selected_room_zone_id"
        private const val KEY_RATE_LIMITED_UNTIL_MS = "rate_limited_until_ms"
    }
}
