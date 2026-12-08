package com.dandroid.tv.tado

import android.content.Context
import com.dandroid.tv.ui.SmartHomeOverlayView
import org.json.JSONObject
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
class TadoClientAndStoreTest {

    private lateinit var context: Context
    private lateinit var store: TadoStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(TadoStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = TadoStore(context)
    }

    @Test
    fun parseDeviceAuthJson_extractsCodesUrlsAndPollingInterval() {
        val raw = """
            {
              "device_code": "dev-123",
              "user_code": "ABC-XYZ",
              "verification_uri": "https://login.tado.com/oauth2/device",
              "verification_uri_complete": "https://login.tado.com/oauth2/device?user_code=ABC-XYZ",
              "expires_in": 300,
              "interval": 5
            }
        """.trimIndent()
        val parsed = TadoClient.parseDeviceAuthJson(raw)
        assertEquals("dev-123", parsed.deviceCode)
        assertEquals("ABC-XYZ", parsed.userCode)
        assertEquals("https://login.tado.com/oauth2/device?user_code=ABC-XYZ", parsed.verificationUriComplete)
        assertEquals(300, parsed.expiresInSec)
        assertEquals(5, parsed.intervalSec)
    }

    @Test
    fun parseZoneStatesJson_parsesRoomsAndHotWater_andEnforcesHotWaterHeatingRule() {
        val summaries = listOf(
            TadoZoneSummary(0, "Hot Water", TadoZoneType.HOT_WATER),
            TadoZoneSummary(1, "Living Room", TadoZoneType.HEATING),
            TadoZoneSummary(2, "Bedroom", TadoZoneType.HEATING)
        )
        val rawStatesHotWaterOnly = """
            {
              "zoneStates": {
                "0": {
                  "setting": { "type": "HOT_WATER", "power": "ON" },
                  "overlay": { "type": "MANUAL", "termination": { "type": "TIMER" } },
                  "link": { "state": "ONLINE" }
                },
                "1": {
                  "setting": { "type": "HEATING", "power": "ON", "temperature": { "celsius": 20.5 } },
                  "activityDataPoints": { "heatingPower": { "percentage": 0.0 } },
                  "sensorDataPoints": {
                    "insideTemperature": { "celsius": 20.6 },
                    "humidity": { "percentage": 49.0 }
                  },
                  "overlay": null,
                  "link": { "state": "ONLINE" }
                },
                "2": {
                  "setting": { "type": "HEATING", "power": "OFF" },
                  "activityDataPoints": { "heatingPower": { "percentage": 0.0 } },
                  "sensorDataPoints": {
                    "insideTemperature": { "celsius": 17.8 },
                    "humidity": { "percentage": 55.0 }
                  },
                  "overlayType": "MANUAL",
                  "link": { "state": "ONLINE" }
                }
              }
            }
        """.trimIndent()

        val zonesHotWaterOnIdle = TadoClient.parseZoneStatesJson(rawStatesHotWaterOnly, summaries)
        assertEquals(3, zonesHotWaterOnIdle.size)
        val snapHotWaterOnIdle = TadoHomeSnapshot(1234L, "Home", zonesHotWaterOnIdle, 1000L)
        assertFalse(
            "isHeatingOn must be false when Hot Water is ON but no room is calling for heat",
            snapHotWaterOnIdle.isHeatingOn
        )
        assertEquals(TadoBoilerStatus.HOT_WATER_ON, snapHotWaterOnIdle.boilerStatus)
        assertEquals(20.6, snapHotWaterOnIdle.roomById(1)?.insideTempC ?: 0.0, 0.01)
        assertEquals(17.8, snapHotWaterOnIdle.roomById(2)?.insideTempC ?: 0.0, 0.01)

        // HW OFF + Bedroom valve 80% -> boilerStatus OFF (requires Hot Water ON for heat!), badge shows VALVE 80% without WATER OFF
        val zonesWaterOffRoomCalling = zonesHotWaterOnIdle.map {
            when (it.id) {
                0 -> it.copy(powerOn = false)
                2 -> it.copy(powerOn = true, heatingPowerPct = 80.0)
                else -> it
            }
        }
        val snapWaterOffRoomCalling = TadoHomeSnapshot(1234L, "Home", zonesWaterOffRoomCalling, 1000L)
        assertFalse(snapWaterOffRoomCalling.isHeatingOn)
        assertEquals(TadoBoilerStatus.OFF, snapWaterOffRoomCalling.boilerStatus)
        val waterOffBadge = snapWaterOffRoomCalling.roomById(2)!!.formatStatusBadge(hotWaterOn = false)
        assertEquals("VALVE 80%", waterOffBadge)
        assertFalse(waterOffBadge.contains("WATER OFF"))

        // HW ON + Bedroom valve 80% -> HEATING_ON + HEATING 80% badge
        val zonesHeatingActive = zonesWaterOffRoomCalling.map {
            if (it.id == 0) it.copy(powerOn = true) else it
        }
        val snapHeatingActive = TadoHomeSnapshot(1234L, "Home", zonesHeatingActive, 1000L)
        assertTrue(snapHeatingActive.isHeatingOn)
        assertEquals(TadoBoilerStatus.HEATING_ON, snapHeatingActive.boilerStatus)
        assertEquals("HEATING 80%", snapHeatingActive.roomById(2)!!.formatStatusBadge(hotWaterOn = true))

        // HW OFF + all rooms 0% -> OFF
        val zonesAllIdle = zonesHotWaterOnIdle.map {
            if (it.id == 0) it.copy(powerOn = false) else it
        }
        val snapAllIdle = TadoHomeSnapshot(1234L, "Home", zonesAllIdle, 1000L)
        assertFalse(snapAllIdle.isHeatingOn)
        assertEquals(TadoBoilerStatus.OFF, snapAllIdle.boilerStatus)
    }

    @Test
    fun overlayBuilders_clampHalfDegreeAndUseDistinctHotWaterSchemas() {
        val heatingJson = JSONObject(TadoClient.buildHeatingOverlayJson(powerOn = true, celsius = TadoClient.clampAndRoundHalfDegree(26.2)))
        assertEquals("HEATING", heatingJson.getJSONObject("setting").getString("type"))
        assertEquals("ON", heatingJson.getJSONObject("setting").getString("power"))
        assertEquals(25.0, heatingJson.getJSONObject("setting").getJSONObject("temperature").getDouble("celsius"), 0.01)
        assertEquals("NEXT_TIME_BLOCK", heatingJson.getJSONObject("termination").getString("type"))
        assertEquals(19.5, TadoClient.clampAndRoundHalfDegree(19.4), 0.01)

        val hwOnJson = JSONObject(TadoClient.buildHotWaterOverlayJson(powerOn = true, durationSeconds = 1800))
        assertEquals("HOT_WATER", hwOnJson.getJSONObject("setting").getString("type"))
        assertEquals("ON", hwOnJson.getJSONObject("setting").getString("power"))
        assertEquals("TIMER", hwOnJson.getJSONObject("termination").getString("type"))
        assertEquals(1800, hwOnJson.getJSONObject("termination").getInt("durationInSeconds"))

        val hwOffJson = JSONObject(TadoClient.buildHotWaterOverlayJson(powerOn = false))
        assertEquals("OFF", hwOffJson.getJSONObject("setting").getString("power"))
        assertEquals("NEXT_TIME_BLOCK", hwOffJson.getJSONObject("termination").getString("type"))
    }

    @Test
    fun tadoStore_persistsTokensSelectedRoomFreshnessAndRateLimitCooldown() {
        assertFalse(store.isLinked())
        assertEquals(TadoStore.NO_ROOM_SELECTED, store.getSelectedRoomZoneId())

        store.saveTokens(TadoTokens("acc-1", "ref-1", 99_999L))
        assertTrue(store.isLinked())
        assertEquals("ref-1", store.getTokens()?.refreshToken)

        store.setSelectedRoomZoneId(2)
        assertEquals(2, store.getSelectedRoomZoneId())

        val snapshot = TadoHomeSnapshot(
            homeId = 9001L,
            homeName = "Family Home",
            zones = listOf(
                TadoZoneState(2, "Kitchen", TadoZoneType.HEATING, powerOn = true, insideTempC = 21.2, heatingPowerPct = 15.0)
            ),
            fetchedAtMs = 1_000_000L
        )
        store.saveSnapshot(snapshot)
        assertNotNull(store.getCachedSnapshot())
        assertTrue(store.isCacheFresh(nowMs = 1_000_000L + 10 * 60_000L))
        assertFalse(store.isCacheFresh(nowMs = 1_000_000L + 35 * 60_000L))

        store.setRateLimitedUntilMs(2_000_000L)
        assertTrue(store.isRateLimited(nowMs = 1_500_000L))
        assertFalse(store.isRateLimited(nowMs = 2_500_000L))

        store.clearAll()
        assertFalse(store.isLinked())
        assertNull(store.getCachedSnapshot())
    }

    @Test
    fun tadoGridColumns_switchesBetweenTwoAndThreeColumns() {
        for (count in 0..4) {
            assertEquals("Expected 2 columns for $count room(s)", 2, SmartHomeOverlayView.tadoGridColumns(count))
        }
        for (count in 5..8) {
            assertEquals("Expected 3 columns for $count room(s)", 3, SmartHomeOverlayView.tadoGridColumns(count))
        }
    }
}
