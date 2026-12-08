package com.dandroid.tv.data

import android.content.Context
import com.dandroid.tv.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WeatherTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun weatherStore_defaultsToNull_persistsLocationAndFreshnessCleanly() {
        val store = WeatherStore(context)
        assertNull(store.getLocation())
        assertNull(store.getCachedSnapshot())
        assertFalse(store.isCacheFresh(10_000L))

        val london = WeatherLocation("London", 51.5072, -0.1276)
        store.saveLocation(london)
        assertEquals(london, store.getLocation())

        val snapshot = WeatherSnapshot(
            tempC = 11.4,
            weatherCode = 2,
            isDay = true,
            fetchedAtMs = 1_000_000L,
            rainChancePct = 35
        )
        store.saveSnapshot(snapshot)
        assertEquals(snapshot, store.getCachedSnapshot())
        assertTrue(store.isCacheFresh(nowMs = 1_000_000L + 5 * 60_000L))
        assertFalse(store.isCacheFresh(nowMs = 1_000_000L + 20 * 60_000L))

        // Changing coordinates clears stale cached weather snapshot
        val dublin = WeatherLocation("Dublin", 53.3498, -6.2603)
        store.saveLocation(dublin)
        assertEquals(dublin, store.getLocation())
        assertNull(store.getCachedSnapshot())

        store.clearLocation()
        assertNull(store.getLocation())
        assertNull(store.getCachedSnapshot())
    }

    @Test
    fun weatherClient_parsesOpenMeteoWeatherAndGeocodingJson_andMapsIcons() {
        val weatherJson = """
            {
              "current": {
                "time": "2026-12-03T10:45",
                "interval": 900,
                "temperature_2m": 8.6,
                "is_day": 0,
                "weather_code": 61
              },
              "hourly": {
                "precipitation_probability": [42, 55, 20]
              }
            }
        """.trimIndent()
        val parsedWeather = WeatherClient.parseCurrentWeatherJson(weatherJson, nowMs = 42_000L)
        assertNotNull(parsedWeather)
        assertEquals(8.6, parsedWeather!!.tempC, 0.001)
        assertEquals(61, parsedWeather.weatherCode)
        assertFalse(parsedWeather.isDay)
        assertEquals(42, parsedWeather.rainChancePct)
        assertEquals(42_000L, parsedWeather.fetchedAtMs)

        val geoJson = """
            {
              "results": [
                {
                  "name": "London",
                  "latitude": 51.50853,
                  "longitude": -0.12574,
                  "country": "United Kingdom",
                  "admin1": "England"
                }
              ]
            }
        """.trimIndent()
        val places = WeatherClient.parseGeocodingJson(geoJson)
        assertEquals(1, places.size)
        assertEquals("London, England, United Kingdom", places[0].displayLabel())

        assertEquals("Rain", WeatherClient.describeWeatherCode(61))
        assertEquals(R.drawable.ic_weather_rain, WeatherClient.iconResForWeatherCode(61, true))
        assertEquals(R.drawable.ic_weather_sun, WeatherClient.iconResForWeatherCode(0, true))
        assertEquals(R.drawable.ic_weather_moon, WeatherClient.iconResForWeatherCode(0, false))
        assertEquals(R.drawable.ic_weather_storm, WeatherClient.iconResForWeatherCode(95, true))
    }
}
