package com.dandroid.tv.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.model.DockItemId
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
    fun bind_renders7AppsDividerAndSettings_focusesTivimateByDefault() {
        val catalog = AppCatalogRepository(context.packageManager)
        val clicked = mutableListOf<DockItemId>()
        val longPressed = mutableListOf<DockItemId>()
        val movedDownCols = mutableListOf<Int>()
        val controller = DockController(
            container = container,
            onItemClick = { clicked += it },
            onItemLongPress = { longPressed += it },
            onMoveDown = { movedDownCols += it }
        )

        controller.bind(catalog.dockApps(), vpnActive = false)
        val focused = controller.focusDefault()

        assertTrue("Expected focusDefault() to focus TiviMate", focused)
        assertEquals(9, container.childCount)

        // Indices 0..6 are the 7 core apps
        val expectedAppIds = listOf(
            DockItemId.TIVIMATE,
            DockItemId.IPLAYER,
            DockItemId.PRIME,
            DockItemId.YOUTUBE,
            DockItemId.PXPLAY,
            DockItemId.LUNA,
            DockItemId.SURFSHARK
        )
        expectedAppIds.forEachIndexed { index, expectedId ->
            val tile = container.getChildAt(index)
            assertEquals(expectedId, tile.tag)
            assertTrue("Tile $expectedId must be focusable", tile.isFocusable)
        }

        // Index 7 is the non-focusable vertical divider immediately before SETTINGS
        val divider = container.getChildAt(7)
        assertFalse("Divider immediately before SETTINGS must not be focusable", divider.isFocusable)
        assertFalse("Divider immediately before SETTINGS must not be clickable", divider.isClickable)

        // Index 8 is SETTINGS (Wallpapers moved inside Settings)
        assertEquals(DockItemId.SETTINGS, container.getChildAt(8).tag)
        assertTrue(container.getChildAt(8).isFocusable)

        // TiviMate is focused by default
        val tivimateTile = container.getChildAt(0)
        assertTrue("TiviMate tile should be focused by default", tivimateTile.isFocused)

        // Verify click, long-press, and DPAD_DOWN dispatch into App Drawer
        container.getChildAt(1).performClick()
        container.getChildAt(0).performLongClick()
        container.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
        )
        container.layout(0, 0, 1000, 200)
        val col2Tile = container.getChildAt(2)
        assertTrue(col2Tile.requestFocus() || col2Tile.requestFocusFromTouch())
        val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(col2Tile.dispatchKeyEvent(downEvent))

        assertEquals(listOf(DockItemId.IPLAYER), clicked)
        assertEquals(listOf(DockItemId.TIVIMATE), longPressed)
        assertEquals(listOf(2), movedDownCols)
    }

    @Test
    fun updateVpnIndicator_togglesEmeraldDotVisibility() {
        val catalog = AppCatalogRepository(context.packageManager)
        val controller = DockController(
            container = container,
            onItemClick = {},
            onItemLongPress = {}
        )

        controller.bind(catalog.dockApps(), vpnActive = false)
        assertVpnDotState(expectActive = false)

        controller.updateVpnIndicator(vpnActive = true)
        assertVpnDotState(expectActive = true)

        controller.updateVpnIndicator(vpnActive = false)
        assertVpnDotState(expectActive = false)
    }

    private fun assertVpnDotState(expectActive: Boolean) {
        val vpnTileIds = setOf(DockItemId.TIVIMATE, DockItemId.SURFSHARK)
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            val id = child.tag as? DockItemId ?: continue
            val dot = child.findViewById<View>(R.id.vpnDot)
            assertNotNull("Missing vpnDot view in tile $id", dot)
            val expectedVisibility = if (expectActive && id in vpnTileIds) View.VISIBLE else View.GONE
            assertEquals("Unexpected vpnDot visibility for $id (vpnActive=$expectActive)", expectedVisibility, dot.visibility)
        }
    }
}