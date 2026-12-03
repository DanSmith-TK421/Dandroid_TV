package com.dandroid.tv.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.dandroid.tv.model.DockItemId
import com.dandroid.tv.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPackageManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class AppCatalogRepositoryTest {

    private lateinit var context: Context
    private lateinit var shadowPm: ShadowPackageManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowPm = shadowOf(context.packageManager)
    }

    @Test
    fun dockApps_returnsExactEightItemsInSpecOrder() {
        val repo = AppCatalogRepository(context.packageManager)

        val apps = repo.dockApps()

        assertEquals(
            listOf(
                DockItemId.TIVIMATE,
                DockItemId.IPLAYER,
                DockItemId.PRIME,
                DockItemId.YOUTUBE,
                DockItemId.PXPLAY,
                DockItemId.LUNA,
                DockItemId.SURFSHARK,
                DockItemId.SETTINGS
            ),
            apps.map { it.id }
        )
        assertEquals(
            listOf(
                "TiviMate",
                "BBC iPlayer",
                "Prime Video",
                "YouTube",
                "PXPlay",
                "Amazon Luna",
                "Surfshark",
                "Settings"
            ),
            apps.map { it.title }
        )
        assertEquals(
            listOf(DockItemId.TIVIMATE, DockItemId.SURFSHARK),
            apps.filter { it.showVpnDot }.map { it.id }
        )
        assertEquals(listOf("ar.tvplayer.tv"), apps[0].candidatePackages)
        assertEquals(listOf("uk.co.freeview.bbc", "com.nvidia.bbciplayer"), apps[1].candidatePackages)
        assertEquals(listOf("com.amazon.amazonvideo.livingroom"), apps[2].candidatePackages)
        assertEquals(listOf("com.google.android.youtube.tv", "com.teamsmart.videomanager.tv"), apps[3].candidatePackages)
        assertEquals(listOf("psplay.grill.com", "com.grill.psplay"), apps[4].candidatePackages)
        assertEquals(listOf("com.amazon.spiderpork"), apps[5].candidatePackages)
        assertEquals("https://luna.amazon.co.uk", apps[5].fallbackUrl)
        assertEquals(listOf("com.surfshark.vpnclient.android"), apps[6].candidatePackages)
        assertTrue(apps[7].candidatePackages.isEmpty())
    }

    @Test
    fun resolveLaunchTarget_returnsPackageIntentWhenInstalled() {
        registerLaunchableApp(
            packageName = "com.nvidia.bbciplayer",
            activityName = "com.nvidia.bbciplayer.MainActivity",
            label = "BBC iPlayer",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        val repo = AppCatalogRepository(context.packageManager)
        val iplayerSpec = repo.dockApps().first { it.id == DockItemId.IPLAYER }

        val target = repo.resolveLaunchTarget(iplayerSpec)

        assertTrue("Expected PackageIntent for secondary candidate, got $target", target is LaunchTarget.PackageIntent)
        val pkgTarget = target as LaunchTarget.PackageIntent
        assertEquals("com.nvidia.bbciplayer", pkgTarget.packageName)
        assertNotNull(pkgTarget.intent.component)
    }

    @Test
    fun resolveLaunchTarget_returnsMissingAppWithoutThrowingWhenAbsent() {
        val repo = AppCatalogRepository(context.packageManager, lunaFallbackEnabled = false)
        val pxplaySpec = repo.dockApps().first { it.id == DockItemId.PXPLAY }
        val lunaSpec = repo.dockApps().first { it.id == DockItemId.LUNA }

        assertEquals(LaunchTarget.MissingApp("psplay.grill.com"), repo.resolveLaunchTarget(pxplaySpec))
        assertEquals(LaunchTarget.MissingApp("com.amazon.spiderpork"), repo.resolveLaunchTarget(lunaSpec))
    }

    @Test
    fun resolveLaunchTarget_routesLunaToWebFallbackWhenEnabled() {
        val repo = AppCatalogRepository(context.packageManager, lunaFallbackEnabled = true)
        val lunaSpec = repo.dockApps().first { it.id == DockItemId.LUNA }

        val target = repo.resolveLaunchTarget(lunaSpec)

        assertEquals(LaunchTarget.WebFallback("https://luna.amazon.co.uk"), target)
    }

    @Test
    fun resolveTvInputsIntent_usesPreferredComponentWhenResolvable() {
        val preferred = ComponentName(
            "com.tcl.tv",
            "com.tcl.sourcemenu.sourcemanager.EnableViewInputLauncher"
        )
        registerComponent(preferred, "TV Inputs")
        val repo = AppCatalogRepository(context.packageManager)

        val resolved = repo.resolveTvInputsIntent()

        assertNotNull(resolved)
        assertEquals(preferred, resolved?.component)
    }

    @Test
    fun resolveTvInputsIntent_fallsBackToViewInputsActionWhenPreferredMissing() {
        val fallbackComp = ComponentName("com.android.tv.inputs", "com.android.tv.inputs.InputsActivity")
        registerComponent(fallbackComp, "Inputs", action = "com.android.tv.action.VIEW_INPUTS")
        val repo = AppCatalogRepository(context.packageManager)

        val resolved = repo.resolveTvInputsIntent()

        assertNotNull(resolved)
        assertEquals("com.android.tv.action.VIEW_INPUTS", resolved?.action)
    }

    @Test
    fun resolveTvInputsIntent_returnsNullWhenNothingResolvable() {
        val repo = AppCatalogRepository(context.packageManager)
        assertNull(repo.resolveTvInputsIntent())
    }

    @Test
    fun listAllLaunchableApps_excludesSelfPackageAndSortsAlphabetically() {
        registerLaunchableApp(
            packageName = "com.dandroid.tv",
            activityName = "com.dandroid.tv.ui.MainActivity",
            label = "Dandroid TV",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "org.videolan.vlc",
            activityName = "org.videolan.vlc.StartActivity",
            label = "VLC",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "com.netflix.ninja",
            activityName = "com.netflix.ninja.MainActivity",
            label = "Netflix",
            category = Intent.CATEGORY_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "com.amazon.amazonvideo.livingroom",
            activityName = "com.amazon.ignition.IgnitionActivity",
            label = "Amazon Prime",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "com.amazon.amazonvideo.livingroom",
            activityName = "com.amazon.ignition.IgnitionActivity",
            label = "Amazon Prime",
            category = Intent.CATEGORY_LAUNCHER
        )

        val repo = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val apps = repo.listAllLaunchableApps()

        assertEquals(
            listOf(
                InstalledApp(label = "Amazon Prime", packageName = "com.amazon.amazonvideo.livingroom"),
                InstalledApp(label = "Netflix", packageName = "com.netflix.ninja"),
                InstalledApp(label = "VLC", packageName = "org.videolan.vlc")
            ),
            apps
        )
    }

    @Test
    fun listAllLaunchableApps_hidesSystemStubsAndDeduplicatesFreeviewItvWrapper() {
        val hiddenCases = listOf(
            "com.android.camera2" to "Camera",
            "com.android.messaging" to "Messaging",
            "com.tcl.initsetup" to "Initial Setup",
            "org.chromium.webview_shell" to "WebView Shell",
            "uk.co.freeview.systemdistributor" to "distributor"
        )
        hiddenCases.forEachIndexed { idx, (pkg, label) ->
            registerLaunchableApp(
                packageName = pkg,
                activityName = "$pkg.MainActivity$idx",
                label = label,
                category = Intent.CATEGORY_LAUNCHER
            )
        }
        registerLaunchableApp(
            packageName = "uk.co.freeview.itv",
            activityName = "uk.co.freeview.templatewrapper.MainActivity",
            label = "ITVX",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "air.ITVMobilePlayer",
            activityName = "com.itv.tenft.itvhub.ItvActivity",
            label = "ITVX",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "uk.co.freeview.ch4_vod",
            activityName = "uk.co.freeview.templatewrapper.MainActivity",
            label = "Channel 4",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "com.channel4.ondemand",
            activityName = "com.channel4.ondemand.MainActivity",
            label = "Channel 4",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )

        val repo = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val apps = repo.listAllLaunchableApps()

        assertEquals(
            listOf(
                InstalledApp(label = "Channel 4", packageName = "com.channel4.ondemand"),
                InstalledApp(label = "ITVX", packageName = "air.ITVMobilePlayer")
            ),
            apps
        )
    }

    @Test
    fun resolveDockItemsAndDrawerApps_excludesPinnedAppsAndHonorsCustomOrder() {
        registerLaunchableApp(
            packageName = "ar.tvplayer.tv",
            activityName = "ar.tvplayer.tv.ui.MainActivity",
            label = "TiviMate",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "com.netflix.ninja",
            activityName = "com.netflix.ninja.MainActivity",
            label = "Netflix",
            category = Intent.CATEGORY_LEANBACK_LAUNCHER
        )
        registerLaunchableApp(
            packageName = "org.videolan.vlc",
            activityName = "org.videolan.vlc.StartActivity",
            label = "VLC",
            category = Intent.CATEGORY_LAUNCHER
        )

        val repo = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val dockItems = repo.resolveDockItems(listOf("ar.tvplayer.tv", "com.netflix.ninja"))
        assertEquals(listOf("ar.tvplayer.tv", "com.netflix.ninja"), dockItems.map { it.packageName })
        assertNotNull(dockItems[0].spec)

        // Drawer excludes apps already pinned in Dock, and puts VLC before alphabetical rest
        val drawerApps = repo.resolveDrawerApps(
            pinnedDockKeys = setOf("ar.tvplayer.tv"),
            customOrder = listOf("org.videolan.vlc")
        )
        assertEquals(
            listOf(
                InstalledApp(label = "VLC", packageName = "org.videolan.vlc"),
                InstalledApp(label = "Netflix", packageName = "com.netflix.ninja")
            ),
            drawerApps
        )
    }

    private fun registerLaunchableApp(
        packageName: String,
        activityName: String,
        label: String,
        category: String
    ) {
        val component = ComponentName(packageName, activityName)
        registerComponent(component, label)
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(category)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        shadowPm.addIntentFilterForActivity(component, filter)
    }

    private fun registerComponent(
        component: ComponentName,
        label: String,
        action: String? = null
    ) {
        val pkgInfo = PackageInfo().apply {
            packageName = component.packageName
            applicationInfo = ApplicationInfo().apply {
                packageName = component.packageName
                nonLocalizedLabel = label
            }
        }
        shadowPm.installPackage(pkgInfo)
        val activityInfo = shadowPm.addActivityIfNotPresent(component)
        activityInfo.nonLocalizedLabel = label
        activityInfo.exported = true
        activityInfo.enabled = true
        if (action != null) {
            val filter = IntentFilter(action).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            shadowPm.addIntentFilterForActivity(component, filter)
        }
    }
}
