package com.dandroid.tv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import com.dandroid.tv.R
import com.dandroid.tv.data.AppCatalogRepository
import com.dandroid.tv.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class AppDrawerControllerTest {

    private lateinit var context: Context
    private lateinit var scrollView: ScrollView
    private lateinit var grid: GridLayout

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        scrollView = ScrollView(context)
        grid = GridLayout(context).apply { columnCount = AppDrawerController.COLUMN_COUNT }
        scrollView.addView(grid)
    }

    @Test
    fun bind_prefersLeanbackBanner_supportsLiveMoveMode_leftOpensSidebar_upCollapses() {
        val catalog = AppCatalogRepository(context.packageManager)
        val clicked = mutableListOf<InstalledApp>()
        val reorders = mutableListOf<Pair<Int, Int>>()
        var collapsed = false
        var sidebarOpened = false

        val controller = AppDrawerController(
            scrollView = scrollView,
            grid = grid,
            pm = context.packageManager,
            catalog = catalog,
            onAppClick = { clicked += it },
            onAppLongPress = { _, _ -> },
            onCollapseToDock = { collapsed = true },
            onOpenSidebar = { sidebarOpened = true },
            onMoveReorder = { from, to -> reorders += from to to },
            customBannerLookup = { pkg -> if (pkg == "com.netflix.ninja") ColorDrawable(Color.RED) else null }
        )

        val apps = listOf(
            InstalledApp("Netflix", "com.netflix.ninja"),
            InstalledApp("VLC", "org.videolan.vlc")
        )
        controller.bind(apps)
        assertEquals(2, grid.childCount)
        assertFalse("Tiles should be unfocusable while collapsed", grid.getChildAt(0).isFocusable)

        assertTrue(controller.focusRowZeroColumn(0))
        val firstTile = grid.getChildAt(0)
        val firstLp = firstTile.layoutParams as ViewGroup.MarginLayoutParams
        assertTrue("Drawer tile leftMargin must be positive", firstLp.leftMargin > 0)
        assertEquals("Drawer tile horizontal margins must match", firstLp.leftMargin, firstLp.rightMargin)
        assertTrue(firstTile.isFocusable)
        assertEquals("Netflix", firstTile.findViewById<TextView>(R.id.tileLabel).text.toString())
        assertEquals(View.VISIBLE, firstTile.findViewById<ImageView>(R.id.tileBanner).visibility)
        assertEquals(View.GONE, firstTile.findViewById<ImageView>(R.id.tileIcon).visibility)

        val secondTile = grid.getChildAt(1)
        assertEquals(View.GONE, secondTile.findViewById<ImageView>(R.id.tileBanner).visibility)
        assertEquals(View.VISIBLE, secondTile.findViewById<ImageView>(R.id.tileIcon).visibility)

        scrollView.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        )
        scrollView.layout(0, 0, 1000, 600)

        // Left from column 0 opens Sidebar
        assertTrue(firstTile.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertTrue(sidebarOpened)

        // Live Move Mode shifts Netflix right past VLC
        controller.startMoveMode(0)
        assertTrue(controller.isMoveMode)
        assertTrue(grid.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertEquals(listOf(0 to 1), reorders)
        assertEquals("com.netflix.ninja", grid.getChildAt(1).tag)
        assertEquals("org.videolan.vlc", grid.getChildAt(0).tag)
        val movedLp = grid.getChildAt(1).layoutParams as ViewGroup.MarginLayoutParams
        assertEquals(firstLp.leftMargin, movedLp.leftMargin)
        assertEquals(firstLp.rightMargin, movedLp.rightMargin)

        controller.exitMoveMode()
        assertFalse(controller.isMoveMode)

        grid.getChildAt(1).performClick()
        assertEquals(listOf(InstalledApp("Netflix", "com.netflix.ninja")), clicked)

        scrollView.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        )
        scrollView.layout(0, 0, 1000, 600)
        assertTrue(grid.getChildAt(0).requestFocus() || grid.getChildAt(0).requestFocusFromTouch())
        assertTrue(grid.getChildAt(0).dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue("DPAD_UP on Row 0 must collapse drawer back to dock", collapsed)
    }
}