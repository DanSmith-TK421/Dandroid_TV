package com.dandroid.tv.data

import android.content.Context

data class WeatherLocation(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

data class WeatherSnapshot(
    val tempC: Double,
    val weatherCode: Int,
    val isDay: Boolean,
    val fetchedAtMs: Long,
    val rainChancePct: Int? = null
)

/**
 * Stores the user's configured weather city/coordinates and last fetched snapshot locally
 * in SharedPreferences. Defaults to unconfigured (null) until the user chooses a location.
 */
class WeatherStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getLocation(): WeatherLocation? {
        val name = prefs.getString(KEY_LOC_NAME, null)?.trim().orEmpty()
        val lat = prefs.getString(KEY_LOC_LAT, null)?.toDoubleOrNull()
        val lon = prefs.getString(KEY_LOC_LON, null)?.toDoubleOrNull()
        if (name.isEmpty() || lat == null || lon == null) return null
        return WeatherLocation(name = name, latitude = lat, longitude = lon)
    }

    fun saveLocation(location: WeatherLocation) {
        val current = getLocation()
        val editor = prefs.edit()
            .putString(KEY_LOC_NAME, location.name.trim())
            .putString(KEY_LOC_LAT, location.latitude.toString())
            .putString(KEY_LOC_LON, location.longitude.toString())
        if (current == null || current.latitude != location.latitude || current.longitude != location.longitude) {
            editor
                .remove(KEY_TEMP_C)
                .remove(KEY_WEATHER_CODE)
                .remove(KEY_IS_DAY)
                .remove(KEY_FETCHED_AT_MS)
                .remove(KEY_RAIN_CHANCE_PCT)
        }
        editor.apply()
    }

    fun clearLocation() {
        prefs.edit()
            .remove(KEY_LOC_NAME)
            .remove(KEY_LOC_LAT)
            .remove(KEY_LOC_LON)
            .remove(KEY_TEMP_C)
            .remove(KEY_WEATHER_CODE)
            .remove(KEY_IS_DAY)
            .remove(KEY_FETCHED_AT_MS)
            .remove(KEY_RAIN_CHANCE_PCT)
            .apply()
    }

    fun getCachedSnapshot(): WeatherSnapshot? {
        if (!prefs.contains(KEY_FETCHED_AT_MS)) return null
        val temp = prefs.getString(KEY_TEMP_C, null)?.toDoubleOrNull() ?: return null
        val code = prefs.getInt(KEY_WEATHER_CODE, -1)
        val isDay = prefs.getBoolean(KEY_IS_DAY, true)
        val fetchedAt = prefs.getLong(KEY_FETCHED_AT_MS, 0L)
        if (code < 0 || fetchedAt <= 0L) return null
        val rainChancePct = if (prefs.contains(KEY_RAIN_CHANCE_PCT)) {
            prefs.getInt(KEY_RAIN_CHANCE_PCT, -1).takeIf { it in 0..100 }
        } else {
            null
        }
        return WeatherSnapshot(
            tempC = temp,
            weatherCode = code,
            isDay = isDay,
            fetchedAtMs = fetchedAt,
            rainChancePct = rainChancePct
        )
    }

    fun saveSnapshot(snapshot: WeatherSnapshot) {
        val editor = prefs.edit()
            .putString(KEY_TEMP_C, snapshot.tempC.toString())
            .putInt(KEY_WEATHER_CODE, snapshot.weatherCode)
            .putBoolean(KEY_IS_DAY, snapshot.isDay)
            .putLong(KEY_FETCHED_AT_MS, snapshot.fetchedAtMs)
        if (snapshot.rainChancePct != null) {
            editor.putInt(KEY_RAIN_CHANCE_PCT, snapshot.rainChancePct.coerceIn(0, 100))
        } else {
            editor.remove(KEY_RAIN_CHANCE_PCT)
        }
        editor.apply()
    }

    fun isCacheFresh(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = DEFAULT_CACHE_MAX_AGE_MS
    ): Boolean {
        val snapshot = getCachedSnapshot() ?: return false
        val ageMs = nowMs - snapshot.fetchedAtMs
        return ageMs in 0L..maxAgeMs
    }

    companion object {
        internal const val PREFS_NAME = "dandroid_weather_prefs"
        internal const val DEFAULT_CACHE_MAX_AGE_MS = 15 * 60 * 1000L

        private const val KEY_LOC_NAME = "loc_name"
        private const val KEY_LOC_LAT = "loc_lat"
        private const val KEY_LOC_LON = "loc_lon"
        private const val KEY_TEMP_C = "cache_temp_c"
        private const val KEY_WEATHER_CODE = "cache_code"
        private const val KEY_IS_DAY = "cache_is_day"
        private const val KEY_FETCHED_AT_MS = "cache_fetched_at_ms"
        private const val KEY_RAIN_CHANCE_PCT = "cache_rain_chance_pct"
    }
}
