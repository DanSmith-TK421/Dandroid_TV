package com.dandroid.tv.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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
    private lateinit var captionTitle: TextView
    private lateinit var captionSubtitle: TextView

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        captionTitle = TextView(context)
        captionSubtitle = TextView(context)
    }

    @Test
    fun bind_renders7AppsDividerAnd2Utilities_focusesTivimateByDefault() {
        val catalog = AppCatalogRepository(context.packageManager)
        val clicked = mutableListOf<DockItemId>()
        val longPressed = mutableListOf<DockItemId>()
        val controller = DockController(
            container = container,
            captionTitle = captionTitle,
            captionSubtitle = captionSubtitle,
            onItemClick = { clicked += it },
            onItemLongPress = { longPressed += it }
        )

        controller.bind(catalog.dockApps(), vpnActive = false)
        val focused = controller.focusDefault()

        assertTrue("Expected focusDefault() to focus TiviMate", focused)
        assertEquals(10, container.childCount)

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

        // Index 7 is the non-focusable vertical divider immediately before WALLPAPERS
        val divider = container.getChildAt(7)
        assertFalse("Divider immediately before WALLPAPERS must not be focusable", divider.isFocusable)
        assertFalse("Divider immediately before WALLPAPERS must not be clickable", divider.isClickable)

        // Indices 8..9 are the 2 utility squircles
        assertEquals(DockItemId.WALLPAPERS, container.getChildAt(8).tag)
        assertTrue(container.getChildAt(8).isFocusable)
        assertEquals(DockItemId.SETTINGS, container.getChildAt(9).tag)
        assertTrue(container.getChildAt(9).isFocusable)

        // TiviMate is focused by default and caption reads "TiviMate"
        val tivimateTile = container.getChildAt(0)
        assertTrue("TiviMate tile should be focused by default", tivimateTile.isFocused)
        assertEquals("TiviMate", captionTitle.text.toString())

        // Verify click & long-press dispatch
        container.getChildAt(1).performClick()
        container.getChildAt(0).performLongClick()
        assertEquals(listOf(DockItemId.IPLAYER), clicked)
        assertEquals(listOf(DockItemId.TIVIMATE), longPressed)
    }

    @Test
    fun updateVpnIndicator_togglesEmeraldDotVisibility() {
        val catalog = AppCatalogRepository(context.packageManager)
        val controller = DockController(
            container = container,
            captionTitle = captionTitle,
            captionSubtitle = captionSubtitle,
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
