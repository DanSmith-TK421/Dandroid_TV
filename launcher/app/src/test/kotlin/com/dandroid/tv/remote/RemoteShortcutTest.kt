package com.dandroid.tv.remote

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.CameraStore
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.SmartDeviceStore
import com.dandroid.tv.data.WeatherLocation
import com.dandroid.tv.data.WeatherSnapshot
import com.dandroid.tv.data.WeatherStore
import com.dandroid.tv.tado.TadoHomeSnapshot
import com.dandroid.tv.tado.TadoStore
import com.dandroid.tv.tado.TadoTokens
import com.dandroid.tv.tado.TadoZoneState
import com.dandroid.tv.tado.TadoZoneType
import com.dandroid.tv.ui.MainActivity
import com.dandroid.tv.ui.SmartHomeOverlayView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class RemoteShortcutTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        RemoteShortcutDispatcher.resetDebounceForTest()
        context.getSharedPreferences(TadoStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(WeatherStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun resolveAction_mapsSpareTclKeysAndIgnoresStandardNavigationKeys() {
        assertEquals(
            ShortcutAction.LAUNCH_TIVIMATE,
            RemoteShortcutDispatcher.resolveAction(RemoteShortcutDispatcher.KEYCODE_TCL_TKEY)
        )
        assertEquals(
            ShortcutAction.TOGGLE_SIDEBAR,
            RemoteShortcutDispatcher.resolveAction(RemoteShortcutDispatcher.KEYCODE_TCL_DASHBOARD)
        )
        assertEquals(
            ShortcutAction.NONE,
            RemoteShortcutDispatcher.resolveAction(KeyEvent.KEYCODE_DPAD_CENTER)
        )
        assertEquals(
            ShortcutAction.NONE,
            RemoteShortcutDispatcher.resolveAction(KeyEvent.KEYCODE_HOME)
        )
    }

    @Test
    fun shouldDispatch_enforces500msDebouncePerAction() {
        assertFalse(RemoteShortcutDispatcher.shouldDispatch(ShortcutAction.NONE, 0L))
        assertTrue(RemoteShortcutDispatcher.shouldDispatch(ShortcutAction.TOGGLE_SIDEBAR, 100L))
        assertFalse(RemoteShortcutDispatcher.shouldDispatch(ShortcutAction.TOGGLE_SIDEBAR, 450L))
        assertTrue(RemoteShortcutDispatcher.shouldDispatch(ShortcutAction.LAUNCH_TIVIMATE, 200L))
        assertTrue(RemoteShortcutDispatcher.shouldDispatch(ShortcutAction.TOGGLE_SIDEBAR, 600L))
    }

    @Test
    fun mainActivity_actionOpenSmartHome_togglesHubOverlay() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val overlayHost = activity.findViewById<FrameLayout>(R.id.overlayHost)

        controller.newIntent(Intent(MainActivity.ACTION_OPEN_SMART_HOME))
        assertEquals(View.VISIBLE, overlayHost.visibility)
        val overlay = overlayHost.getChildAt(0) as SmartHomeOverlayView
        assertEquals(View.VISIBLE, overlay.findViewById<View>(R.id.smartHomeTabsRow).visibility)
        assertEquals(View.VISIBLE, overlay.findViewById<View>(R.id.areaSmartDevices).visibility)
        assertEquals(View.GONE, overlay.findViewById<View>(R.id.areaCamerasList).visibility)

        controller.newIntent(Intent(MainActivity.ACTION_OPEN_SMART_HOME))
        assertEquals(View.GONE, overlayHost.visibility)
    }

    @Test
    fun mainActivity_actionOpenHeating_opensDedicatedHeatingOverlay() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val overlayHost = activity.findViewById<FrameLayout>(R.id.overlayHost)

        controller.newIntent(Intent(MainActivity.ACTION_OPEN_HEATING))
        assertEquals(View.VISIBLE, overlayHost.visibility)
        val overlay = overlayHost.getChildAt(0) as SmartHomeOverlayView
        assertEquals(View.GONE, overlay.findViewById<View>(R.id.smartHomeTabsRow).visibility)
        assertEquals(View.VISIBLE, overlay.findViewById<View>(R.id.areaHeating).visibility)
        assertEquals(View.GONE, overlay.findViewById<View>(R.id.areaSmartDevices).visibility)
        assertEquals(View.GONE, overlay.findViewById<View>(R.id.areaCamerasList).visibility)
    }

    @Test
    fun mainActivity_heatingPillAndIndoorWeatherReflectTadoHotWaterAndSelectedRoom() {
        val weatherStore = WeatherStore(context)
        weatherStore.saveLocation(WeatherLocation("Belfast", 54.5973, -5.9301))
        weatherStore.saveSnapshot(
            WeatherSnapshot(
                tempC = 9.0,
                weatherCode = 3,
                isDay = true,
                fetchedAtMs = System.currentTimeMillis(),
                rainChancePct = 40
            )
        )

        val tadoStore = TadoStore(context)
        tadoStore.saveTokens(TadoTokens("acc", "ref", System.currentTimeMillis() + 600_000L))
        tadoStore.saveHomeInfo(42L, "Home")
        tadoStore.setSelectedRoomZoneId(1)

        // Case 1: Hot Water OFF + Room 75% -> HEATING OFF
        tadoStore.saveSnapshot(
            TadoHomeSnapshot(
                homeId = 42L,
                homeName = "Home",
                zones = listOf(
                    TadoZoneState(0, "Hot Water", TadoZoneType.HOT_WATER, powerOn = false),
                    TadoZoneState(
                        id = 1,
                        name = "Living Room",
                        type = TadoZoneType.HEATING,
                        powerOn = true,
                        insideTempC = 20.4,
                        targetTempC = 21.0,
                        heatingPowerPct = 75.0
                    )
                ),
                fetchedAtMs = System.currentTimeMillis()
            )
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val heatingPill = activity.findViewById<View>(R.id.heatingPill)
        val heatingTextView = activity.findViewById<TextView>(R.id.heatingPillText)
        val indoorText = activity.findViewById<TextView>(R.id.weatherIndoorText).text.toString()
        val weatherText = activity.findViewById<TextView>(R.id.weatherText).text.toString()
        val rainText = activity.findViewById<TextView>(R.id.weatherRainText).text.toString()

        assertEquals(View.VISIBLE, heatingPill.visibility)
        assertEquals("HEATING OFF", heatingTextView.text.toString())
        assertEquals("20.4°", indoorText)
        assertFalse("Room name should be omitted from weather pill", indoorText.contains("Living Room") || weatherText.contains("Living Room"))
        assertEquals("9°", weatherText)
        assertEquals("40%", rainText)

        // Case 2: Hot Water ON + Room 0% -> HOT WATER ON
        tadoStore.saveSnapshot(
            TadoHomeSnapshot(
                homeId = 42L,
                homeName = "Home",
                zones = listOf(
                    TadoZoneState(0, "Hot Water", TadoZoneType.HOT_WATER, powerOn = true),
                    TadoZoneState(
                        id = 1,
                        name = "Living Room",
                        type = TadoZoneType.HEATING,
                        powerOn = true,
                        insideTempC = 20.4,
                        targetTempC = 21.0,
                        heatingPowerPct = 0.0
                    )
                ),
                fetchedAtMs = System.currentTimeMillis()
            )
        )
        activity.applyTadoState()
        assertEquals("HOT WATER ON", heatingTextView.text.toString())

        // Case 3: Hot Water ON + Room 75% -> HEATING ON
        tadoStore.saveSnapshot(
            TadoHomeSnapshot(
                homeId = 42L,
                homeName = "Home",
                zones = listOf(
                    TadoZoneState(0, "Hot Water", TadoZoneType.HOT_WATER, powerOn = true),
                    TadoZoneState(
                        id = 1,
                        name = "Living Room",
                        type = TadoZoneType.HEATING,
                        powerOn = true,
                        insideTempC = 20.4,
                        targetTempC = 21.0,
                        heatingPowerPct = 75.0
                    )
                ),
                fetchedAtMs = System.currentTimeMillis()
            )
        )
        activity.applyTadoState()
        assertEquals("HEATING ON", heatingTextView.text.toString())
    }

    @Test
    fun smartHomeOverlay_dedicatedModesHideTabsAndIsolateTargetArea() {
        val smartOverlay = SmartHomeOverlayView(context)
        val monitor = NetworkStatusMonitor(context) { emptyList() }
        val cameraStore = CameraStore(context)
        val smartDeviceStore = SmartDeviceStore(context)

        smartOverlay.open(
            store = cameraStore,
            monitor = monitor,
            onClose = {},
            smartDeviceStore = smartDeviceStore,
            mode = SmartHomeOverlayView.SmartHomeMode.SMART_DEVICES_ONLY
        )
        assertEquals(View.GONE, smartOverlay.findViewById<View>(R.id.smartHomeTabsRow).visibility)
        assertEquals(View.VISIBLE, smartOverlay.findViewById<View>(R.id.areaSmartDevices).visibility)
        assertEquals(View.GONE, smartOverlay.findViewById<View>(R.id.areaCamerasList).visibility)
        smartOverlay.close()

        val camOverlay = SmartHomeOverlayView(context)
        camOverlay.open(
            store = cameraStore,
            monitor = monitor,
            onClose = {},
            smartDeviceStore = smartDeviceStore,
            mode = SmartHomeOverlayView.SmartHomeMode.CAMERAS_ONLY
        )
        assertEquals(View.GONE, camOverlay.findViewById<View>(R.id.smartHomeTabsRow).visibility)
        assertEquals(View.GONE, camOverlay.findViewById<View>(R.id.areaSmartDevices).visibility)
        assertEquals(View.VISIBLE, camOverlay.findViewById<View>(R.id.areaCamerasList).visibility)
        camOverlay.close()
    }

    @Test
    fun accessibilityService_suspendsKeyFilteringForSettingsPairingAndLunaOnly() {
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.android.tv.settings",
                "com.android.tv.settings.accessories.BluetoothPairingDialog"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.android.tv.settings",
                "com.android.tv.settings.accessories.AddAccessoryActivity"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.android.bluetooth",
                "com.android.bluetooth.btservice.AdapterService"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.android.permissioncontroller",
                "com.android.packageinstaller.permission.ui.GrantPermissionsActivity"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.google.android.packageinstaller",
                "com.android.packageinstaller.InstallStart"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.dandroid.tv",
                "com.dandroid.tv.ui.LunaFallbackActivity"
            )
        )

        assertFalse(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.dandroid.tv",
                "com.dandroid.tv.ui.MainActivity"
            )
        )
        assertFalse(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "ar.tvplayer.tv",
                "ar.tvplayer.tv.ui.MainActivity"
            )
        )
        assertFalse(
            RemoteShortcutAccessibilityService.shouldSuspendKeyFiltering(
                "com.google.android.youtube.tv",
                "com.google.android.apps.youtube.tv.activity.MainActivity"
            )
        )
    }

    @Test
    fun accessibilityService_ignoresTransientWindowsAndKeepsRealActivities() {
        assertTrue(RemoteShortcutAccessibilityService.isTransientWindow(null, "SomeClass"))
        assertTrue(RemoteShortcutAccessibilityService.isTransientWindow("", "SomeClass"))
        assertTrue(RemoteShortcutAccessibilityService.isTransientWindow("android", "android.app.Dialog"))
        assertTrue(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.android.systemui",
                "com.android.systemui.volume.VolumeDialogImpl"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.dandroid.tv",
                "android.widget.Toast"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.dandroid.tv",
                "android.widget.PopupWindow"
            )
        )
        assertTrue(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.google.android.inputmethod.latin",
                "com.android.inputmethod.latin.LatinIME"
            )
        )

        assertFalse(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.android.tv.settings",
                "com.android.tv.settings.accessories.BluetoothPairingDialog"
            )
        )
        assertFalse(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.dandroid.tv",
                "com.dandroid.tv.ui.LunaFallbackActivity"
            )
        )
        assertFalse(
            RemoteShortcutAccessibilityService.isTransientWindow(
                "com.dandroid.tv",
                "com.dandroid.tv.ui.MainActivity"
            )
        )
    }
}
