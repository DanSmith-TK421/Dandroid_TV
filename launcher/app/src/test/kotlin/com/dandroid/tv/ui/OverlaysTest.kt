package com.dandroid.tv.ui

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.InterfaceSnapshot
import com.dandroid.tv.data.NetworkStatusMonitor
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.model.BuiltinPreset
import com.dandroid.tv.model.DockItemId
import com.dandroid.tv.model.InstalledApp
import com.dandroid.tv.model.RotationInterval
import com.dandroid.tv.model.WallpaperConfig
import com.dandroid.tv.model.WallpaperMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowPackageManager
import java.io.ByteArrayOutputStream
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class OverlaysTest {

    private lateinit var context: Context
    private lateinit var shadowPm: ShadowPackageManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowPm = shadowOf(context.packageManager)
    }

    @Test
    fun wallpaperOverlay_qrModalStartsPhotoUploadServerOnOpenAndStopsOnClose() {
        val tempDir = Files.createTempDirectory("dandroid-wp-overlay-qr").toFile()
        val overlay = WallpaperOverlayView(context)
        try {
            val store = WallpaperStore(context, tempDir)
            val monitor = NetworkStatusMonitor(context) {
                listOf(
                    InterfaceSnapshot(
                        name = "eth0",
                        isUp = true,
                        isLoopback = false,
                        ipv4Addresses = listOf("192.168.86.41")
                    )
                )
            }
            var closed = false

            overlay.open(
                store = store,
                networkMonitor = monitor,
                onConfigChanged = {},
                onClose = { closed = true },
                bindHostOverride = "127.0.0.1"
            )

            assertFalse("QR modal should be hidden initially", overlay.isQrModalVisible())
            assertFalse("Upload server must not run before QR modal opens", overlay.isUploadServerRunning())

            val btnAddPhotos = overlay.findViewById<View>(R.id.btnAddPhotosPhone)
            assertNotNull("Expected Add Photos from Phone button", btnAddPhotos)
            btnAddPhotos.performClick()

            assertTrue("QR modal must become visible on click", overlay.isQrModalVisible())
            assertEquals(View.VISIBLE, overlay.findViewById<View>(R.id.qrModalOverlay).visibility)
            assertTrue("Upload server must be running while QR modal is open", overlay.isUploadServerRunning())

            val qrImage = overlay.findViewById<ImageView>(R.id.qrCodeImage)
            assertNotNull("QR ImageView drawable must be rendered", qrImage.drawable)

            val qrUrl = overlay.findViewById<TextView>(R.id.qrUrlText).text.toString()
            assertTrue("QR URL must start with http:// (was $qrUrl)", qrUrl.contains("http://"))
            assertTrue("QR URL must contain ?token= (was $qrUrl)", qrUrl.contains("?token="))

            overlay.close()

            assertFalse("Upload server must stop when overlay closes", overlay.isUploadServerRunning())
            assertFalse("QR modal must be hidden when overlay closes", overlay.isQrModalVisible())
            assertTrue("onClose callback must fire when close() is invoked", closed)
        } finally {
            overlay.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun wallpaperOverlay_selectingModePresetAndDeletingPhotoUpdatesConfigAndStore() {
        val tempDir = Files.createTempDirectory("dandroid-wp-overlay-cfg").toFile()
        val overlay = WallpaperOverlayView(context)
        try {
            val store = WallpaperStore(context, tempDir)
            store.importPhoto(createSolidPng(40, 24, Color.CYAN)).getOrThrow()
            assertEquals(1, store.listUploadedPhotos().size)

            val monitor = NetworkStatusMonitor(context) { emptyList() }
            val observedConfigs = mutableListOf<WallpaperConfig>()

            overlay.open(
                store = store,
                networkMonitor = monitor,
                onConfigChanged = { observedConfigs += it },
                onClose = {}
            )

            overlay.findViewById<View>(R.id.chipModeRotation).performClick()
            overlay.findViewById<View>(R.id.chipInterval15m).performClick()

            val updatedConfig = store.getConfig()
            assertEquals(WallpaperMode.ROTATION, updatedConfig.mode)
            assertEquals(RotationInterval.FIFTEEN_MIN, updatedConfig.interval)
            assertTrue("onConfigChanged must fire when mode/interval change", observedConfigs.size >= 2)
            assertEquals(RotationInterval.FIFTEEN_MIN, observedConfigs.last().interval)

            overlay.findViewById<View>(R.id.presetWarmSunset).performClick()
            assertEquals(BuiltinPreset.WARM_SUNSET, store.getConfig().selectedPreset)

            val uploadedContainer = overlay.findViewById<LinearLayout>(R.id.uploadedPhotosContainer)
            assertEquals(1, uploadedContainer.childCount)
            val deleteBtn = uploadedContainer.getChildAt(0).findViewById<View>(R.id.btnDeletePhoto)
            assertNotNull("Uploaded photo card must expose Delete button", deleteBtn)
            deleteBtn.performClick()

            assertTrue("Deleting photo must remove it from WallpaperStore", store.listUploadedPhotos().isEmpty())
            assertEquals(0, uploadedContainer.childCount)
        } finally {
            overlay.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun settingsOverlay_listsInstalledAppsAndDisplaysSystemDiagnostics() {
        registerLaunchableApp(
            packageName = "com.dandroid.tv",
            activityName = "com.dandroid.tv.ui.MainActivity",
            label = "Dandroid TV",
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

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = shadowOf(cm)
        shadowCm.clearAllNetworks()
        val ethNetwork = ShadowNetwork.newInstance(101)
        val ethCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        shadowCm.addNetwork(ethNetwork, null)
        shadowCm.setNetworkCapabilities(ethNetwork, ethCaps)
        val vpnNetwork = ShadowNetwork.newInstance(102)
        val vpnCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        }
        shadowCm.addNetwork(vpnNetwork, null)
        shadowCm.setNetworkCapabilities(vpnNetwork, vpnCaps)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        shadowOf(am).setMemoryInfo(
            ActivityManager.MemoryInfo().apply {
                availMem = 920L * 1024L * 1024L
                totalMem = 2048L * 1024L * 1024L
            }
        )

        val catalog = AppCatalogRepository(context.packageManager, selfPackageName = "com.dandroid.tv")
        val monitor = NetworkStatusMonitor(context) {
            listOf(
                InterfaceSnapshot("eth0", isUp = true, isLoopback = false, ipv4Addresses = listOf("192.168.86.41"))
            )
        }

        val launchedApps = mutableListOf<InstalledApp>()
        val overlay = SettingsOverlayView(context)
        try {
            overlay.open(
                catalog = catalog,
                networkMonitor = monitor,
                inputsComponent = AppCatalogRepository.DEFAULT_INPUTS_COMPONENT,
                onOpenWallpapers = {},
                onLaunchApp = { launchedApps += it },
                onClose = {}
            )

            val grid = overlay.findViewById<GridLayout>(R.id.allAppsGrid)
            assertEquals("Expected Netflix and VLC, excluding com.dandroid.tv", 2, grid.childCount)
            val labels = (0 until grid.childCount).map { idx ->
                grid.getChildAt(idx).findViewById<TextView>(R.id.appLabel).text.toString()
            }
            assertEquals(listOf("Netflix", "VLC"), labels)

            grid.getChildAt(0).performClick()
            assertEquals(listOf(InstalledApp("Netflix", "com.netflix.ninja")), launchedApps)

            val diagnostics = overlay.findViewById<TextView>(R.id.diagnosticsText).text.toString()
            assertTrue("Diagnostics must contain RAM in MB (was: $diagnostics)", diagnostics.contains("MB"))
            assertTrue("Diagnostics must contain LAN IPv4 (was: $diagnostics)", diagnostics.contains("192.168.86.41"))
            assertTrue("Diagnostics must contain VPN state (was: $diagnostics)", diagnostics.contains("VPN ON"))
            assertTrue("Diagnostics must contain version text (was: $diagnostics)", diagnostics.contains("1.0.0"))
        } finally {
            overlay.close()
        }
    }

    @Test
    fun closingOverlay_returnsDpadFocusToDockWithoutTrappingFocusInGoneView() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val overlayHost = activity.findViewById<FrameLayout>(R.id.overlayHost)
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)

        activity.openWallpapersOverlay()

        assertEquals(View.VISIBLE, overlayHost.visibility)
        assertTrue("Focus must move inside overlayHost when overlay opens", overlayHost.hasFocus())

        // Back press closes overlay and restores D-pad focus to a visible focusable dock tile
        activity.onBackPressedDispatcher.onBackPressed()

        assertEquals(View.GONE, overlayHost.visibility)
        assertFalse("overlayHost must not retain focus when GONE", overlayHost.hasFocus())
        assertTrue("Dock container must regain focus on overlay close", dockContainer.hasFocus())
        val focusedDockTile = dockContainer.findFocus()
        assertNotNull("A visible dock tile must hold focus", focusedDockTile)
        assertEquals(View.VISIBLE, focusedDockTile!!.visibility)
        assertTrue(focusedDockTile.isFocusable)

        // Also test closing via onStop() while QR upload modal is active
        activity.openWallpapersOverlay()
        val wpOverlay = overlayHost.getChildAt(0) as WallpaperOverlayView
        wpOverlay.findViewById<View>(R.id.btnAddPhotosPhone).performClick()
        assertTrue(wpOverlay.isQrModalVisible())
        assertTrue(wpOverlay.isUploadServerRunning())

        // First Back press closes QR modal only, leaving WallpaperOverlayView open
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse("Back must close QR modal first", wpOverlay.isQrModalVisible())
        assertFalse("Upload server must stop when QR modal closes", wpOverlay.isUploadServerRunning())
        assertEquals(View.VISIBLE, overlayHost.visibility)

        // Reopen QR modal and verify onStop() guarantees full cleanup & focus restoration
        wpOverlay.findViewById<View>(R.id.btnAddPhotosPhone).performClick()
        assertTrue(wpOverlay.isUploadServerRunning())

        controller.pause().stop()

        assertFalse("onStop() must stop PhotoUploadServer", wpOverlay.isUploadServerRunning())
        assertEquals(View.GONE, overlayHost.visibility)
        assertFalse("overlayHost must not keep focus after onStop()", overlayHost.hasFocus())
        assertTrue("Dock must hold focus when overlays close on onStop()", dockContainer.hasFocus())
        assertEquals(DockItemId.TIVIMATE, dockContainer.findFocus()?.tag)
    }

    private fun registerLaunchableApp(
        packageName: String,
        activityName: String,
        label: String,
        category: String
    ) {
        val component = ComponentName(packageName, activityName)
        val pkgInfo = PackageInfo().apply {
            this.packageName = packageName
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                nonLocalizedLabel = label
            }
        }
        shadowPm.installPackage(pkgInfo)
        val activityInfo = shadowPm.addActivityIfNotPresent(component)
        activityInfo.nonLocalizedLabel = label
        activityInfo.exported = true
        activityInfo.enabled = true
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(category)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        shadowPm.addIntentFilterForActivity(component, filter)
    }

    private fun createSolidPng(width: Int, height: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
