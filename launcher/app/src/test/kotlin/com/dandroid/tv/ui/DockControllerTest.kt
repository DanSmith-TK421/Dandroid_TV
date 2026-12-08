package com.dandroid.tv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.data.TileLayoutStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class DockControllerTest {

    private lateinit var context: Context
    private lateinit var container: LinearLayout

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
    }

    @Test
    fun bind_rendersSixUnifiedCards_supportsSidebarDownDrawerAndLiveMoveMode() {
        val catalog = AppCatalogRepository(context.packageManager)
        val dockItems = catalog.resolveDockItems(TileLayoutStore.DEFAULT_DOCK_KEYS)
        val clickedPkgs = mutableListOf<String>()
        val movedDownCols = mutableListOf<Int>()
        val reorders = mutableListOf<Pair<Int, Int>>()
        var sidebarOpened = false

        val controller = DockController(
            container = container,
            pm = context.packageManager,
            onItemClick = { clickedPkgs += it.packageName },
            onItemLongPress = { _, _ -> },
            onMoveDown = { movedDownCols += it },
            onOpenSidebar = { sidebarOpened = true },
            onMoveReorder = { from, to -> reorders += from to to }
        )

        controller.bind(dockItems, vpnActive = false)
        assertTrue(controller.focusDefault())
        assertEquals(6, container.childCount)

        // Dock tiles omit labels cleanly to match Apple TV dock pill aesthetics
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            assertTrue(child.isFocusable)
            assertEquals(View.GONE, child.findViewById<View>(R.id.tileLabel).visibility)
        }
        assertTrue(container.getChildAt(0).isFocused)

        container.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
        )
        container.layout(0, 0, 1000, 200)

        // Left from first tile opens Left Sidebar
        assertTrue(container.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertTrue(sidebarOpened)

        // Down on dock tile expands App Drawer at matching column
        assertTrue(container.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertEquals(listOf(0), movedDownCols)

        // Enter Live Move Mode on tile 0 and shift right once
        controller.startMoveMode(0)
        assertTrue(controller.isMoveMode)
        assertEquals(View.VISIBLE, container.getChildAt(0).findViewById<View>(R.id.tileMoveRing).visibility)
        assertTrue(container.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertEquals(listOf(0 to 1), reorders)
        assertEquals("ar.tvplayer.tv", container.getChildAt(1).tag)
        assertEquals("uk.co.freeview.bbc", container.getChildAt(0).tag)

        // Confirm exits move mode
        container.getChildAt(1).performClick()
        assertFalse(controller.isMoveMode)
        assertTrue(clickedPkgs.isEmpty())

        // Normal click launches
        container.getChildAt(0).performClick()
        assertEquals(listOf("uk.co.freeview.bbc"), clickedPkgs)
    }

    @Test
    fun updateVpnIndicator_togglesEmeraldDotVisibilityOnVpnAwarePackages() {
        val catalog = AppCatalogRepository(context.packageManager)
        val controller = DockController(
            container = container,
            pm = context.packageManager,
            onItemClick = {},
            onItemLongPress = { _, _ -> }
        )

        controller.bind(catalog.resolveDockItems(TileLayoutStore.DEFAULT_DOCK_KEYS), vpnActive = false)
        assertVpnDotState(expectActive = false)

        controller.updateVpnIndicator(vpnActive = true)
        assertVpnDotState(expectActive = true)

        controller.updateVpnIndicator(vpnActive = false)
        assertVpnDotState(expectActive = false)
    }

    private fun assertVpnDotState(expectActive: Boolean) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val pkg = child.tag as? String ?: continue
            val dot = child.findViewById<View>(R.id.vpnDot)
            assertNotNull(dot)
            val isVpnApp = pkg == "ar.tvplayer.tv" || pkg == AppCatalogRepository.SURFSHARK_PACKAGE
            val expectedVisibility = if (expectActive && isVpnApp) View.VISIBLE else View.GONE
            assertEquals("Unexpected vpnDot visibility for $pkg", expectedVisibility, dot.visibility)
        }
    }

    @Test
    fun pxplayCustomBannerAndWallpapersLabels_areConfigured() {
        assertEquals(R.drawable.banner_pxplay, AppTileRenderer.customBannerResForPackage("psplay.grill.com"))
        assertEquals(R.drawable.banner_pxplay, AppTileRenderer.customBannerResForPackage("psplay.grill.com.free"))
        assertEquals(R.drawable.banner_pxplay, AppTileRenderer.customBannerResForPackage("com.grill.psplay"))
        assertEquals(R.drawable.banner_luna, AppTileRenderer.customBannerResForPackage("com.amazon.spiderpork"))
        assertEquals(R.drawable.banner_luna, AppTileRenderer.customBannerResForPackage("com.amazon.luna"))
        assertEquals("Wallpapers", context.getString(R.string.sidebar_wallpapers))
        assertEquals("Wallpapers", context.getString(R.string.settings_wallpapers))
    }
}