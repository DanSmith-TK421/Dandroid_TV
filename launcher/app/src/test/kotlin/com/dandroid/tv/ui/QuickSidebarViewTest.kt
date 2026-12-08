package com.dandroid.tv.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.RecentAppsStore
import com.dandroid.tv.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class QuickSidebarViewTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("dandroid_recent_apps_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun open_showsQuickControlsVpnAndRecentApps_andHandlesClickAndRightKeyClose() {
        val shadowPm = shadowOf(context.packageManager)
        val netflixComp = ComponentName("com.netflix.ninja", "com.netflix.ninja.MainActivity")
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = netflixComp.packageName
                applicationInfo = ApplicationInfo().apply {
                    packageName = netflixComp.packageName
                    nonLocalizedLabel = "Netflix"
                }
            }
        )
        val actInfo = shadowPm.addActivityIfNotPresent(netflixComp)
        actInfo.nonLocalizedLabel = "Netflix"
        actInfo.exported = true
        actInfo.enabled = true
        shadowPm.addIntentFilterForActivity(
            netflixComp,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) }
        )

        val recentStore = RecentAppsStore(context)
        recentStore.recordLaunch("com.netflix.ninja")

        val catalog = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val sidebar = QuickSidebarView(context)
        var settingsOpened = false
        var launchedRecent: InstalledApp? = null
        var closedCount = 0

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = true,
            onInputs = {},
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = { settingsOpened = true },
            onLaunchRecent = { launchedRecent = it },
            onClose = { closedCount++ }
        )

        assertEquals(
            context.getString(R.string.vpn_on),
            sidebar.findViewById<TextView>(R.id.sidebarVpnStatus).text.toString()
        )
        val recents = sidebar.findViewById<LinearLayout>(R.id.sidebarRecentsContainer)
        assertEquals(1, recents.childCount)
        assertEquals(
            "Netflix",
            recents.getChildAt(0).findViewById<TextView>(R.id.sidebarAppLabel).text.toString()
        )

        recents.getChildAt(0).performClick()
        assertEquals(InstalledApp("Netflix", "com.netflix.ninja"), launchedRecent)
        assertEquals(1, closedCount)

        // Re-open and test Quick Settings row + DPAD_RIGHT close
        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = false,
            onInputs = {},
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = { settingsOpened = true },
            onLaunchRecent = {},
            onClose = { closedCount++ }
        )
        sidebar.findViewById<View>(R.id.sidebarItemSettings).performClick()
        assertTrue(settingsOpened)
        assertEquals(2, closedCount)

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = false,
            onInputs = {},
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = {},
            onLaunchRecent = {},
            onClose = { closedCount++ }
        )
        sidebar.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        )
        sidebar.layout(0, 0, 1000, 600)
        sidebar.findViewById<View>(R.id.sidebarItemInputs).requestFocus()
        val firstRow = sidebar.findViewById<View>(R.id.sidebarItemInputs)
        assertTrue(firstRow.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertEquals(3, closedCount)
    }

    @Test
    fun sidebarSmartDevicesAndCameras_invokeDistinctCallbacksAndCloseSidebar() {
        val recentStore = RecentAppsStore(context)
        val catalog = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val sidebar = QuickSidebarView(context)
        var smartDevicesOpened = 0
        var heatingOpened = 0
        var camerasOpened = 0
        var closedCount = 0

        assertEquals(
            "Smart Devices",
            sidebar.findViewById<TextView>(R.id.sidebarLabelSmartDevices).text.toString()
        )
        assertEquals(
            "Heating",
            sidebar.findViewById<TextView>(R.id.sidebarLabelHeating).text.toString()
        )
        assertEquals(
            "Cameras",
            sidebar.findViewById<TextView>(R.id.sidebarLabelCameras).text.toString()
        )

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = false,
            onInputs = {},
            onSmartDevices = { smartDevicesOpened++ },
            onHeating = { heatingOpened++ },
            onCameras = { camerasOpened++ },
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = {},
            onLaunchRecent = {},
            onClose = { closedCount++ }
        )
        sidebar.findViewById<View>(R.id.sidebarItemSmartDevices).performClick()
        assertEquals(1, smartDevicesOpened)
        assertEquals(0, heatingOpened)
        assertEquals(0, camerasOpened)
        assertEquals(1, closedCount)

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = false,
            onInputs = {},
            onSmartDevices = { smartDevicesOpened++ },
            onHeating = { heatingOpened++ },
            onCameras = { camerasOpened++ },
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = {},
            onLaunchRecent = {},
            onClose = { closedCount++ }
        )
        sidebar.findViewById<View>(R.id.sidebarItemHeating).performClick()
        assertEquals(1, smartDevicesOpened)
        assertEquals(1, heatingOpened)
        assertEquals(0, camerasOpened)
        assertEquals(2, closedCount)

        sidebar.open(
            catalog = catalog,
            recentAppsStore = recentStore,
            vpnActive = false,
            onInputs = {},
            onSmartDevices = { smartDevicesOpened++ },
            onHeating = { heatingOpened++ },
            onCameras = { camerasOpened++ },
            onWallpapers = {},
            onVpn = {},
            onAmbient = {},
            onSettings = {},
            onLaunchRecent = {},
            onClose = { closedCount++ }
        )
        sidebar.findViewById<View>(R.id.sidebarItemCameras).performClick()
        assertEquals(1, smartDevicesOpened)
        assertEquals(1, heatingOpened)
        assertEquals(1, camerasOpened)
        assertEquals(3, closedCount)
    }
}