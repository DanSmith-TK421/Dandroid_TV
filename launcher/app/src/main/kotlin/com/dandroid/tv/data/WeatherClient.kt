package com.dandroid.tv.data

import com.dandroid.tv.R
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class GeocodingResult(
    val name: String,
    val admin1: String?,
    val country: String?,
    val latitude: Double,
    val longitude: Double
) {
    fun displayLabel(): String =
        listOfNotNull(
            name.takeIf { it.isNotBlank() },
            admin1?.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) },
            country?.takeIf { it.isNotBlank() }
        ).joinToString(", ")
}

/**
 * Lightweight keyless Open-Meteo HTTP client using platform HttpURLConnection and org.json
 * (zero extra dependencies, tiny footprint, strict 5s network timeouts).
 */
class WeatherClient(
    private val fetcher: (String) -> String? = ::defaultHttpGet
) {

    fun fetchCurrentWeather(latitude: Double, longitude: Double): WeatherSnapshot? {
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=$latitude&longitude=$longitude" +
            "&current=temperature_2m,weather_code,is_day" +
            "&hourly=precipitation_probability&forecast_hours=3&timezone=auto"
        val body = fetcher(url) ?: return null
        return parseCurrentWeatherJson(body, System.currentTimeMillis())
    }

    fun searchCities(query: String): List<GeocodingResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=en&format=json"
        val body = fetcher(url) ?: return emptyList()
        return parseGeocodingJson(body)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000

        private fun defaultHttpGet(urlString: String): String? {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(urlString).openConnection() as? HttpURLConnection) ?: return null
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty("User-Agent", "DandroidTV/1.0")
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } finally {
                connection?.disconnect()
            }
        }

        fun parseCurrentWeatherJson(
            json: String,
            nowMs: Long = System.currentTimeMillis()
        ): WeatherSnapshot? {
            return try {
                val root = JSONObject(json)
                val current = root.optJSONObject("current") ?: return null
                if (!current.has("temperature_2m") || !current.has("weather_code")) return null
                val temp = current.getDouble("temperature_2m")
                val code = current.getInt("weather_code")
                val isDay = current.optInt("is_day", 1) == 1
                val rainArray = root.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
                val rainChancePct = if (rainArray != null && rainArray.length() > 0 && !rainArray.isNull(0)) {
                    rainArray.optInt(0, -1).takeIf { it in 0..100 }
                } else {
                    null
                }
                WeatherSnapshot(
                    tempC = temp,
                    weatherCode = code,
                    isDay = isDay,
                    fetchedAtMs = nowMs,
                    rainChancePct = rainChancePct
                )
            } catch (_: JSONException) {
                null
            }
        }

        fun parseGeocodingJson(json: String): List<GeocodingResult> {
            return try {
                val root = JSONObject(json)
                val results = root.optJSONArray("results") ?: return emptyList()
                val items = ArrayList<GeocodingResult>(results.length())
                for (i in 0 until results.length()) {
                    val obj = results.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "").trim()
                    if (name.isEmpty() || !obj.has("latitude") || !obj.has("longitude")) continue
                    items += GeocodingResult(
                        name = name,
                        admin1 = obj.optString("admin1", "").takeIf { it.isNotBlank() },
                        country = obj.optString("country", "").takeIf { it.isNotBlank() },
                        latitude = obj.getDouble("latitude"),
                        longitude = obj.getDouble("longitude")
                    )
                }
                items
            } catch (_: JSONException) {
                emptyList()
            }
        }

        fun describeWeatherCode(code: Int): String = when (code) {
            0 -> "Clear"
            1 -> "Mainly Clear"
            2 -> "Partly Cloudy"
            3 -> "Cloudy"
            45, 48 -> "Foggy"
            51, 53, 55, 56, 57 -> "Drizzle"
            61, 63, 65, 66, 67 -> "Rain"
            71, 73, 75, 77, 85, 86 -> "Snow"
            80, 81, 82 -> "Showers"
            95, 96, 99 -> "Storms"
            else -> "Clear"
        }

        fun iconResForWeatherCode(code: Int, isDay: Boolean): Int = when (code) {
            0, 1 -> if (isDay) R.drawable.ic_weather_sun else R.drawable.ic_weather_moon
            2 -> R.drawable.ic_weather_partly_cloudy
            3 -> R.drawable.ic_weather_cloud
            45, 48 -> R.drawable.ic_weather_fog
            51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> R.drawable.ic_weather_rain
            71, 73, 75, 77, 85, 86 -> R.drawable.ic_weather_snow
            95, 96, 99 -> R.drawable.ic_weather_storm
            else -> if (isDay) R.drawable.ic_weather_sun else R.drawable.ic_weather_moon
        }
    }
}
