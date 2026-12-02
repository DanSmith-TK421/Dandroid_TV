package com.dandroid.tv.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import com.dandroid.tv.R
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
    fun bind_prefersLeanbackBannerOverAppIcon_andDpadUpOnRowZeroCollapsesDrawer() {
        val clicked = mutableListOf<InstalledApp>()
        var collapsed = false
        val controller = AppDrawerController(
            scrollView = scrollView,
            grid = grid,
            pm = context.packageManager,
            onAppClick = { clicked += it },
            onAppLongPress = {},
            onCollapseToDock = { collapsed = true },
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
        assertTrue(firstTile.isFocusable)
        assertEquals("Netflix", firstTile.findViewById<TextView>(R.id.drawerLabel).text.toString())
        assertEquals(View.VISIBLE, firstTile.findViewById<ImageView>(R.id.drawerBanner).visibility)
        assertEquals(View.GONE, firstTile.findViewById<ImageView>(R.id.drawerIcon).visibility)

        val secondTile = grid.getChildAt(1)
        assertEquals(View.GONE, secondTile.findViewById<ImageView>(R.id.drawerBanner).visibility)
        assertEquals(View.VISIBLE, secondTile.findViewById<ImageView>(R.id.drawerIcon).visibility)

        firstTile.performClick()
        assertEquals(listOf(InstalledApp("Netflix", "com.netflix.ninja")), clicked)

        scrollView.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        )
        scrollView.layout(0, 0, 1000, 600)
        assertTrue(firstTile.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue("DPAD_UP on Row 0 must collapse drawer back to dock", collapsed)
    }
}