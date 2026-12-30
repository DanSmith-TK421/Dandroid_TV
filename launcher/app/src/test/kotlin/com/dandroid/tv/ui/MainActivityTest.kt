package com.dandroid.tv.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.WallpaperStore
import com.dandroid.tv.model.BuiltinPreset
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class MainActivityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun onCreate_showsCleanBrandingSixUnifiedDockTilesAndTopBarControls() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        val brandMark = activity.findViewById<View>(R.id.brandMark)
        val wordmarkPrimary = activity.findViewById<TextView>(R.id.brandWordmarkPrimary)
        val wordmarkSecondary = activity.findViewById<TextView>(R.id.brandWordmarkSecondary)
        val statusBar = activity.findViewById<LinearLayout>(R.id.statusBar)
        val vpnPill = activity.findViewById<View>(R.id.vpnPill)
        val inputsChip = activity.findViewById<View>(R.id.inputsChip)
        val settingsChip = activity.findViewById<View>(R.id.settingsChip)
        val homeChipSlot = activity.findViewById<TextView>(R.id.homeChipSlot)
        val dateText = activity.findViewById<TextView>(R.id.dateModeSubtitle).text.toString()
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)

        assertEquals(View.VISIBLE, brandMark.visibility)
        assertEquals("DANDROID", wordmarkPrimary.text.toString())
        assertEquals("TV", wordmarkSecondary.text.toString())
        assertEquals(5, statusBar.childCount)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.heatingPill).visibility)
        assertEquals(View.VISIBLE, vpnPill.visibility)
        assertEquals(View.VISIBLE, inputsChip.visibility)
        assertEquals(View.VISIBLE, settingsChip.visibility)
        assertEquals(View.VISIBLE, homeChipSlot.visibility)
        assertEquals("Smart Home", homeChipSlot.text.toString())
        assertFalse("Date subtitle must not show STATIC text", dateText.contains("STATIC", ignoreCase = true))
        assertFalse("Date subtitle must not show ROTATION text", dateText.contains("ROTATION", ignoreCase = true))
        assertEquals("Dock should contain 6 customizable 16:9 tiles", 6, dockContainer.childCount)
        assertEquals(View.GONE, dockContainer.getChildAt(0).findViewById<View>(R.id.tileLabel).visibility)
        val firstFocusRing = dockContainer.getChildAt(0).findViewById<View>(R.id.tileFocusRing)
        assertTrue(
            "Tile focus ring should use PrismFocusRingDrawable",
            firstFocusRing.background is PrismFocusRingDrawable
        )
        assertTrue(
            "Focused tile must propagate state_focused through tileCardContainer to tileFocusRing",
            dockContainer.getChildAt(0).isFocused &&
                firstFocusRing.drawableState.contains(android.R.attr.state_focused)
        )
        assertEquals(View.GONE, activity.findViewById<View>(R.id.weatherPill).visibility)
    }

    @Test
    fun brandLockupOrDpadLeft_opensSidebar_andBackClosesWithoutTrappingFocus() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val sidebarHost = activity.findViewById<FrameLayout>(R.id.sidebarHost)
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)

        activity.findViewById<View>(R.id.brandLockup).performClick()
        assertEquals(View.VISIBLE, sidebarHost.visibility)
        assertTrue(sidebarHost.hasFocus())

        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(View.GONE, sidebarHost.visibility)
        assertFalse(sidebarHost.hasFocus())
        assertTrue(dockContainer.hasFocus())
    }

    @Test
    fun dpadDownExpandsAppDrawer_andBackCollapsesToDock() {
        val pm = shadowOf(context.packageManager)
        val comp = ComponentName("com.netflix.ninja", "com.netflix.ninja.MainActivity")
        pm.installPackage(
            PackageInfo().apply {
                packageName = comp.packageName
                applicationInfo = ApplicationInfo().apply {
                    packageName = comp.packageName
                    nonLocalizedLabel = "Netflix"
                }
            }
        )
        val actInfo = pm.addActivityIfNotPresent(comp)
        actInfo.nonLocalizedLabel = "Netflix"
        actInfo.exported = true
        actInfo.enabled = true
        pm.addIntentFilterForActivity(
            comp,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) }
        )

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val sheet = activity.findViewById<LinearLayout>(R.id.dockAndDrawerSheet)
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)
        val drawerScroll = activity.findViewById<ScrollView>(R.id.appDrawerScroll)
        val drawerGrid = activity.findViewById<GridLayout>(R.id.appDrawerGrid)

        assertTrue("Sheet parent must clip child RenderNodes at bounds", sheet.clipChildren)
        assertTrue("Drawer ScrollView must clip scrolled children below dock", drawerScroll.clipChildren)
        assertTrue("Drawer ScrollView must clip to padding so dispatchDraw clips scrolled rows", drawerScroll.clipToPadding)
        val dockTileLp = dockContainer.getChildAt(0).layoutParams as ViewGroup.MarginLayoutParams
        val drawerTileLp = drawerGrid.getChildAt(0).layoutParams as ViewGroup.MarginLayoutParams
        assertEquals("Dock and Drawer tiles must match width", dockTileLp.width, drawerTileLp.width)
        assertEquals("Dock and Drawer tiles must match leftMargin", dockTileLp.leftMargin, drawerTileLp.leftMargin)
        assertEquals("Dock and Drawer tiles must match rightMargin", dockTileLp.rightMargin, drawerTileLp.rightMargin)

        assertFalse(activity.isAppDrawerExpanded)
        assertEquals(1, drawerGrid.childCount)

        dockContainer.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue("DPAD_DOWN on dock must expand App Drawer", activity.isAppDrawerExpanded)
        assertTrue("App Drawer Row 0 must hold focus when expanded", drawerGrid.hasFocus())

        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse("Back press must collapse App Drawer", activity.isAppDrawerExpanded)
        assertTrue("Dock must regain focus on App Drawer collapse", dockContainer.hasFocus())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun missingAppLaunch_showsToastWithoutCrashing_andLunaUsesFallbackByDefault() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)

        val pxplayTile = (0 until dockContainer.childCount)
            .map { dockContainer.getChildAt(it) }
            .firstOrNull { it.tag == "psplay.grill.com" }
        assertNotNull("PXPlay tile should be present in dock", pxplayTile)

        pxplayTile!!.performClick()

        val latestToast = ShadowToast.getTextOfLatestToast()
        assertFalse("Expected graceful Toast when app is missing", latestToast.isNullOrBlank())

        val lunaTile = (0 until dockContainer.childCount)
            .map { dockContainer.getChildAt(it) }
            .firstOrNull { it.tag == "com.amazon.spiderpork" }
        assertNotNull("Luna tile should be present in dock", lunaTile)

        lunaTile!!.performClick()
        val lunaIntent = shadowOf(activity).nextStartedActivity
        assertNotNull("Expected LunaFallbackActivity launch intent by default", lunaIntent)
        assertEquals(LunaFallbackActivity::class.java.name, lunaIntent.component?.className)

        context.getSharedPreferences(MainActivity.PREFS_LAUNCHER, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(MainActivity.KEY_LUNA_FALLBACK_ENABLED, false)
            .apply()
        val disabledActivity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val disabledLunaTile = (0 until disabledActivity.findViewById<LinearLayout>(R.id.dockContainer).childCount)
            .map { disabledActivity.findViewById<LinearLayout>(R.id.dockContainer).getChildAt(it) }
            .first { it.tag == "com.amazon.spiderpork" }
        disabledLunaTile.performClick()
        assertFalse("Expected graceful Toast when fallback is disabled", ShadowToast.getTextOfLatestToast().isNullOrBlank())
    }

    @Test
    fun onStop_pausesWallpaperRotationAndClosesActiveOverlays() {
        WallpaperStore(context).saveConfig(
            WallpaperConfig(
                mode = WallpaperMode.ROTATION,
                interval = RotationInterval.ONE_MIN,
                selectedPreset = BuiltinPreset.WARM_SUNSET,
                selectedPhotoId = null
            )
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        assertTrue("Expected wallpaper rotation to be active after start()", activity.wallpaperController.isRotating)

        val overlayHost = activity.findViewById<FrameLayout>(R.id.overlayHost)
        val dummyOverlayChild = Button(activity).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        overlayHost.addView(dummyOverlayChild)
        overlayHost.visibility = View.VISIBLE
        dummyOverlayChild.requestFocus()

        controller.pause().stop()

        assertFalse("Expected wallpaper rotation handler to be stopped in onStop()", activity.wallpaperController.isRotating)
        assertEquals(View.GONE, overlayHost.visibility)
        assertFalse("Focus must not stay trapped inside GONE overlayHost", dummyOverlayChild.isFocused)
    }

    @Test
    fun onNewIntent_homeIntentClosesOverlaysAndRefocusesFirstDockTile_whileOnResumeRetainsFocus() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val inputsChip = activity.findViewById<View>(R.id.inputsChip)
        inputsChip.isFocusableInTouchMode = true
        assertTrue(inputsChip.requestFocus())

        controller.pause().resume()
        assertTrue("onResume must not hijack focus back to TiviMate", inputsChip.isFocused)

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        controller.newIntent(homeIntent)

        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)
        val firstTile = dockContainer.getChildAt(0)
        assertEquals("ar.tvplayer.tv", firstTile.tag)
        assertTrue("HOME intent must return focus to TiviMate", firstTile.isFocused)
    }

    @Test
    fun lunaFallback_configuresSecureWebView() {
        val unsafeIntent = Intent(context, LunaFallbackActivity::class.java)
            .putExtra(LunaFallbackActivity.EXTRA_URL, "javascript:alert(1)")
        val lunaController = Robolectric.buildActivity(LunaFallbackActivity::class.java, unsafeIntent).setup()
        val webView = lunaController.get().findViewById<WebView>(R.id.lunaWebView)
        assertTrue(webView.settings.javaScriptEnabled)
        assertTrue(webView.settings.domStorageEnabled)
        assertFalse(webView.settings.mediaPlaybackRequiresUserGesture)
        val loadedUrl = shadowOf(webView).lastLoadedUrl.orEmpty()
        assertTrue("Expected LG Smart TV Luna URL, got $loadedUrl", loadedUrl.startsWith("${LunaFallbackActivity.DEFAULT_LUNA_URL}?"))
        assertTrue(loadedUrl.contains("isLGTV=true"))
        assertTrue(loadedUrl.contains("deviceModel=${LunaWebConfig.LG_DEVICE_MODEL}"))
        assertTrue(loadedUrl.contains("deviceOSVersion=${LunaWebConfig.LG_OS_VERSION}"))
        assertTrue(loadedUrl.contains("deviceSoftwareVersion=${LunaWebConfig.LG_SOFTWARE_VERSION}"))
        assertTrue(loadedUrl.contains("deviceSerial="))
    }

    @Test
    fun backPress_returnsFocusFromTopBarToDockWithoutFinishingLauncher() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val inputsChip = activity.findViewById<View>(R.id.inputsChip)
        inputsChip.isFocusableInTouchMode = true
        assertTrue(inputsChip.requestFocus())

        activity.onBackPressedDispatcher.onBackPressed()

        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)
        assertTrue("Back from top bar should return focus to dock", dockContainer.hasFocus())
        assertFalse("Home launcher must not finish on Back press", activity.isFinishing)

        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse(activity.isFinishing)
    }

    @Test
    fun homeChip_opensSmartHomeOverlay_andBackClosesCleanly() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val overlayHost = activity.findViewById<FrameLayout>(R.id.overlayHost)
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)

        activity.findViewById<View>(R.id.homeChipSlot).performClick()
        assertEquals(View.VISIBLE, overlayHost.visibility)
        assertTrue(
            "Home chip must open SmartHomeOverlayView",
            overlayHost.childCount > 0 && overlayHost.getChildAt(0) is SmartHomeOverlayView
        )

        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(View.GONE, overlayHost.visibility)
        assertTrue("Closing SmartHomeOverlayView must return focus to dock", dockContainer.hasFocus())
    }

    @Test
    fun longPressDockApp_showsQuickActionDialogWithMoveAndRemoveOptions() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val dockContainer = activity.findViewById<LinearLayout>(R.id.dockContainer)
        val firstTile = dockContainer.getChildAt(0)

        assertTrue(firstTile.performLongClick())
        val dialog = ShadowAlertDialog.getLatestDialog()
        assertNotNull("Expected quick action dialog on long press", dialog)
        assertTrue(dialog.isShowing)

        controller.pause().stop()
        assertFalse("Active app dialog must dismiss on onStop()", dialog.isShowing)
    }

    @Test
    fun wallpaperController_rotatesUploadedPhotosAndStopsCleanly() {
        val tempDir = Files.createTempDirectory("dandroid-wp-ctrl-test").toFile()
        try {
            val store = WallpaperStore(context, tempDir)
            val png1 = createSolidPng(32, 18, Color.BLUE)
            val png2 = createSolidPng(32, 18, Color.GREEN)
            store.importPhoto(png1).getOrThrow()
            Thread.sleep(15)
            store.importPhoto(png2).getOrThrow()

            val primary = ImageView(context)
            val secondary = ImageView(context)
            val wpController = WallpaperController(primary, secondary, store)

            wpController.applyConfig(
                WallpaperConfig(
                    mode = WallpaperMode.ROTATION,
                    interval = RotationInterval.ONE_MIN,
                    selectedPreset = BuiltinPreset.DARK_AURORA
                )
            )
            assertTrue(wpController.isRotating)
            assertNotNull(primary.drawable)

            ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
            assertNotNull("Secondary view should receive crossfaded next photo", secondary.drawable)

            wpController.stopRotation()
            assertFalse(wpController.isRotating)
            wpController.release()
        } finally {
            tempDir.deleteRecursively()
        }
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